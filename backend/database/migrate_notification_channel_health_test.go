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
	assert.Error(t, err, "device_kind is CHECK-constrained")

	// The FK cascades with the user (SQLite needs foreign_keys on; openDSN does).
	_, err = sqlDB.Exec("DELETE FROM users WHERE id = ?", userID)
	require.NoError(t, err)
	require.NoError(t, sqlDB.QueryRow("SELECT COUNT(*) FROM notification_channel_health").Scan(&n))
	assert.Zero(t, n, "deleting the user removes its health rows")
	require.NoError(t, sqlDB.Close())

	require.NoError(t, MigrateDown(dbPath)) // 000107_link_field_type_gaming_defaults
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
