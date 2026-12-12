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

// mcpCallPurgeMinInterval is slightly less than the 24h cadence so
// clock skew or an overlap does not skip a run (same as the other purge jobs).
var mcpCallPurgeMinInterval = JobCatchupWindow(24 * time.Hour)

// PurgeExpiredMCPCalls bounds the mcp_tool_calls history (issue #3351, ADR 0047
// section 5). Rows older than MCP_CALL_RETENTION_DAYS (default 90) are removed;
// this is the only deletion path for the history besides account deletion.
//
// Retention <= 0 disables the purge rather than deleting everything. The
// delete error is returned so the scheduled caller records a failed run.
func PurgeExpiredMCPCalls(ctx context.Context, db *gorm.DB, cfg config.Config) error {
	if cfg.MCPCallRetentionDays <= 0 {
		return nil
	}
	cutoff := Now().UTC().Add(-time.Duration(cfg.MCPCallRetentionDays) * 24 * time.Hour)

	result := db.Exec(`DELETE FROM mcp_tool_calls WHERE created_at < ?`, cutoff)
	if result.Error != nil {
		logger.Ctx(ctx).Error().Err(result.Error).
			Str(logger.FieldEvent, "mcp_call_purge_failed").
			Str(logger.FieldComponent, logger.ComponentScheduler).
			Msg("mcp call purge: failed to delete expired rows")
		return result.Error
	}
	if result.RowsAffected > 0 {
		logger.Ctx(ctx).Info().
			Int64("rows", result.RowsAffected).
			Time("cutoff", cutoff).
			Str(logger.FieldEvent, "mcp_call_purge_completed").
			Str(logger.FieldComponent, logger.ComponentScheduler).
			Msg("Purged expired MCP call history")
	}
	return nil
}

// PurgeExpiredMCPCallsScheduled is the cron entry point; it takes
// the job lock so concurrent instances do not double-purge, and passes the
// outcome to releaseJobLock so a failure is recorded as failed.
func PurgeExpiredMCPCallsScheduled(db *gorm.DB, cfg config.Config) (err error) {
	ctx := logger.JobContext(models.JobNameMCPCallPurge)

	acquired, lockErr := acquireJobLock(db, models.JobNameMCPCallPurge, mcpCallPurgeMinInterval)
	if lockErr != nil { // # pragma: no cover — this branch only propagates the error whose acquireJobLock cases are covered in job_lock_test.go
		return lockErr // # pragma: no cover — see the comment above
	}
	if !acquired {
		return nil
	}
	defer func() {
		if relErr := releaseJobLock(db, models.JobNameMCPCallPurge, err == nil); relErr != nil {
			logger.Ctx(ctx).Error().Err(relErr).
				Str(logger.FieldOperation, models.JobNameMCPCallPurge).
				Msg("mcp call purge: failed to release job lock")
			err = errors.Join(err, relErr)
		}
	}()

	return PurgeExpiredMCPCalls(ctx, db, cfg)
}
