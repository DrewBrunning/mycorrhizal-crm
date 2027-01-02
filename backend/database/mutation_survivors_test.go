package database

// Edge tests for the database mutation-scope survivors (issue #4653).

import (
	"bytes"
	"context"
	"database/sql"
	"errors"
	"path/filepath"
	"testing"
	"time"

	"mycorrhizal/internal/logtest"

	"github.com/golang-migrate/migrate/v4/database"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

func TestBackupSetReportString_OmitsTheOrphanHeadingWhenEmpty(t *testing.T) {
	r := BackupSetReport{AttachmentsScanned: 1, PhotosScanned: 1}
	out := r.String()
	assert.NotContains(t, out, "orphan", "a clean report must not print a zero-orphan heading")
}

func TestOpenMigratedFileWithLogger_UsesTheSuppliedLogger(t *testing.T) {
	t.Parallel()
	dbPath := filepath.Join(t.TempDir(), "custom-logger.db")
	db, err := InitDB(dbPath)
	require.NoError(t, err)
	sqlDB, err := db.DB()
	require.NoError(t, err)
	require.NoError(t, sqlDB.Close())

	counter := NewQueryCounter()
	opened, err := OpenMigratedFileWithLogger(dbPath, counter)
	require.NoError(t, err)
	defer func() {
		sqlDB, err := opened.DB()
		require.NoError(t, err)
		require.NoError(t, sqlDB.Close())
	}()

	var one int
	require.NoError(t, opened.Raw("SELECT 1").Scan(&one).Error)
	assert.Greater(t, counter.Count(), int64(0), "the caller's logger must receive the query traces")
}

func TestNewGormLogger_LogsSlowQueriesAtThe200msThreshold(t *testing.T) {
	t.Parallel()
	var buf bytes.Buffer
	l := newGormLogger(&buf)
	l.Trace(context.Background(), time.Now().Add(-time.Second), func() (string, int64) {
		return "SELECT 1", 1
	}, nil)
	assert.Contains(t, buf.String(), "SLOW SQL", "a one-second query crosses the configured slow threshold")
}

func TestCloseMigrator_SuccessfulCloseDoesNotWarn(t *testing.T) {
	rec := logtest.Capture(t)
	dbPath := filepath.Join(t.TempDir(), "close-migrator.db")
	db, err := InitDB(dbPath)
	require.NoError(t, err)
	sqlDB, err := db.DB()
	require.NoError(t, err)
	m, err := newMigrator(sqlDB)
	require.NoError(t, err)
	closeMigrator(m)
	assert.NotContains(t, rec.String(), "failed to close migrator")
}

func TestMigrationEventRecorders_SuccessDoesNotLogAFailure(t *testing.T) {
	rec := logtest.Capture(t)
	dbPath := filepath.Join(t.TempDir(), "migration-event.db")
	db, err := InitDB(dbPath)
	require.NoError(t, err)
	sqlDB, err := db.DB()
	require.NoError(t, err)
	defer sqlDB.Close()

	recordMigrationEvent(sqlDB, 1, 2, time.Millisecond)
	assert.NotContains(t, rec.String(), "could not record migration_completed")

	recordMigrationFailedEvent(sqlDB, 1, 2, time.Millisecond, errors.New("boom"))
	assert.NotContains(t, rec.String(), "could not record migration_failed")

	recordPreMigrationBackupEvent(dbPath, 1, 2, dbPath)
	assert.NotContains(t, rec.String(), "could not record pre-migration backup")
}

func TestSQLiteDriverSetVersion_BoundarySemantics(t *testing.T) {
	newDriver := func(t *testing.T) *sqliteDriver {
		t.Helper()
		sqlDB, err := sql.Open("sqlite", openDSN(filepath.Join(t.TempDir(), "setversion.db")))
		require.NoError(t, err)
		t.Cleanup(func() { _ = sqlDB.Close() })
		drv, err := withInstance(sqlDB, &sqliteConfig{MigrationsTable: "schema_migrations"})
		require.NoError(t, err)
		return drv.(*sqliteDriver)
	}

	t.Run("version zero is stored", func(t *testing.T) {
		drv := newDriver(t)
		require.NoError(t, drv.SetVersion(0, false))
		version, dirty, err := drv.Version()
		require.NoError(t, err)
		assert.Equal(t, 0, version)
		assert.False(t, dirty)
	})

	t.Run("nil version clean leaves no row", func(t *testing.T) {
		drv := newDriver(t)
		require.NoError(t, drv.SetVersion(database.NilVersion, false))
		var rows int
		require.NoError(t, drv.db.QueryRow("SELECT COUNT(*) FROM schema_migrations").Scan(&rows))
		assert.Zero(t, rows)
	})

	t.Run("nil version dirty is stored", func(t *testing.T) {
		drv := newDriver(t)
		require.NoError(t, drv.SetVersion(database.NilVersion, true))
		version, dirty, err := drv.Version()
		require.NoError(t, err)
		assert.Equal(t, database.NilVersion, version)
		assert.True(t, dirty)
	})
}

func TestMigrateDown_DirtyDatabaseSkipsThePreflightGuard(t *testing.T) {
	dbPath := filepath.Join(t.TempDir(), "dirty-guarded.db")
	require.NoError(t, MigrateUp(dbPath))

	sqlDB, err := sql.Open("sqlite", openDSN(dbPath))
	require.NoError(t, err)
	_, err = sqlDB.Exec(`INSERT INTO users (created_at, updated_at, username, password, email)
		VALUES (datetime('now'), datetime('now'), 'dirty-guard', 'x', 'dirty-guard@example.com')`)
	require.NoError(t, err)
	var userID int64
	require.NoError(t, sqlDB.QueryRow("SELECT id FROM users WHERE username = 'dirty-guard'").Scan(&userID))
	_, err = sqlDB.Exec(`INSERT INTO field_definitions (id, user_id, label, key, target, type, projection, sensitivity, position, group_label, constraints)
		VALUES ('d-dirty', ?, 'Secret', 'secret', 'contact', 'string', 'internal-only', 'secret', 0, '', '{}')`, userID)
	require.NoError(t, err)
	_, err = sqlDB.Exec(`INSERT INTO field_values (created_at, updated_at, field_definition_id, user_id, entity_id, value)
		VALUES (datetime('now'), datetime('now'), 'd-dirty', ?, '11111111-1111-4111-8111-111111111111', 'encv1:main:AAAA')`, userID)
	require.NoError(t, err)
	_, err = sqlDB.Exec("UPDATE schema_migrations SET version = 106, dirty = 1")
	require.NoError(t, err)
	require.NoError(t, sqlDB.Close())

	err = MigrateDown(dbPath)
	require.Error(t, err, "a dirty database must not roll back")
	assert.NotContains(t, err.Error(), "cannot roll back 000106",
		"the pre-flight data guard must not run while the migration state is dirty")
}
