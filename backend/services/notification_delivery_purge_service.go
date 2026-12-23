package services

import (
	"context"
	"errors"
	"time"

	"mycorrhizal/config"
	"mycorrhizal/logger"
	"mycorrhizal/models"

	"gorm.io/gorm"
)

// notificationDeliveryPurgeMinInterval is slightly less than the 24h cadence so
// clock skew or an overlap does not skip a run (same as the other purge jobs).
var notificationDeliveryPurgeMinInterval = JobCatchupWindow(24 * time.Hour)

// PurgeExpiredNotificationDeliveries bounds the notification_deliveries
// history (issue #3157). Rows older than NOTIFICATION_DELIVERY_RETENTION_DAYS
// (default 90) are removed -- with one deliberate exception: a 'sent' row for
// a reminder that is still open is what stops SendReminders re-delivering it
// ("due" means no 'sent' row exists), so it is kept however old it is. It is
// removed once the reminder is completed or deleted. 'failed' rows never gate
// delivery and are removed on age alone.
//
// Retention <= 0 disables the purge rather than deleting everything. The
// delete error is returned so the scheduled caller records a failed run.
func PurgeExpiredNotificationDeliveries(ctx context.Context, db *gorm.DB, cfg config.Config) error {
	if cfg.NotificationDeliveryRetentionDays <= 0 {
		return nil
	}
	cutoff := Now().Add(-time.Duration(cfg.NotificationDeliveryRetentionDays) * 24 * time.Hour)

	result := db.Exec(`DELETE FROM notification_deliveries
		WHERE created_at < ?
		  AND (status <> 'sent'
		       OR reminder_id NOT IN (SELECT id FROM reminders WHERE completed = 0 AND deleted_at IS NULL))`, cutoff)
	if result.Error != nil {
		logger.Ctx(ctx).Error().Err(result.Error).
			Str(logger.FieldEvent, "notification_delivery_purge_failed").
			Str(logger.FieldComponent, logger.ComponentScheduler).
			Msg("notification delivery purge: failed to delete expired rows")
		return result.Error
	}
	if result.RowsAffected > 0 {
		logger.Ctx(ctx).Info().
			Int64("rows", result.RowsAffected).
			Time("cutoff", cutoff).
			Str(logger.FieldEvent, "notification_delivery_purge_completed").
			Str(logger.FieldComponent, logger.ComponentScheduler).
			Msg("Purged expired notification deliveries")
	}
	return nil
}

// PurgeExpiredNotificationDeliveriesScheduled is the cron entry point; it takes
// the job lock so concurrent instances do not double-purge, and passes the
// outcome to releaseJobLock so a failure is recorded as failed.
func PurgeExpiredNotificationDeliveriesScheduled(db *gorm.DB, cfg config.Config) (err error) {
	ctx := logger.JobContext(models.JobNameNotificationDeliveryPurge)

	acquired, lockErr := acquireJobLock(db, models.JobNameNotificationDeliveryPurge, notificationDeliveryPurgeMinInterval)
	if lockErr != nil { // # pragma: no cover — this branch only propagates the error whose acquireJobLock cases are covered in job_lock_test.go
		return lockErr // # pragma: no cover — see the comment above
	}
	if !acquired {
		return nil
	}
	defer func() {
		if relErr := releaseJobLock(db, models.JobNameNotificationDeliveryPurge, err == nil); relErr != nil {
			logger.Ctx(ctx).Error().Err(relErr).
				Str(logger.FieldOperation, models.JobNameNotificationDeliveryPurge).
				Msg("notification delivery purge: failed to release job lock")
			err = errors.Join(err, relErr)
		}
	}()

	return PurgeExpiredNotificationDeliveries(ctx, db, cfg)
}
