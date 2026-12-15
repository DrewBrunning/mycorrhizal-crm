package services

import (
	"context"
	"errors"
	"time"

	"mycorrhizal/logger"
	"mycorrhizal/models"

	"gorm.io/gorm"
)

// deviceAuthPurgeMinInterval is slightly less than the 24h cadence so
// clock skew or an overlap does not skip a run (same as the other purge jobs).
var deviceAuthPurgeMinInterval = JobCatchupWindow(24 * time.Hour)

// PurgeExpiredDeviceAuthorizations hard-deletes RFC 8628 device-authorization
// flows (issue #3440) that expired more than models.DeviceAuthRetention ago,
// whatever their status or owner, and returns how many it removed. The public
// POST /device-auth route no longer does this inline. Rows are hard-deleted
// (no deleted_at), so this is the only deletion path besides account deletion.
// The delete error is returned so the scheduled caller records a failed run.
func PurgeExpiredDeviceAuthorizations(ctx context.Context, db *gorm.DB) (int64, error) {
	cutoff := Now().UTC().Add(-models.DeviceAuthRetention)

	result := db.Exec(`DELETE FROM device_authorizations WHERE expires_at < ?`, cutoff)
	if result.Error != nil {
		logger.Ctx(ctx).Error().Err(result.Error).
			Str(logger.FieldEvent, "device_auth_purge_failed").
			Str(logger.FieldComponent, logger.ComponentScheduler).
			Msg("device auth purge: failed to delete expired rows")
		return 0, result.Error
	}
	if result.RowsAffected > 0 {
		logger.Ctx(ctx).Info().
			Int64("rows", result.RowsAffected).
			Time("cutoff", cutoff).
			Str(logger.FieldEvent, "device_auth_purge_completed").
			Str(logger.FieldComponent, logger.ComponentScheduler).
			Msg("Purged expired device authorization flows")
	}
	return result.RowsAffected, nil
}

// PurgeExpiredDeviceAuthorizationsScheduled is the cron entry point; it takes
// the job lock so concurrent instances do not double-purge, and passes the
// outcome to releaseJobLock so a failure is recorded as failed.
func PurgeExpiredDeviceAuthorizationsScheduled(db *gorm.DB) (err error) {
	ctx := logger.JobContext(models.JobNameDeviceAuthPurge)

	acquired, lockErr := acquireJobLock(db, models.JobNameDeviceAuthPurge, deviceAuthPurgeMinInterval)
	if lockErr != nil { // # pragma: no cover — this branch only propagates the error whose acquireJobLock cases are covered in job_lock_test.go
		return lockErr // # pragma: no cover — see the comment above
	}
	if !acquired {
		return nil
	}
	defer func() {
		if relErr := releaseJobLock(db, models.JobNameDeviceAuthPurge, err == nil); relErr != nil {
			logger.Ctx(ctx).Error().Err(relErr).
				Str(logger.FieldOperation, models.JobNameDeviceAuthPurge).
				Msg("device auth purge: failed to release job lock")
			err = errors.Join(err, relErr)
		}
	}()

	_, err = PurgeExpiredDeviceAuthorizations(ctx, db)
	return err
}
