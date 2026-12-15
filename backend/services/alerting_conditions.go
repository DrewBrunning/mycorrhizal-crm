package services

import (
	"context"
	"fmt"
	"path/filepath"
	"sort"
	"strings"
	"syscall"
	"time"

	"mycorrhizal/config"
	"mycorrhizal/logger"
	"mycorrhizal/middleware"
	"mycorrhizal/models"

	"gorm.io/gorm"
)

// Alert condition keys — the stable primary keys of alert_states rows (issue
// #428). "sync:*" keys are namespaced by subsystem so the two sync subsystems
// alert independently.
const (
	alertConditionKeyBackup        = "backup"
	alertConditionKeyBackupStale   = "backup_stale"
	alertConditionKeySyncContact   = "sync:contact_sync"
	alertConditionKeySyncCalendar  = "sync:calendar_sync"
	alertConditionKeyNotifications = "notifications"
	alertConditionKeyIntegrations  = "integrations"
	alertConditionKeyDBIntegrity   = "db_integrity"
	alertConditionKeyDiskSpace     = "disk_space"
	alertConditionKeyJobStopped    = "job_stopped"
	alertConditionKeyAuthSpray     = "auth_spray"
)

// alertConditionResult is one condition's verdict for a single evaluation run.
type alertConditionResult struct {
	key    string
	title  string // human-facing name for the notification subject
	firing bool
	detail string
	// failureCount feeds "recovered after N failures" — the consecutive
	// failure run for the subsystem conditions, the stale-job count for
	// job_stopped, unused (0) for the pure threshold conditions.
	failureCount int
}

// diskUsageFn resolves the used-space percentage of the filesystem holding
// path. Indirected for tests.
var diskUsageFn = statfsDiskUsage

// SetDiskUsageFn swaps the filesystem-usage probe and returns the restore
// func (the SetClock shape). For tests outside this package whose outcome
// must not depend on how full the runner's real disk is.
func SetDiskUsageFn(fn func(path string) (int, error)) (restore func()) {
	prev := diskUsageFn
	diskUsageFn = fn
	return func() { diskUsageFn = prev }
}

func statfsDiskUsage(path string) (int, error) {
	var st syscall.Statfs_t
	if err := syscall.Statfs(path, &st); err != nil {
		return 0, err
	}
	// Statfs_t.Bsize is int64 on Linux; Blocks/Bavail are uint64. Do the
	// arithmetic in float64 to keep gosec's integer-overflow check (G115)
	// satisfied without a suppression — a percentage needs no more precision
	// than float64 gives, even for petabyte volumes.
	if st.Bsize <= 0 || st.Blocks == 0 {
		return 0, fmt.Errorf("statfs returned unusable geometry for %s (bsize=%d blocks=%d)", path, st.Bsize, st.Blocks)
	}
	bsize := float64(st.Bsize)
	total := float64(st.Blocks) * bsize
	free := float64(st.Bavail) * bsize
	if free > total {
		free = total
	}
	pct := int((total - free) / total * 100)
	if pct < 0 {
		pct = 0
	}
	if pct > 100 {
		pct = 100
	}
	return pct, nil
}

// evaluateAlertConditions computes every enabled condition's verdict for one
// run. `health` is services.ComputeSubsystemHealth's output (issue #427);
// `prev` is the current alert_states rows keyed by condition_key, used only by
// conditions with hysteresis (disk_space).
func evaluateAlertConditions(ctx context.Context, db *gorm.DB, cfg config.Config, health []SubsystemHealth, prev map[string]models.AlertState) []alertConditionResult {
	byName := make(map[string]SubsystemHealth, len(health))
	for _, h := range health {
		byName[h.Subsystem] = h
	}

	var out []alertConditionResult

	if cfg.AlertBackupEnabled {
		b := byName[logger.ComponentBackup]
		out = append(out, alertConditionResult{
			key:          alertConditionKeyBackup,
			title:        "Backup",
			firing:       b.Status == SubsystemStatusFailing,
			detail:       backupDetail(b),
			failureCount: b.ConsecutiveFailures,
		})
		out = append(out, backupStaleCondition(ctx, db, cfg))
	}

	out = append(out,
		syncCondition(alertConditionKeySyncContact, "Contact sync", byName[logger.ComponentContactSync], cfg.AlertSyncFailureThreshold),
		syncCondition(alertConditionKeySyncCalendar, "Calendar sync", byName[logger.ComponentCalendarSync], cfg.AlertSyncFailureThreshold),
		syncCondition(alertConditionKeyNotifications, "Notification delivery", byName[logger.ComponentNotify], cfg.AlertNotifyFailureThreshold),
		integrationsCondition(byName[logger.ComponentWebhook], cfg),
	)

	if cfg.AlertDBIntegrityEnabled {
		out = append(out, dbIntegrityCondition(db))
	}
	if cfg.AlertDiskUsagePercent > 0 {
		out = append(out, diskSpaceCondition(cfg, prev[alertConditionKeyDiskSpace]))
	}
	if cfg.AlertJobStoppedEnabled {
		out = append(out, jobStoppedCondition(ctx, db, cfg))
	}
	if cfg.AlertAuthSprayEnabled {
		out = append(out, authSprayCondition(cfg))
	}
	return out
}

// authVelocitySnapshot is indirected through a package var so tests can inject
// a fixed signal without driving the process-wide rate limiter. Production
// reads the same in-memory signal the login path consults for its throttle.
var authVelocitySnapshot = func() middleware.AuthVelocitySnapshot {
	return middleware.GetAccountRateLimiter().AuthVelocity()
}

// authSprayCondition fires while the instance-wide failed-auth velocity signal
// (issue #940) is in an incident — many distinct identifiers failing across the
// window, the distributed-credential-stuffing shape the per-identifier and
// per-IP lockouts cannot see. It recovers once the signal's incident hold
// lapses (no new spray for the hold window). The detail reports counts only —
// never usernames — so an alert payload stays low-cardinality and does not leak
// identifiers to a subscriber webhook.
func authSprayCondition(cfg config.Config) alertConditionResult {
	r := alertConditionResult{key: alertConditionKeyAuthSpray, title: "Authentication abuse"}
	if !cfg.AuthSprayEnabled || !cfg.AlertAuthSprayEnabled {
		return r
	}
	snap := authVelocitySnapshot()
	if !snap.Incident {
		return r
	}
	r.firing = true
	r.failureCount = snap.Failures
	r.detail = fmt.Sprintf(
		"%d failed logins from %d identifiers across %d source IPs in the last %ds",
		snap.Failures, snap.Identifiers, snap.SourceIPs, snap.WindowSeconds)
	if snap.Throttled {
		r.detail += fmt.Sprintf("; instance login throttle active for another %ds", snap.RetryAfterSecs)
	}
	if n := len(snap.TargetedIdentifiers); n > 0 {
		r.detail += fmt.Sprintf("; %d identifier(s) failed from many source IPs", n)
	}
	return r
}

func backupDetail(b SubsystemHealth) string {
	if b.Status != SubsystemStatusFailing {
		return ""
	}
	if b.LastError != "" {
		return "Last error: " + b.LastError
	}
	return "The last backup / restore-drill run failed."
}

// backupStaleCondition fires when operator backups have succeeded before but
// not recently (issue #943). It deliberately measures the last successful
// `make backup` (`backup_completed` tagged component=backup) rather than the
// `backup` subsystem's combined last success: the weekly restore drill emits
// `restore_test_completed`, so folding both together let a dead operator
// backup cron stay green as long as the drill kept running. The drill's own
// health is still covered by the plain `backup` condition, and the
// pre-migration snapshot (component=migration) deliberately does not count.
//
// "Never succeeded" is deliberately not-firing: on a fresh instance a
// not-yet-run operator backup is not an incident, and the plain backup
// condition covers a broken drill.
func backupStaleCondition(ctx context.Context, db *gorm.DB, cfg config.Config) alertConditionResult {
	maxAgeHours := cfg.AlertBackupMaxAgeHours
	if maxAgeHours == 0 {
		maxAgeHours = 2 * cfg.DBRestoreDrillIntervalHours
	}
	r := alertConditionResult{key: alertConditionKeyBackupStale, title: "Backup freshness"}

	// Find, not First: never having taken an operator backup is the normal
	// fresh-instance case and must not log a "record not found" every
	// evaluation (subsystem_health.go's idiom).
	var evs []models.SystemEvent
	if err := db.WithContext(ctx).
		Where("component = ? AND event_type = ?", logger.ComponentBackup, models.SysEventBackupCompleted).
		Order("occurred_at DESC, id DESC").
		Limit(1).
		Find(&evs).Error; err != nil {
		logger.Ctx(ctx).Error().Err(err).Msg("alerting: failed to read last operator backup event")
		return r
	}
	if len(evs) == 0 {
		return r
	}

	age := Now().Sub(evs[0].OccurredAt)
	if age > time.Duration(maxAgeHours)*time.Hour {
		r.firing = true
		r.detail = fmt.Sprintf("Last successful operator backup (make backup) was %s ago (threshold %dh).",
			age.Round(time.Hour), maxAgeHours)
	}
	return r
}

// syncCondition fires when a subsystem is failing AND has failed at least
// `threshold` times in a row — a single transient failure is not an alert, a
// run that repeats is. Recovers when the subsystem reports healthy again.
func syncCondition(key, title string, h SubsystemHealth, threshold int) alertConditionResult {
	r := alertConditionResult{key: key, title: title, failureCount: h.ConsecutiveFailures}
	if h.Status == SubsystemStatusFailing && h.ConsecutiveFailures >= threshold {
		r.firing = true
		r.detail = fmt.Sprintf("%d consecutive failures", h.ConsecutiveFailures)
		if h.IncidentFirstFailureAt != nil {
			r.detail += ", incident started " + h.IncidentFirstFailureAt.UTC().Format(time.RFC3339)
		}
		if h.LastError != "" {
			r.detail += ". Last error: " + h.LastError
		}
	}
	return r
}

// integrationsCondition fires when the webhook subsystem is failing and its
// most recent failure is recent. The webhook subsystem emits no success token
// (#427 known limitation), so recovery cannot be "a success landed" — instead
// it clears once no new integration_failed event has landed for the configured
// quiet window.
func integrationsCondition(h SubsystemHealth, cfg config.Config) alertConditionResult {
	r := alertConditionResult{key: alertConditionKeyIntegrations, title: "Integrations", failureCount: h.ConsecutiveFailures}
	quiet := time.Duration(cfg.AlertIncidentQuietHours) * time.Hour
	if h.Status == SubsystemStatusFailing && h.LastFailureAt != nil && Now().Sub(*h.LastFailureAt) <= quiet {
		r.firing = true
		r.detail = fmt.Sprintf("%d webhook delivery failures; last at %s",
			h.ConsecutiveFailures, h.LastFailureAt.UTC().Format(time.RFC3339))
		if h.LastError != "" {
			r.detail += ". Last error: " + h.LastError
		}
	}
	return r
}

// dbIntegrityCondition reads the persisted DB-integrity-check outcomes
// directly: neither pass emits a system_event, so ComputeSubsystemHealth
// cannot see them. The storage-level PRAGMA pass (issue #273), the
// application-level data-invariant pass (issue #460) and the audit
// hash-chain tamper-evidence pass (issue #952) all feed this one "Database
// integrity" alert — an operator wants a single page whether the disk is
// failing, the data has a logical hole, or the append-only audit trail has
// been tampered with; the detail says which.
func dbIntegrityCondition(db *gorm.DB) alertConditionResult {
	r := alertConditionResult{key: alertConditionKeyDBIntegrity, title: "Database integrity"}
	// Find, not First: a not-yet-run check is the common case and must not log
	// a "record not found" every evaluation (subsystem_health.go's idiom).
	var rows []models.OperationalCheckResult
	if err := db.Where("check_name IN ?",
		[]string{models.JobNameDBIntegrityCheck, models.CheckNameDataIntegrity, models.CheckNameAuditChain}).
		Find(&rows).Error; err != nil {
		logger.Error().Err(err).Msg("alerting: failed to read db-integrity check result")
		return r
	}
	var firing []string
	for _, row := range rows {
		if row.Status != models.OpCheckStatusFailed && row.Status != models.OpCheckStatusError {
			continue
		}
		label := "storage"
		switch row.CheckName {
		case models.CheckNameDataIntegrity:
			label = "data"
		case models.CheckNameAuditChain:
			label = "audit_chain"
		}
		msg := label + " " + row.Status
		if row.Detail != "" {
			msg += ": " + row.Detail
		}
		firing = append(firing, msg)
	}
	if len(firing) > 0 {
		r.firing = true
		r.detail = "DB integrity — " + strings.Join(firing, "; ")
	}
	return r
}

// diskSpaceCondition fires at cfg.AlertDiskUsagePercent and clears only once
// usage drops 5 points below it — hysteresis so a filesystem hovering at the
// threshold does not flap.
func diskSpaceCondition(cfg config.Config, prev models.AlertState) alertConditionResult {
	r := alertConditionResult{key: alertConditionKeyDiskSpace, title: "Disk space"}
	dir := filepath.Dir(cfg.DBPath)
	used, err := diskUsageFn(dir)
	if err != nil {
		logger.Error().Err(err).Str("path", dir).Msg("alerting: failed to stat filesystem")
		return r
	}
	threshold := cfg.AlertDiskUsagePercent
	clearBelow := threshold - 5
	if clearBelow < 1 {
		clearBelow = 1
	}
	wasAlerting := prev.State == models.AlertStateAlerting
	if used >= threshold || (wasAlerting && used >= clearBelow) {
		r.firing = true
		r.detail = fmt.Sprintf("Filesystem holding %s is %d%% full (threshold %d%%).", dir, used, threshold)
	}
	return r
}

// jobStaleDef is one scheduled job the job_stopped condition watches, with the
// interval it is expected to complete within. last_run_at only advances on a
// successful releaseJobLock, so staleness means "stopped running or failing
// every time".
type jobStaleDef struct {
	name     string
	interval time.Duration
}

func trackedJobs(cfg config.Config) []jobStaleDef {
	hours := func(h int) time.Duration { return time.Duration(h) * time.Hour }
	defs := []jobStaleDef{
		{models.JobNameDailyReminders, 24 * time.Hour},
		{models.JobNameCalendarSync, hours(cfg.CalDAVSyncIntervalHours)},
		{models.JobNameWebhookRetries, 5 * time.Minute},
		{models.JobNamePurgeDeleted, 24 * time.Hour},
		{models.JobNameAuditPurge, 24 * time.Hour},
		{models.JobNameSystemEventPurge, 24 * time.Hour},
		{models.JobNameWebhookDeliveryPurge, 24 * time.Hour},
		{models.JobNameNotificationDeliveryPurge, 24 * time.Hour},
		{models.JobNameMCPCallPurge, 24 * time.Hour},
		{models.JobNameDeviceAuthPurge, 24 * time.Hour},
		{models.JobNameCadenceOverdue, 24 * time.Hour},
		{models.JobNameReachOutDetection, 24 * time.Hour},
		{models.JobNameImmichSync, hours(cfg.ImmichSyncIntervalHours)},
		{models.JobNameStorageSample, 24 * time.Hour},
		{models.JobNameImageSweep, 24 * time.Hour},
		{models.JobNameShareGrantLifecycle, time.Hour},
	}
	if cfg.DBIntegrityCheckEnabled {
		defs = append(defs, jobStaleDef{models.JobNameDBIntegrityCheck, hours(cfg.DBIntegrityCheckIntervalHours)})
	}
	if cfg.DBRestoreDrillEnabled {
		defs = append(defs, jobStaleDef{models.JobNameRestoreDrill, hours(cfg.DBRestoreDrillIntervalHours)})
	}
	return defs
}

func jobStoppedCondition(ctx context.Context, db *gorm.DB, cfg config.Config) alertConditionResult {
	r := alertConditionResult{key: alertConditionKeyJobStopped, title: "Background jobs"}
	mult := int64(cfg.AlertJobStaleMultiplier)

	var stale []string
	for _, j := range trackedJobs(cfg) {
		// Find, not First: a job that has never run (fresh instance) is normal
		// and must not log a "record not found" every evaluation.
		var rows []models.JobExecution
		if err := db.WithContext(ctx).Where("job_name = ?", j.name).Limit(1).Find(&rows).Error; err != nil {
			logger.Ctx(ctx).Error().Err(err).Str("job", j.name).Msg("alerting: failed to read job execution")
			continue
		}
		if len(rows) == 0 || rows[0].LastRunAt.IsZero() {
			continue // never run yet — not stale
		}
		if age := Now().Sub(rows[0].LastRunAt); age > time.Duration(int64(j.interval)*mult) {
			stale = append(stale, fmt.Sprintf("%s (last completed %s ago)", j.name, age.Round(time.Minute)))
		}
	}

	sort.Strings(stale)
	if len(stale) > 0 {
		r.firing = true
		r.failureCount = len(stale)
		r.detail = "Stale: " + strings.Join(stale, "; ")
	}
	return r
}
