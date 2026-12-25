package database

import (
	"database/sql"
	"path/filepath"
	"testing"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// TestMigrationsAddNotificationChannelHealth covers 000101 (issue #3157): the
// table is created empty beside existing delivery data, its unique key and
// check constraints hold, and the down migration drops only that table.
func TestMigrationsAddNotificationChannelHealth(t *testing.T) {
	dbPath := filepath.Join(t.TempDir(), "channel-health.db")
	require.NoError(t, MigrateUp(dbPath))

	sqlDB, err := sql.Open("sqlite", openDSN(dbPath))
	require.NoError(t, err)
	_, err = sqlDB.Exec(`INSERT INTO users (created_at, updated_at, username, password, email) VALUES (datetime('now'), datetime('now'), 'chan-health', 'x', 'c@example.com')`)
	require.NoError(t, err)
	var userID int64
	require.NoError(t, sqlDB.QueryRow("SELECT id FROM users WHERE username = 'chan-health'").Scan(&userID))

	var n int64
	require.NoError(t, sqlDB.QueryRow("SELECT COUNT(*) FROM notification_channel_health").Scan(&n))
	assert.Zero(t, n, "the table starts empty; existing deliveries are not backfilled")

	ins := `INSERT INTO notification_channel_health (user_id, channel, device_kind, device_id) VALUES (?, ?, ?, ?)`
	_, err = sqlDB.Exec(ins, userID, "ntfy", "", 0)
	require.NoError(t, err)
	_, err = sqlDB.Exec(ins, userID, "ntfy", "", 0)
	assert.Error(t, err, "one row per (user, channel, target)")
	_, err = sqlDB.Exec(ins, userID, "push", "web", 1)
	require.NoError(t, err)
	_, err = sqlDB.Exec(ins, userID, "push", "web", 2)
	require.NoError(t, err, "devices are separate rows")
	_, err = sqlDB.Exec(ins, userID, "sms", "", 0)
	assert.Error(t, err, "channel is CHECK-constrained")
	_, err = sqlDB.Exec(ins, userID, "push", "apns", 3)
	require.NoError(t, err, "apns is an accepted device_kind after 000107")
	_, err = sqlDB.Exec(ins, userID, "push", "apns", 4)
	require.NoError(t, err, "devices are separate rows")
	_, err = sqlDB.Exec(ins, userID, "push", "windows", 5)
	assert.Error(t, err, "device_kind is still CHECK-constrained")

	// The FK cascades with the user (SQLite needs foreign_keys on; openDSN does).
	_, err = sqlDB.Exec("DELETE FROM users WHERE id = ?", userID)
	require.NoError(t, err)
	require.NoError(t, sqlDB.QueryRow("SELECT COUNT(*) FROM notification_channel_health").Scan(&n))
	assert.Zero(t, n, "deleting the user removes its health rows")
	require.NoError(t, sqlDB.Close())
	require.NoError(t, MigrateDown(dbPath)) // 000111_session_device_grant
	require.NoError(t, MigrateDown(dbPath)) // 000110_self_contact_initialized
	require.NoError(t, MigrateDown(dbPath)) // 000109_saved_contact_views

	require.NoError(t, MigrateDown(dbPath)) // 000108_link_field_type_gaming_defaults
	require.NoError(t, MigrateDown(dbPath)) // 000107_notification_channel_health_apns

	require.NoError(t, MigrateDown(dbPath)) // 000106_secret_field_values_atrest

	require.NoError(t, MigrateDown(dbPath)) // 000105_birthday_filter
	require.NoError(t, MigrateDown(dbPath)) // 000104_sync_terminal_reason_params
	require.NoError(t, MigrateDown(dbPath)) // 000103_device_authorizations
	require.NoError(t, MigrateDown(dbPath)) // 000102_mcp_tool_calls
	require.NoError(t, MigrateDown(dbPath)) // 000101
	db2, err := sql.Open("sqlite", openDSN(dbPath))
	require.NoError(t, err)
	defer db2.Close()
	require.NoError(t, db2.QueryRow("SELECT COUNT(*) FROM sqlite_master WHERE name = 'notification_channel_health'").Scan(&n))
	assert.Zero(t, n, "the down migration drops the table")
	require.NoError(t, db2.QueryRow("SELECT COUNT(*) FROM sqlite_master WHERE name = 'notification_deliveries'").Scan(&n))
	assert.EqualValues(t, 1, n, "existing delivery data is untouched")
}

// TestMigrationsWidenNotificationChannelHealthForAPNS covers 000107 (issue
// #3905): the device_kind CHECK widens to accept 'apns' by rebuilding the
// table, every existing health row survives intact, and the down migration
// restores the old CHECK while dropping only the unrepresentable apns rows.
func TestMigrationsWidenNotificationChannelHealthForAPNS(t *testing.T) {
	dbPath := filepath.Join(t.TempDir(), "channel-health-apns.db")
	require.NoError(t, MigrateUpTo(dbPath, 106))

	sqlDB, err := sql.Open("sqlite", openDSN(dbPath))
	require.NoError(t, err)
	_, err = sqlDB.Exec(`INSERT INTO users (created_at, updated_at, username, password, email) VALUES (datetime('now'), datetime('now'), 'chan-apns', 'x', 'ca@example.com')`)
	require.NoError(t, err)
	var userID int64
	require.NoError(t, sqlDB.QueryRow("SELECT id FROM users WHERE username = 'chan-apns'").Scan(&userID))

	ins := `INSERT INTO notification_channel_health
		(created_at, updated_at, user_id, channel, device_kind, device_id, consecutive_failures,
		 last_failure_reason, last_failure_status)
		VALUES (datetime('now'), datetime('now'), ?, ?, ?, ?, ?, ?, ?)`
	_, err = sqlDB.Exec(ins, userID, "push", "apns", 1, 0, "", 0)
	assert.Error(t, err, "at 000106 apns is still rejected by the CHECK")

	_, err = sqlDB.Exec(ins, userID, "ntfy", "", 0, 2, "auth_rejected", 401)
	require.NoError(t, err)
	_, err = sqlDB.Exec(ins, userID, "push", "web", 7, 1, "unreachable", 0)
	require.NoError(t, err)
	var webID int64
	require.NoError(t, sqlDB.QueryRow("SELECT id FROM notification_channel_health WHERE device_kind = 'web'").Scan(&webID))
	require.NoError(t, sqlDB.Close())

	require.NoError(t, MigrateUp(dbPath)) // 000107

	sqlDB2, err := sql.Open("sqlite", openDSN(dbPath))
	require.NoError(t, err)
	var kind string
	var failures, status int
	require.NoError(t, sqlDB2.QueryRow(
		"SELECT device_kind, consecutive_failures, last_failure_status FROM notification_channel_health WHERE id = ?", webID,
	).Scan(&kind, &failures, &status))
	assert.Equal(t, "web", kind)
	assert.Equal(t, 1, failures)
	assert.Equal(t, 0, status)
	var count int64
	require.NoError(t, sqlDB2.QueryRow("SELECT COUNT(*) FROM notification_channel_health").Scan(&count))
	assert.Equal(t, int64(2), count, "existing rows survive the table rebuild")

	_, err = sqlDB2.Exec(ins, userID, "push", "apns", 8, 0, "", 0)
	require.NoError(t, err, "after 000107 apns rows are accepted")
	_, err = sqlDB2.Exec(ins, userID, "push", "apns", 8, 0, "", 0)
	assert.Error(t, err, "the unique target index is recreated")
	_, err = sqlDB2.Exec(ins, userID, "push", "apns", 9, 0, "", 0)
	require.NoError(t, err)
	require.NoError(t, sqlDB2.Close())

	require.NoError(t, MigrateDown(dbPath)) // 000111_session_device_grant
	require.NoError(t, MigrateDown(dbPath)) // 000110_self_contact_initialized
	require.NoError(t, MigrateDown(dbPath)) // roll back 000109_saved_contact_views
	require.NoError(t, MigrateDown(dbPath)) // roll back 000108_link_field_type_gaming_defaults
	require.NoError(t, MigrateDown(dbPath)) // roll back 000107

	sqlDB3, err := sql.Open("sqlite", openDSN(dbPath))
	require.NoError(t, err)
	defer sqlDB3.Close()
	require.NoError(t, sqlDB3.QueryRow("SELECT COUNT(*) FROM notification_channel_health").Scan(&count))
	assert.Equal(t, int64(2), count, "the rollback drops only the apns health rows")
	require.NoError(t, sqlDB3.QueryRow("SELECT COUNT(*) FROM notification_channel_health WHERE device_kind = 'apns'").Scan(&count))
	assert.Zero(t, count)
	_, err = sqlDB3.Exec(ins, userID, "push", "apns", 10, 0, "", 0)
	assert.Error(t, err, "the old device_kind CHECK is restored")
	require.NoError(t, MigrateUp(dbPath), "the migration re-applies after a rollback")
}
