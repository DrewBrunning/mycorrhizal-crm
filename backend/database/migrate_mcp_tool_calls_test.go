package database

import (
	"database/sql"
	"path/filepath"
	"testing"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// TestMigrationsAddMCPToolCalls covers 000102 (issue #3351): the history table
// starts empty, its CHECK constraints and user FK hold, a row survives its
// token being deleted (no token FK), and the down migration drops only that
// table.
func TestMigrationsAddMCPToolCalls(t *testing.T) {
	dbPath := filepath.Join(t.TempDir(), "mcp-calls.db")
	require.NoError(t, MigrateUp(dbPath))

	sqlDB, err := sql.Open("sqlite", openDSN(dbPath))
	require.NoError(t, err)
	_, err = sqlDB.Exec(`INSERT INTO users (created_at, updated_at, username, password, email) VALUES (datetime('now'), datetime('now'), 'mcp-hist', 'x', 'm@example.com')`)
	require.NoError(t, err)
	var userID int64
	require.NoError(t, sqlDB.QueryRow("SELECT id FROM users WHERE username = 'mcp-hist'").Scan(&userID))

	var n int64
	require.NoError(t, sqlDB.QueryRow("SELECT COUNT(*) FROM mcp_tool_calls").Scan(&n))
	assert.Zero(t, n, "the table starts empty; there is nothing to backfill")

	ins := `INSERT INTO mcp_tool_calls (user_id, api_token_id, credential_kind, tool, result, created_at) VALUES (?, ?, ?, 'search_contacts', ?, datetime('now'))`
	_, err = sqlDB.Exec(ins, userID, 999, "api_token", "succeeded")
	require.NoError(t, err, "api_token_id has no FK: history outlives the token")
	for _, result := range []string{"refused", "invalid", "error", "interrupted"} {
		_, err = sqlDB.Exec(ins, userID, nil, "session", result)
		require.NoError(t, err, result)
	}
	_, err = sqlDB.Exec(ins, userID, nil, "session", "exploded")
	assert.Error(t, err, "result is CHECK-constrained")
	_, err = sqlDB.Exec(ins, userID, nil, "oauth", "succeeded")
	assert.Error(t, err, "credential_kind is CHECK-constrained")
	_, err = sqlDB.Exec(ins, 424242, nil, "session", "succeeded")
	assert.Error(t, err, "user_id is a foreign key")

	_, err = sqlDB.Exec("DELETE FROM users WHERE id = ?", userID)
	require.NoError(t, err)
	require.NoError(t, sqlDB.QueryRow("SELECT COUNT(*) FROM mcp_tool_calls").Scan(&n))
	assert.Zero(t, n, "deleting the user removes its history")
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
	require.NoError(t, MigrateDown(dbPath)) // 000102
	db2, err := sql.Open("sqlite", openDSN(dbPath))
	require.NoError(t, err)
	defer db2.Close()
	require.NoError(t, db2.QueryRow("SELECT COUNT(*) FROM sqlite_master WHERE name LIKE '%mcp_tool_calls%'").Scan(&n))
	assert.Zero(t, n, "the down migration drops the table and its indexes")
	require.NoError(t, db2.QueryRow("SELECT COUNT(*) FROM sqlite_master WHERE name = 'notification_channel_health'").Scan(&n))
	assert.EqualValues(t, 1, n, "the previous migration's table is untouched")
}
