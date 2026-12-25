package database

import (
	"database/sql"
	"path/filepath"
	"testing"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// TestMigrationsAddBirthdayFilter covers 000105 (issue #3441). Existing users
// and circles must keep today's behaviour (mode 'all', circle not selected)
// with no backfill, the mode is CHECK-constrained, and the down migration
// drops exactly the two columns while leaving the user and circle rows intact.
func TestMigrationsAddBirthdayFilter(t *testing.T) {
	dbPath := filepath.Join(t.TempDir(), "birthday-filter.db")
	sqlDB, err := sql.Open("sqlite", openDSN(dbPath))
	require.NoError(t, err)
	m, err := newMigrator(sqlDB)
	require.NoError(t, err)
	require.NoError(t, m.Steps(104), "everything before 000105")

	_, err = sqlDB.Exec(`INSERT INTO users (created_at, updated_at, username, password, email) VALUES (datetime('now'), datetime('now'), 'bf', 'x', 'bf@example.com')`)
	require.NoError(t, err)
	var userID int64
	require.NoError(t, sqlDB.QueryRow("SELECT id FROM users WHERE username = 'bf'").Scan(&userID))
	_, err = sqlDB.Exec(`INSERT INTO circles (id, created_at, updated_at, user_id, name) VALUES ('c1', datetime('now'), datetime('now'), ?, 'Family')`, userID)
	require.NoError(t, err)
	require.NoError(t, sqlDB.Close())

	require.NoError(t, MigrateUp(dbPath))
	db, err := sql.Open("sqlite", openDSN(dbPath))
	require.NoError(t, err)

	var mode string
	require.NoError(t, db.QueryRow("SELECT birthday_filter_mode FROM users WHERE id = ?", userID).Scan(&mode))
	assert.Equal(t, "all", mode, "an existing user keeps today's behaviour")
	var flag int
	require.NoError(t, db.QueryRow("SELECT birthday_filter FROM circles WHERE id = 'c1'").Scan(&flag))
	assert.Zero(t, flag, "an existing circle is not part of any filter")

	_, err = db.Exec("UPDATE users SET birthday_filter_mode = 'include' WHERE id = ?", userID)
	require.NoError(t, err)
	_, err = db.Exec("UPDATE users SET birthday_filter_mode = 'bogus' WHERE id = ?", userID)
	assert.Error(t, err, "mode is CHECK-constrained")
	require.NoError(t, db.Close())
	require.NoError(t, MigrateDown(dbPath)) // 000111_session_device_grant
	require.NoError(t, MigrateDown(dbPath)) // 000110_self_contact_initialized
	require.NoError(t, MigrateDown(dbPath)) // 000109_saved_contact_views

	require.NoError(t, MigrateDown(dbPath)) // 000108_link_field_type_gaming_defaults
	require.NoError(t, MigrateDown(dbPath)) // 000107_notification_channel_health_apns
	require.NoError(t, MigrateDown(dbPath)) // 000106_secret_field_values_atrest

	require.NoError(t, MigrateDown(dbPath)) // 000105_birthday_filter
	db2, err := sql.Open("sqlite", openDSN(dbPath))
	require.NoError(t, err)
	defer db2.Close()
	_, err = db2.Exec("SELECT birthday_filter_mode FROM users")
	assert.Error(t, err, "the down migration drops users.birthday_filter_mode")
	_, err = db2.Exec("SELECT birthday_filter FROM circles")
	assert.Error(t, err, "the down migration drops circles.birthday_filter")
	var users, circles int
	require.NoError(t, db2.QueryRow("SELECT COUNT(*) FROM users WHERE id = ?", userID).Scan(&users))
	require.NoError(t, db2.QueryRow("SELECT COUNT(*) FROM circles WHERE id = 'c1'").Scan(&circles))
	assert.Equal(t, 1, users, "the user row survives a rollback")
	assert.Equal(t, 1, circles, "the circle row survives a rollback")

	require.NoError(t, MigrateUp(dbPath), "the migration re-applies after a rollback")
}
