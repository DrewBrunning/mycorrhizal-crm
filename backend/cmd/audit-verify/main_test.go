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

// newVerifyDB builds a real migrated database at path with a seeded, intact
// audit chain (one login event backfilled via RecomputeAuditChain).
func newVerifyDB(t *testing.T, path string) {
	t.Helper()
	db, err := database.InitDB(path)
	require.NoError(t, err)
	user := models.User{Username: "verify", Password: "password123!A", Email: "verify@example.com"}
	require.NoError(t, db.Create(&user).Error)
	require.NoError(t, db.Create(&models.AuditEvent{
		EntityType: models.AuditEntityAuth, EntityID: "alice", Operation: models.AuditOpLogin, UserID: user.ID,
	}).Error)
	require.NoError(t, models.RecomputeAuditChain(db))
}

func TestRun_IntactChainExitsZero(t *testing.T) {
	path := filepath.Join(t.TempDir(), "intact.db")
	newVerifyDB(t, path)
	require.Equal(t, 0, run(path), "an intact chain must exit 0")
}

func TestRun_GapExitsOne(t *testing.T) {
	// A row with no hash (pre-backfill) is the first gap the verifier reports.
	path := filepath.Join(t.TempDir(), "gap.db")
	db, err := database.InitDB(path)
	require.NoError(t, err)
	user := models.User{Username: "verifygap", Password: "password123!A", Email: "verifygap@example.com"}
	require.NoError(t, db.Create(&user).Error)
	require.NoError(t, db.Create(&models.AuditEvent{
		EntityType: models.AuditEntityAuth, EntityID: "alice", Operation: models.AuditOpLogin, UserID: user.ID,
	}).Error)
	require.Equal(t, 1, run(path), "a backfill-pending row must exit 1")
}

func TestRun_OpenFailureExitsOne(t *testing.T) {
	require.Equal(t, 1, run(filepath.Join(t.TempDir(), "no", "such", "dir", "x.db")),
		"an unopenable database must exit 1")
}

func TestRun_VerifyFailureExitsTwo(t *testing.T) {
	// A database whose audit_events read fails (table dropped) is a check
	// failure, not a gap: exit 2.
	path := filepath.Join(t.TempDir(), "verify-fail.db")
	newVerifyDB(t, path)
	db, err := database.InitDB(path)
	require.NoError(t, err)
	require.NoError(t, db.Exec("DROP TABLE audit_events").Error)
	require.Equal(t, 2, run(path), "a failed verification must exit 2")
}

// seedEncryptedAuditDB builds a migrated DB holding an audit row whose
// before_snapshot is ciphertext, then disarms the in-process engine so the
// tool under test must arm it itself (issue #3731).
func seedEncryptedAuditDB(t *testing.T, path string) {
	t.Helper()
	t.Setenv("JWT_SECRET_KEY", "audit-cli-test-secret-key-32+chars-long")
	t.Setenv("DATA_ENCRYPTION_KEY", "")
	t.Setenv("DATA_ENCRYPTION_KEY_FILE", "")
	t.Cleanup(atrest.ResetForTest)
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
	require.NoError(t, models.RecomputeAuditChain(db))
	var raw string
	require.NoError(t, db.Raw("SELECT before_snapshot FROM audit_events LIMIT 1").Scan(&raw).Error)
	require.Contains(t, raw, "encv1:")
	atrest.ResetForTest()
}

func TestRun_EncryptedAuditRowsVerify(t *testing.T) {
	path := filepath.Join(t.TempDir(), "enc.db")
	seedEncryptedAuditDB(t, path)
	require.Equal(t, 0, run(path), "encrypted audit snapshots must be readable (issue #3731)")
}

func TestRun_StaleSchemaIsRefusedNotMigrated(t *testing.T) {
	path := filepath.Join(t.TempDir(), "stale.db")
	newVerifyDB(t, path)
	require.NoError(t, database.MigrateDown(path))
	before, _, _, err := database.MigrationVersion(path)
	require.NoError(t, err)
	require.Equal(t, 1, run(path))
	after, _, _, err := database.MigrationVersion(path)
	require.NoError(t, err)
	require.Equal(t, before, after, "audit-verify must not migrate the file")
	require.NoDirExists(t, filepath.Join(filepath.Dir(path), "pre-migration"))
}
