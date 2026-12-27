package services

import (
	"context"
	"errors"
	"fmt"
	"time"

	"mycorrhizal/config"
	"mycorrhizal/logger"
	"mycorrhizal/models"

	"gorm.io/gorm"
)

// Alerting on state transitions (issue #428).
//
// Two scheduled jobs already fire one-off failure webhooks
// (db.integrity_check_failed, db.restore_drill_failed) on every failed run,
// with no recovery counterpart and no de-duplication. This replaces that with
// a single evaluator that watches the per-subsystem last-known-good state
// (issue #427) plus a few threshold checks, and dispatches exactly one
// notification per *transition* — failure and recovery — through the existing
// webhook + notification channels.
//
// Nothing here builds a new alerting pipeline: subsystem state comes from
// ComputeSubsystemHealth, delivery from triggerWebhooksForAllUsers and the
// notification_service senders. The only new persistence is alert_states, one
// row per condition, holding the current state so a transition can be detected.

// alertEvalMinInterval is the de-dup window for this configurable-cadence job:
// the shared JobCatchupWindow of the configured period (issue #526, ADR 0011).
func alertEvalMinInterval(cfg config.Config) time.Duration {
	return JobCatchupWindow(time.Duration(cfg.AlertEvalIntervalMinutes) * time.Minute)
}

// EvaluateAlerts is the scheduled entry point. Job-lock guarded like every
// other scheduled job in this package; config-gated by ALERTING_ENABLED.
func EvaluateAlerts(db *gorm.DB, cfg config.Config) (err error) {
	if !cfg.AlertingEnabled {
		return nil
	}

	ctx := logger.JobContext(models.JobNameAlertEval)

	acquired, lockErr := acquireJobLock(db, models.JobNameAlertEval, alertEvalMinInterval(cfg))
	if lockErr != nil {
		logger.Ctx(ctx).Error().Err(lockErr).Msg("alerting: failed to check job lock")
		return lockErr
	}
	if !acquired {
		return ErrJobSkipped
	}
	defer func() {
		if relErr := releaseJobLock(db, models.JobNameAlertEval, err == nil); relErr != nil {
			logger.Ctx(ctx).Error().Err(relErr).Msg("alerting: failed to release job lock")
			err = errors.Join(err, relErr)
		}
	}()

	return RunAlertEvaluation(ctx, db, cfg)
}

// RunAlertEvaluation is the lock-free core: compute subsystem health, evaluate
// every enabled condition, and transition each one. Split out so tests can
// drive it directly without the job lock. It returns an error only when the
// job could not do its work (health/state load failed); an alert firing is a
// successful run.
func RunAlertEvaluation(ctx context.Context, db *gorm.DB, cfg config.Config) error {
	health, err := ComputeSubsystemHealth(ctx, db)
	if err != nil {
		logger.Ctx(ctx).Error().Err(err).Msg("alerting: failed to compute subsystem health")
		return fmt.Errorf("computing subsystem health: %w", err)
	}

	prev, err := loadAlertStates(ctx, db)
	if err != nil {
		logger.Ctx(ctx).Error().Err(err).Msg("alerting: failed to load alert states")
		return fmt.Errorf("loading alert states: %w", err)
	}

	for _, res := range evaluateAlertConditions(ctx, db, cfg, health, prev) {
		transitionAlertState(ctx, db, cfg, res, prev[res.key])
	}
	return nil
}

func loadAlertStates(ctx context.Context, db *gorm.DB) (map[string]models.AlertState, error) {
	var rows []models.AlertState
	if err := db.WithContext(ctx).Find(&rows).Error; err != nil {
		return nil, err
	}
	m := make(map[string]models.AlertState, len(rows))
	for _, r := range rows {
		m[r.ConditionKey] = r
	}
	return m, nil
}

// transitionAlertState compares a condition's fresh verdict against its
// persisted alert_states row. On a state change it updates the row and
// dispatches exactly one raise/recover notification; with no change it never
// notifies (the "no alert storms" guarantee) unless a previously-persisted
// raise was never accepted by any delivery path, in which case it re-attempts
// that raise (issue #973).
func transitionAlertState(ctx context.Context, db *gorm.DB, cfg config.Config, res alertConditionResult, prev models.AlertState) {
	now := Now().UTC()
	hadRow := prev.ConditionKey != ""

	want := models.AlertStateOK
	if res.firing {
		want = models.AlertStateAlerting
	}

	prevState := models.AlertStateOK
	if hadRow {
		prevState = prev.State
	}

	if prevState == want {
		transitionNoop(ctx, db, cfg, res, prev, hadRow, want, now)
		return
	}

	row := models.AlertState{
		ConditionKey: res.key,
		State:        want,
		Since:        now,
		Detail:       res.detail,
		// A raise is pending delivery until a dispatch is durably accepted;
		// a recovery is not retried (the raise is what matters — issue #973).
		PendingNotify: res.firing,
	}
	alert := operationalAlert{
		conditionKey: res.key,
		title:        res.title,
		firing:       res.firing,
		detail:       res.detail,
		since:        now,
	}
	if res.firing {
		row.FailureCount = res.failureCount
		alert.failureCount = res.failureCount
	} else {
		// Recovery reports how long the just-closed incident lasted — the
		// failure count captured when it was raised.
		alert.failureCount = prev.FailureCount
	}

	if err := persistAlertState(ctx, db, row, hadRow); err != nil {
		logger.Ctx(ctx).Error().Err(err).Str("condition", res.key).
			Msg("alerting: failed to persist state transition — not notifying")
		return // don't notify without a recorded transition, or the next run re-alerts
	}

	logger.Ctx(ctx).Warn().
		Str("condition", res.key).
		Str("state", want).
		Str(logger.FieldComponent, logger.ComponentApp).
		Int("failure_count", alert.failureCount).
		Msg("alerting: " + alert.subject())

	if dispatchOperationalAlert(ctx, db, cfg, alert) {
		markAlertNotified(ctx, db, res.key, now)
	}
}

// transitionNoop handles the no-transition path: refresh a stored detail for an
// ongoing incident, or write the clean baseline row for a first-ever
// observation, but never notify — except to re-attempt an outstanding raise
// whose delivery was never accepted (issue #973).
func transitionNoop(ctx context.Context, db *gorm.DB, cfg config.Config, res alertConditionResult, prev models.AlertState, hadRow bool, want string, now time.Time) {
	if !hadRow {
		row := models.AlertState{ConditionKey: res.key, State: want, Since: now, Detail: res.detail}
		if err := db.WithContext(ctx).Create(&row).Error; err != nil {
			logger.Ctx(ctx).Error().Err(err).Str("condition", res.key).
				Msg("alerting: failed to create baseline alert state")
		}
		return
	}
	if res.firing && prev.Detail != res.detail {
		if err := db.WithContext(ctx).Model(&models.AlertState{}).
			Where("condition_key = ?", res.key).
			Updates(map[string]interface{}{"detail": res.detail, "updated_at": now}).Error; err != nil {
			logger.Ctx(ctx).Error().Err(err).Str("condition", res.key).
				Msg("alerting: failed to refresh alert detail")
		}
	}
	if res.firing && prev.PendingNotify {
		retryPendingRaise(ctx, db, cfg, res, prev, now)
	}
}

// retryPendingRaise re-dispatches a still-outstanding raise. A raise is
// outstanding when every personal channel failed and no webhook was enqueued
// at the transition, so the operator may never have been paged (issue #973).
// It re-uses the incident's original `since` and failure count so the message
// is the raise that was missed, and clears the pending marker only once a
// dispatch is durably handled.
func retryPendingRaise(ctx context.Context, db *gorm.DB, cfg config.Config, res alertConditionResult, prev models.AlertState, now time.Time) {
	alert := operationalAlert{
		conditionKey: res.key,
		title:        res.title,
		firing:       true,
		detail:       res.detail,
		failureCount: prev.FailureCount,
		since:        prev.Since,
	}
	if !dispatchOperationalAlert(ctx, db, cfg, alert) {
		logger.Ctx(ctx).Warn().Str("condition", res.key).
			Msg("alerting: raise still undelivered; will retry next evaluation")
		return
	}
	logger.Ctx(ctx).Warn().
		Str("condition", res.key).
		Str(logger.FieldComponent, logger.ComponentApp).
		Msg("alerting: redelivered previously undelivered raise")
	markAlertNotified(ctx, db, res.key, now)
}

// markAlertNotified records that an alert dispatch was durably handled: it
// clears the pending-retry marker and stamps the delivery time. A write
// failure is logged, not fatal — leaving pending_notify set only means the
// raise is re-sent, which is the safe direction.
func markAlertNotified(ctx context.Context, db *gorm.DB, key string, now time.Time) {
	if err := db.WithContext(ctx).Model(&models.AlertState{}).
		Where("condition_key = ?", key).
		Updates(map[string]interface{}{
			"pending_notify":   false,
			"last_notified_at": now,
			"updated_at":       now,
		}).Error; err != nil {
		logger.Ctx(ctx).Error().Err(err).Str("condition", key).
			Msg("alerting: failed to record alert delivery")
	}
}

func persistAlertState(ctx context.Context, db *gorm.DB, row models.AlertState, hadRow bool) error {
	if !hadRow {
		return db.WithContext(ctx).Create(&row).Error
	}
	return db.WithContext(ctx).Model(&models.AlertState{}).
		Where("condition_key = ?", row.ConditionKey).
		Updates(map[string]interface{}{
			"state":            row.State,
			"since":            row.Since,
			"detail":           row.Detail,
			"failure_count":    row.FailureCount,
			"pending_notify":   row.PendingNotify,
			"last_notified_at": row.LastNotifiedAt,
			"updated_at":       row.Since,
		}).Error
}
