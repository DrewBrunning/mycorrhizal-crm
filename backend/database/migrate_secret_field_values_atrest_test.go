package database

import (
	"context"
	"database/sql"
	"path/filepath"
	"testing"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// Issue #3728: migration 000106 records the at-rest data-format boundary for
// secret custom-field values. It changes no schema, so it exists to refuse a
// downgrade: earlier binaries read field_values.value as plaintext JSON and
// would serve ciphertext for secret values. A database carrying encrypted
// custom-field values must not roll back; rollback is restore-from-backup.

func latestFieldValuesAtRestVersion(t *testing.T) uint {
	t.Helper()
	latest, err := LatestMigrationVersion()
	require.NoError(t, err)
	return latest
}

func TestMigrationSecretFieldValuesAtRest_DowngradeRefusesEncryptedValues(t *testing.T) {
	dbPath := filepath.Join(t.TempDir(), "fv-atrest.db")
	require.NoError(t, MigrateUp(dbPath))

	sqlDB, err := sql.Open("sqlite", openDSN(dbPath))
	require.NoError(t, err)
	_, err = sqlDB.Exec(`INSERT INTO users (created_at, updated_at, username, password, email)
		VALUES (datetime('now'), datetime('now'), 'fv-atrest', 'x', 'fv-atrest@example.com')`)
	require.NoError(t, err)
	var userID int64
	require.NoError(t, sqlDB.QueryRow("SELECT id FROM users WHERE username = 'fv-atrest'").Scan(&userID))
	_, err = sqlDB.Exec(`INSERT INTO field_definitions (id, user_id, label, key, target, type, projection, sensitivity, position, group_label, constraints)
		VALUES ('d-secret', ?, 'Secret', 'secret', 'contact', 'string', 'internal-only', 'secret', 0, '', '{}')`, userID)
	require.NoError(t, err)
	_, err = sqlDB.Exec(`INSERT INTO field_values (created_at, updated_at, field_definition_id, user_id, entity_id, value)
		VALUES (datetime('now'), datetime('now'), 'd-secret', ?, '11111111-1111-4111-8111-111111111111', 'encv1:main:AAAA')`, userID)
	require.NoError(t, err)
	require.NoError(t, sqlDB.Close())

	latest := latestFieldValuesAtRestVersion(t)
	require.GreaterOrEqual(t, latest, uint(108), "000107/000108 sit on top of the 000106 boundary")

	// First step back over the later migrations so the 000106 boundary is the
	// one being rolled back.
	require.NoError(t, MigrateDown(dbPath)) // 000111_session_device_grant
	require.NoError(t, MigrateDown(dbPath)) // 000110_self_contact_initialized
	require.NoError(t, MigrateDown(dbPath)) // 000109_saved_contact_views
	require.NoError(t, MigrateDown(dbPath)) // 000108_link_field_type_gaming_defaults
	require.NoError(t, MigrateDown(dbPath)) // 000107_notification_channel_health_apns

	err = MigrateDown(dbPath)
	require.Error(t, err, "rolling back over encrypted secret field values must be refused")
	assert.Contains(t, err.Error(), "cannot roll back 000106")

	var version uint
	var dirty bool
	sqlDB2, err := sql.Open("sqlite", openDSN(dbPath))
	require.NoError(t, err)
	require.NoError(t, sqlDB2.QueryRow("SELECT version, dirty FROM schema_migrations").Scan(&version, &dirty))
	assert.Equal(t, uint(106), version, "a refused downgrade leaves the applied version untouched")
	assert.Equal(t, latest-5, version)
	assert.False(t, dirty, "a refused downgrade must not leave schema_migrations dirty")

	// The .down.sql itself is the backstop for callers that drive the migrator
	// directly instead of MigrateDown's pre-flight.
	m, err := newMigrator(sqlDB2)
	require.NoError(t, err)
	err = m.Steps(-1)
	require.Error(t, err)
	assert.Contains(t, err.Error(), "cannot roll back 000106")
	require.NoError(t, sqlDB2.Close())
}

func TestMigrationSecretFieldValuesAtRest_DownGuardReportsUnreadableDatabase(t *testing.T) {
	t.Parallel()
	sqlDB, err := sql.Open("sqlite", openDSN(filepath.Join(t.TempDir(), "empty.db")))
	require.NoError(t, err)
	defer sqlDB.Close()
	err = migrateDownGuards[106](context.Background(), sqlDB)
	require.Error(t, err)
	assert.Contains(t, err.Error(), "failed to check for encrypted field values")
}

func TestMigrationSecretFieldValuesAtRest_NoSchemaChangeAndCleanDown(t *testing.T) {
	dbPath := filepath.Join(t.TempDir(), "fv-atrest-clean.db")
	require.NoError(t, MigrateUp(dbPath))

	latest := latestFieldValuesAtRestVersion(t)
	require.GreaterOrEqual(t, latest, uint(106), "issue #3728 adds migration 000106")

	sqlDB, err := sql.Open("sqlite", openDSN(dbPath))
	require.NoError(t, err)
	var version uint
	var dirty bool
	require.NoError(t, sqlDB.QueryRow("SELECT version, dirty FROM schema_migrations").Scan(&version, &dirty))
	assert.Equal(t, latest, version)
	assert.False(t, dirty)
	require.NoError(t, sqlDB.Close())

	// With no encrypted custom-field values, the no-op down rollbacks succeed,
	// including the 000106 boundary itself, and re-applying them is clean.
	require.NoError(t, MigrateDown(dbPath)) // 000111_session_device_grant
	require.NoError(t, MigrateDown(dbPath)) // 000110_self_contact_initialized
	require.NoError(t, MigrateDown(dbPath)) // 000109_saved_contact_views
	require.NoError(t, MigrateDown(dbPath)) // 000108_link_field_type_gaming_defaults
	require.NoError(t, MigrateDown(dbPath)) // 000107_notification_channel_health_apns
	require.NoError(t, MigrateDown(dbPath)) // 000106_secret_field_values_atrest
	sqlDB2, err := sql.Open("sqlite", openDSN(dbPath))
	require.NoError(t, err)
	require.NoError(t, sqlDB2.QueryRow("SELECT version, dirty FROM schema_migrations").Scan(&version, &dirty))
	assert.Equal(t, latest-6, version)
	assert.False(t, dirty)
	require.NoError(t, sqlDB2.Close())

	require.NoError(t, MigrateUp(dbPath), "the migration re-applies cleanly")
}
