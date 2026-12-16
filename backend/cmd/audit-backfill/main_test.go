package main

import (
	"path/filepath"
	"testing"

	"mycorrhizal/atrest"
	"mycorrhizal/database"
	"mycorrhizal/models"

	"github.com/stretchr/testify/require"
)

func TestDbPath_DefaultAndEnv(t *testing.T) {
	require.Equal(t, defaultDBPath, dbPath(), "dbPath must default to the server's SQLITE_DB_PATH default")
	t.Setenv("SQLITE_DB_PATH", "/tmp/custom.db")
	require.Equal(t, "/tmp/custom.db", dbPath())
}

func TestRun_BackfillsLegacyRows(t *testing.T) {
	// Seed rows the way pre-000034 code wrote them: no hash. After run(), the
	// chain must be complete and verify clean.
	path := filepath.Join(t.TempDir(), "backfill.db")
	db, err := database.InitDB(path)
	require.NoError(t, err)
	user := models.User{Username: "backfill", Password: "password123!A", Email: "backfill@example.com"}
	require.NoError(t, db.Create(&user).Error)
	legacy := []models.AuditEvent{
		{EntityType: models.AuditEntityAuth, EntityID: "alice", Operation: models.AuditOpLogin, UserID: user.ID},
		{EntityType: models.AuditEntityAuth, EntityID: "alice", Operation: models.AuditOpLoginFailed, UserID: user.ID},
	}
	for _, e := range legacy {
		require.NoError(t, db.Create(&e).Error)
	}

	gaps, err := models.VerifyAuditChain(db)
	require.NoError(t, err)
	require.NotEmpty(t, gaps, "the seeded rows must be backfill-pending before run()")

	require.NoError(t, run(path))

	gaps, err = models.VerifyAuditChain(db)
	require.NoError(t, err)
	require.Empty(t, gaps, "run() must complete the chain")
}

func TestRun_OpenFailure(t *testing.T) {
	err := run(filepath.Join(t.TempDir(), "no", "such", "dir", "x.db"))
	require.ErrorContains(t, err, "failed to open database")
}

func TestRun_EncryptedAuditRowsBackfill(t *testing.T) {
	t.Setenv("JWT_SECRET_KEY", "audit-cli-test-secret-key-32+chars-long")
	t.Setenv("DATA_ENCRYPTION_KEY", "")
	t.Setenv("DATA_ENCRYPTION_KEY_FILE", "")
	t.Cleanup(atrest.ResetForTest)
	path := filepath.Join(t.TempDir(), "enc.db")
	db, err := database.InitDB(path)
	require.NoError(t, err)
	kek, err := atrest.EncryptionKey()
	require.NoError(t, err)
	require.NoError(t, atrest.Initialize(db, kek))
	user := models.User{Username: "enc", Password: "password123!A", Email: "enc@example.com"}
	require.NoError(t, db.Create(&user).Error)
	require.NoError(t, db.Create(&models.AuditEvent{
		EntityType: models.AuditEntityAuth, EntityID: "a", Operation: models.AuditOpLogin, UserID: user.ID,
		BeforeSnapshot: `{"secret":"x"}`,
	}).Error)
	atrest.ResetForTest()

	require.NoError(t, run(path), "backfill must read encrypted snapshots (issue #3731)")
	atrest.ResetForTest()
	db2, err := database.OpenMigratedFile(path)
	require.NoError(t, err)
	require.NoError(t, atrest.Initialize(db2, kek))
	gaps, err := models.VerifyAuditChain(db2)
	require.NoError(t, err)
	require.Empty(t, gaps)
}

func TestRun_StaleSchemaIsRefusedNotMigrated(t *testing.T) {
	path := filepath.Join(t.TempDir(), "stale.db")
	_, err := database.InitDB(path)
	require.NoError(t, err)
	require.NoError(t, database.MigrateDown(path))
	before, _, _, err := database.MigrationVersion(path)
	require.NoError(t, err)
	require.ErrorContains(t, run(path), "schema version")
	after, _, _, err := database.MigrationVersion(path)
	require.NoError(t, err)
	require.Equal(t, before, after, "audit-backfill must not migrate the file")
	require.NoDirExists(t, filepath.Join(filepath.Dir(path), "pre-migration"))
}
