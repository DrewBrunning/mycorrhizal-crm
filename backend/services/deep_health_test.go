package services

import (
	"context"
	"testing"
	"time"

	"mycorrhizal/config"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

func TestDeepHealthSnapshot_HealthyBaseline(t *testing.T) {
	ResetDeepHealthCache()
	defer ResetDeepHealthCache()
	db := freshDB(t, "deep-baseline.db")

	h := DeepHealthSnapshot(context.Background(), db, config.Config{})
	assert.Equal(t, "healthy", h.Status)
	assert.Equal(t, DeepStatusOK, h.Database.Status)
	assert.Equal(t, DeepStatusOK, h.Migrations.Status)
	assert.Equal(t, DeepStatusNotConfigured, h.IntegrityCheck.Status)
	assert.Equal(t, DeepStatusNotConfigured, h.DataIntegrity.Status)
	assert.Empty(t, h.Integrations)
}

// The data-invariant pass (issue #460) is its own facet, gated by the same
// DB_INTEGRITY_CHECK_ENABLED flag but read from its own check-name row, so an
// operator sees "storage ok / data degraded" (or vice versa) distinctly.
func TestDeepHealthSnapshot_DataIntegrityFacetIsDistinct(t *testing.T) {
	ResetDeepHealthCache()
	defer ResetDeepHealthCache()
	SetDeepHealthCacheTTL(0)
	defer SetDeepHealthCacheTTL(30 * time.Second)

	db := freshDB(t, "deep-data-integrity.db")
	cfg := config.Config{DBIntegrityCheckEnabled: true, DBIntegrityCheckIntervalHours: 24}

	// Storage pass recorded OK, data pass recorded a failure.
	require.NoError(t, db.Create(&models.OperationalCheckResult{
		CheckName: models.JobNameDBIntegrityCheck, Status: models.OpCheckStatusOK, CheckedAt: time.Now(),
	}).Error)
	require.NoError(t, db.Create(&models.OperationalCheckResult{
		CheckName: models.CheckNameDataIntegrity, Status: models.OpCheckStatusFailed,
		Detail: "relationship_edge.endpoint_missing x1", CheckedAt: time.Now(),
	}).Error)

	h := DeepHealthSnapshot(context.Background(), db, cfg)
	assert.Equal(t, DeepStatusOK, h.IntegrityCheck.Status)
	assert.Equal(t, DeepStatusDegraded, h.DataIntegrity.Status)
	assert.Equal(t, "degraded", h.Status, "a data-invariant failure degrades the overall picture")
}

func TestDeepHealthSnapshot_CachesSlowSection(t *testing.T) {
	ResetDeepHealthCache()
	prev := SetDeepHealthCacheTTL(time.Minute)
	defer func() { SetDeepHealthCacheTTL(prev); ResetDeepHealthCache() }()

	db := freshDB(t, "deep-cache.db")
	cfg := config.Config{DBIntegrityCheckEnabled: true, DBIntegrityCheckIntervalHours: 24}

	// First call: enabled but no recorded result -> integrity_check degraded,
	// and that result is now cached.
	first := DeepHealthSnapshot(context.Background(), db, cfg)
	require.Equal(t, DeepStatusDegraded, first.IntegrityCheck.Status)

	// Record an OK result AFTER the cache is warm.
	require.NoError(t, db.Create(&models.OperationalCheckResult{
		CheckName: models.JobNameDBIntegrityCheck, Status: models.OpCheckStatusOK, CheckedAt: time.Now(),
	}).Error)

	// Still served from cache -> unchanged.
	cached := DeepHealthSnapshot(context.Background(), db, cfg)
	assert.Equal(t, DeepStatusDegraded, cached.IntegrityCheck.Status, "slow section must be cached")

	// After a reset it recomputes and sees the OK row.
	ResetDeepHealthCache()
	fresh := DeepHealthSnapshot(context.Background(), db, cfg)
	assert.Equal(t, DeepStatusOK, fresh.IntegrityCheck.Status)
}

func TestDeepHealthSnapshot_UnreachableEmailDegradesOverallNot503(t *testing.T) {
	ResetDeepHealthCache()
	defer ResetDeepHealthCache()
	db := freshDB(t, "deep-email.db")

	cfg := config.Config{
		UseSMTP:  true,
		SMTPHost: "127.0.0.1",
		SMTPPort: 1, // nothing listens here
	}
	h := DeepHealthSnapshot(context.Background(), db, cfg)

	require.Contains(t, h.Integrations, "email")
	assert.Equal(t, DeepStatusDegraded, h.Integrations["email"].Status)
	assert.Equal(t, "degraded", h.Status, "an unreachable optional integration is degraded, never unhealthy")
	assert.NotEqual(t, DeepStatusUnhealthy, h.Status)
}

func TestDeepHealthSnapshot_StaleOKResultIsDegraded(t *testing.T) {
	ResetDeepHealthCache()
	defer ResetDeepHealthCache()
	db := freshDB(t, "deep-stale.db")

	// An ok result, but older than 2x the 24h interval -> the job has silently
	// stopped running.
	require.NoError(t, db.Create(&models.OperationalCheckResult{
		CheckName: models.JobNameDBIntegrityCheck,
		Status:    models.OpCheckStatusOK,
		CheckedAt: time.Now().Add(-72 * time.Hour),
	}).Error)

	h := DeepHealthSnapshot(context.Background(), db, config.Config{
		DBIntegrityCheckEnabled: true, DBIntegrityCheckIntervalHours: 24,
	})
	assert.Equal(t, DeepStatusDegraded, h.IntegrityCheck.Status)
	assert.Contains(t, h.IntegrityCheck.Reason, "stale")
}

func TestDeepHealthSnapshot_MigrationBehindIsDegraded(t *testing.T) {
	ResetDeepHealthCache()
	defer ResetDeepHealthCache()
	db := freshDB(t, "deep-migration.db")
	require.NoError(t, db.Exec("UPDATE schema_migrations SET version = version - 1").Error)

	h := DeepHealthSnapshot(context.Background(), db, config.Config{})
	assert.Equal(t, DeepStatusDegraded, h.Migrations.Status)
	assert.Contains(t, h.Migrations.Reason, "behind the binary")
	assert.Equal(t, "degraded", h.Status)
}

func TestDeepHealthSnapshot_MigrationAheadIsDegraded(t *testing.T) {
	ResetDeepHealthCache()
	defer ResetDeepHealthCache()
	db := freshDB(t, "deep-migration-ahead.db")
	// The database knows a migration this binary does not — a rollback in
	// progress, the same state the startup path refuses on (issue #439). The
	// health check must name it, not silently report healthy.
	require.NoError(t, db.Exec("UPDATE schema_migrations SET version = version + 1").Error)

	h := DeepHealthSnapshot(context.Background(), db, config.Config{})
	assert.Equal(t, DeepStatusDegraded, h.Migrations.Status)
	assert.Contains(t, h.Migrations.Reason, "ahead of the binary")
	assert.Contains(t, h.Migrations.Reason, "rolled back")
	assert.Equal(t, "degraded", h.Status)
}

func TestDeepHealthSnapshot_DatabaseDownIsUnhealthy(t *testing.T) {
	ResetDeepHealthCache()
	defer ResetDeepHealthCache()
	db := freshDB(t, "deep-dbdown.db")
	sqlDB, _ := db.DB()
	require.NoError(t, sqlDB.Close())

	h := DeepHealthSnapshot(context.Background(), db, config.Config{})
	assert.Equal(t, DeepStatusUnhealthy, h.Database.Status)
	assert.Equal(t, DeepStatusUnhealthy, h.Status)
}

// A client that aborts /health mid-request (a browser navigating away, a
// probe timing out) cancels the request context. That says nothing about the
// database, so it must not read as "database unreachable" (issues #3363,
// #3373: it 503'd and logged an error that failed the E2E log guard).
func TestDeepHealthSnapshot_CanceledRequestContextIsNotDatabaseDown(t *testing.T) {
	ResetDeepHealthCache()
	defer ResetDeepHealthCache()
	db := freshDB(t, "deep-canceled-ctx.db")

	ctx, cancel := context.WithCancel(context.Background())
	cancel()

	h := DeepHealthSnapshot(ctx, db, config.Config{})
	assert.Equal(t, DeepStatusOK, h.Database.Status)
	assert.Equal(t, "healthy", h.Status)
}

func TestDeepHealthSnapshot_PushAPNSReflectsRelayConfiguration(t *testing.T) {
	ResetDeepHealthCache()
	defer ResetDeepHealthCache()
	SetDeepHealthCacheTTL(0)
	defer SetDeepHealthCacheTTL(30 * time.Second)
	db := freshDB(t, "deep-apns.db")

	without := DeepHealthSnapshot(context.Background(), db, config.Config{})
	_, present := without.Integrations["push_apns"]
	assert.False(t, present, "an unset APNS relay adds no push_apns integration entry")

	with := DeepHealthSnapshot(context.Background(), db, config.Config{
		APNSRelayURL: "https://relay.example.com/apns",
	})
	detail, present := with.Integrations["push_apns"]
	require.True(t, present)
	assert.Equal(t, DeepStatusOK, detail.Status)

	bad := DeepHealthSnapshot(context.Background(), db, config.Config{
		APNSRelayURL: "http://relay.example.com/apns",
	})
	detail, present = bad.Integrations["push_apns"]
	require.True(t, present)
	assert.Equal(t, DeepStatusDegraded, detail.Status)
	assert.Equal(t, "misconfigured", detail.Reason)
}
