package database

import (
	"database/sql"
	"path/filepath"
	"testing"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// TestMigrationsAddSyncTerminalReasonParams covers 000104 (issue #3451): both
// subscription tables gain terminal_reason_params defaulting to ” so existing
// rows (including ones already in a terminal state) keep every prior field,
// and the down migration drops only that column.
func TestMigrationsAddSyncTerminalReasonParams(t *testing.T) {
	dbPath := filepath.Join(t.TempDir(), "terminal-params.db")
	require.NoError(t, MigrateUp(dbPath))
	// Step back to 000103, seed rows as they existed before, then migrate up.
	require.NoError(t, MigrateDown(dbPath)) // 000111_session_device_grant
	require.NoError(t, MigrateDown(dbPath)) // 000110_self_contact_initialized
	require.NoError(t, MigrateDown(dbPath)) // 000109_saved_contact_views
	require.NoError(t, MigrateDown(dbPath)) // 000108_link_field_type_gaming_defaults
	require.NoError(t, MigrateDown(dbPath)) // 000107_notification_channel_health_apns
	require.NoError(t, MigrateDown(dbPath)) // 000106_secret_field_values_atrest
	require.NoError(t, MigrateDown(dbPath)) // 000105_birthday_filter
	require.NoError(t, MigrateDown(dbPath)) // 000104_sync_terminal_reason_params

	sqlDB, err := sql.Open("sqlite", openDSN(dbPath))
	require.NoError(t, err)
	_, err = sqlDB.Exec(`INSERT INTO users (created_at, updated_at, username, password, email) VALUES (datetime('now'), datetime('now'), 'tp', 'x', 'tp@example.com')`)
	require.NoError(t, err)
	_, err = sqlDB.Exec(`INSERT INTO contact_subscriptions (created_at, updated_at, user_id, name, url, terminal_failure_at, terminal_reason) VALUES (datetime('now'), datetime('now'), 1, 'Book', 'https://dav.example.com/a/', datetime('now'), 'auth-expiry')`)
	require.NoError(t, err)
	_, err = sqlDB.Exec(`INSERT INTO calendar_subscriptions (created_at, updated_at, user_id, name, url, terminal_failure_at, terminal_reason) VALUES (datetime('now'), datetime('now'), 1, 'Cal', 'https://dav.example.com/c/', datetime('now'), 'remote-resource-deleted')`)
	require.NoError(t, err)
	require.NoError(t, sqlDB.Close())

	require.NoError(t, MigrateUp(dbPath))
	db2, err := sql.Open("sqlite", openDSN(dbPath))
	require.NoError(t, err)
	var reason, params string
	require.NoError(t, db2.QueryRow(`SELECT terminal_reason, terminal_reason_params FROM contact_subscriptions`).Scan(&reason, &params))
	assert.Equal(t, "auth-expiry", reason, "existing terminal state is preserved")
	assert.Empty(t, params, "an existing row reads the documented default")
	require.NoError(t, db2.QueryRow(`SELECT terminal_reason, terminal_reason_params FROM calendar_subscriptions`).Scan(&reason, &params))
	assert.Equal(t, "remote-resource-deleted", reason)
	assert.Empty(t, params)
	require.NoError(t, db2.Close())
	require.NoError(t, MigrateDown(dbPath)) // 000111_session_device_grant
	require.NoError(t, MigrateDown(dbPath)) // 000110_self_contact_initialized
	require.NoError(t, MigrateDown(dbPath)) // 000109_saved_contact_views

	require.NoError(t, MigrateDown(dbPath)) // 000108_link_field_type_gaming_defaults
	require.NoError(t, MigrateDown(dbPath)) // 000107_notification_channel_health_apns
	require.NoError(t, MigrateDown(dbPath)) // 000106_secret_field_values_atrest

	require.NoError(t, MigrateDown(dbPath)) // 000105_birthday_filter
	require.NoError(t, MigrateDown(dbPath)) // 000104
	db3, err := sql.Open("sqlite", openDSN(dbPath))
	require.NoError(t, err)
	defer db3.Close()
	var n int64
	require.NoError(t, db3.QueryRow(`SELECT COUNT(*) FROM pragma_table_info('contact_subscriptions') WHERE name = 'terminal_reason_params'`).Scan(&n))
	assert.Zero(t, n, "the down migration drops the column")
	require.NoError(t, db3.QueryRow(`SELECT COUNT(*) FROM pragma_table_info('calendar_subscriptions') WHERE name = 'terminal_reason_params'`).Scan(&n))
	assert.Zero(t, n)
	require.NoError(t, db3.QueryRow(`SELECT COUNT(*) FROM pragma_table_info('contact_subscriptions') WHERE name = 'terminal_reason'`).Scan(&n))
	assert.EqualValues(t, 1, n, "the previous column is untouched")
	var rows int64
	require.NoError(t, db3.QueryRow(`SELECT COUNT(*) FROM contact_subscriptions`).Scan(&rows))
	assert.EqualValues(t, 1, rows, "rolling back keeps the rows")
}
