package database

import (
	"database/sql"
	"path/filepath"
	"testing"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// TestMigrationsAddDeviceAuthorizations covers 000103 (issue #3440): the
// RFC 8628 flow table starts empty, its status CHECK, unique code hashes and
// user FK hold, a pending row needs no user, deleting the user removes its
// flows, and the down migration drops only that table.
func TestMigrationsAddDeviceAuthorizations(t *testing.T) {
	dbPath := filepath.Join(t.TempDir(), "device-auth.db")
	require.NoError(t, MigrateUp(dbPath))

	sqlDB, err := sql.Open("sqlite", openDSN(dbPath))
	require.NoError(t, err)
	_, err = sqlDB.Exec(`INSERT INTO users (created_at, updated_at, username, password, email) VALUES (datetime('now'), datetime('now'), 'device-auth', 'x', 'd@example.com')`)
	require.NoError(t, err)
	var userID int64
	require.NoError(t, sqlDB.QueryRow("SELECT id FROM users WHERE username = 'device-auth'").Scan(&userID))

	var n int64
	require.NoError(t, sqlDB.QueryRow("SELECT COUNT(*) FROM device_authorizations").Scan(&n))
	assert.Zero(t, n, "the table starts empty; there is nothing to backfill")

	ins := `INSERT INTO device_authorizations (created_at, updated_at, device_code_hash, user_code_hash, client_id, client_name, scopes, status, user_id, expires_at, interval_seconds) VALUES (datetime('now'), datetime('now'), ?, ?, 'cli', 'Pixel', 'api:read', ?, ?, datetime('now', '+10 minutes'), 5)`
	_, err = sqlDB.Exec(ins, "d1", "u1", "pending", nil)
	require.NoError(t, err, "a pending flow has no user yet")
	_, err = sqlDB.Exec(ins, "d2", "u2", "approved", userID)
	require.NoError(t, err)
	_, err = sqlDB.Exec(ins, "d3", "u3", "expired", nil)
	assert.Error(t, err, "status is CHECK-constrained; expiry is derived, never stored")
	_, err = sqlDB.Exec(ins, "d1", "u4", "pending", nil)
	assert.Error(t, err, "device_code_hash is unique")
	_, err = sqlDB.Exec(ins, "d5", "u1", "pending", nil)
	assert.Error(t, err, "user_code_hash is unique")
	_, err = sqlDB.Exec(ins, "d6", "u6", "approved", 424242)
	assert.Error(t, err, "user_id is a foreign key")
	_, err = sqlDB.Exec(`INSERT INTO device_authorizations (created_at, updated_at, device_code_hash, user_code_hash, client_name, scopes, status, expires_at, interval_seconds) VALUES (datetime('now'), datetime('now'), 'd7', 'u7', 'Pixel', '', 'pending', datetime('now'), 5)`)
	assert.Error(t, err, "client_id is NOT NULL: every flow is bound to the client that started it")

	_, err = sqlDB.Exec("DELETE FROM users WHERE id = ?", userID)
	require.NoError(t, err)
	require.NoError(t, sqlDB.QueryRow("SELECT COUNT(*) FROM device_authorizations").Scan(&n))
	assert.EqualValues(t, 1, n, "deleting the user removes its flows; the unowned pending flow stays")
	require.NoError(t, sqlDB.Close())
	require.NoError(t, MigrateDown(dbPath)) // 000111_session_device_grant
	require.NoError(t, MigrateDown(dbPath)) // 000110_self_contact_initialized
	require.NoError(t, MigrateDown(dbPath)) // 000109_saved_contact_views

	require.NoError(t, MigrateDown(dbPath)) // 000108_link_field_type_gaming_defaults
	require.NoError(t, MigrateDown(dbPath)) // 000107_notification_channel_health_apns
	require.NoError(t, MigrateDown(dbPath)) // 000106_secret_field_values_atrest

	require.NoError(t, MigrateDown(dbPath)) // 000105_birthday_filter
	require.NoError(t, MigrateDown(dbPath)) // 000104_sync_terminal_reason_params
	require.NoError(t, MigrateDown(dbPath)) // 000103
	db2, err := sql.Open("sqlite", openDSN(dbPath))
	require.NoError(t, err)
	defer db2.Close()
	require.NoError(t, db2.QueryRow("SELECT COUNT(*) FROM sqlite_master WHERE name LIKE '%device_authorizations%'").Scan(&n))
	assert.Zero(t, n, "the down migration drops the table and its indexes")
	require.NoError(t, db2.QueryRow("SELECT COUNT(*) FROM sqlite_master WHERE name = 'mcp_tool_calls'").Scan(&n))
	assert.EqualValues(t, 1, n, "the previous migration's table is untouched")
}
