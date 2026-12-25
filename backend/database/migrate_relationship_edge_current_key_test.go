package database

import (
	"database/sql"
	"path/filepath"
	"testing"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// TestMigrationRelationshipEdgeCurrentKey covers 000098 (issue #3308): the
// full-tuple unique index from 000055 is replaced by a partial index scoped to
// open-ended rows, so an ended relationship no longer blocks a later one while
// two open-ended rows still collide. Existing rows must survive untouched.
func TestMigrationRelationshipEdgeCurrentKey(t *testing.T) {
	t.Parallel()
	dbPath := filepath.Join(t.TempDir(), "relationship-edge-current-key.db")
	sqlDB, err := sql.Open("sqlite", openDSN(dbPath))
	require.NoError(t, err)
	defer sqlDB.Close()

	m, err := newMigrator(sqlDB)
	require.NoError(t, err)
	// Everything up to but NOT including 000098.
	require.NoError(t, m.Steps(97))

	_, err = sqlDB.Exec(
		"INSERT INTO users (created_at, updated_at, username, password, email) VALUES (datetime('now'), datetime('now'), 'edge-current', 'x', 'edge-current@example.com')")
	require.NoError(t, err)
	var userID int64
	require.NoError(t, sqlDB.QueryRow("SELECT id FROM users WHERE username = 'edge-current'").Scan(&userID))

	insertEdge := func(id, endDate any) error {
		_, err := sqlDB.Exec(`
			INSERT INTO relationship_edges
				(id, created_at, updated_at, user_id, source_id, target_id, type, directional, source, confidence, status, sensitivity, end_date)
			VALUES (?, datetime('now'), datetime('now'), ?, 'src-uid', 'tgt-uid', 'friend_of', 0, 'user-confirmed', 1.0, 'confirmed', 'normal', ?)`,
			id, userID, endDate)
		return err
	}

	require.NoError(t, insertEdge("open", nil))

	// Apply exactly 000098.
	require.NoError(t, m.Steps(1))

	var oldCount, newCount int64
	require.NoError(t, sqlDB.QueryRow(
		"SELECT COUNT(*) FROM sqlite_master WHERE type='index' AND name='idx_relationship_edges_natural_key'",
	).Scan(&oldCount))
	assert.Zero(t, oldCount, "the full-tuple unique index must be replaced")
	require.NoError(t, sqlDB.QueryRow(
		"SELECT COUNT(*) FROM sqlite_master WHERE type='index' AND name='idx_relationship_edges_current_key'",
	).Scan(&newCount))
	assert.Equal(t, int64(1), newCount, "the partial current-key index must exist after 000098")

	// Existing rows survive untouched.
	var rows int64
	require.NoError(t, sqlDB.QueryRow("SELECT COUNT(*) FROM relationship_edges").Scan(&rows))
	assert.Equal(t, int64(1), rows)

	// A finished period with the same tuple is allowed next to the open one.
	require.NoError(t, insertEdge("ended", `{"year":2000}`),
		"an ended period does not collide with the current one")

	// A second open-ended row for the same tuple is still rejected.
	err = insertEdge("open-2", nil)
	require.Error(t, err, "two open-ended edges for one tuple must still collide")
	assert.Contains(t, err.Error(), "UNIQUE constraint failed: relationship_edges")

	// End the open period, then record a new one: the past period does not
	// block it. Two finished periods are distinct facts too.
	_, err = sqlDB.Exec("UPDATE relationship_edges SET end_date = ? WHERE id = 'open'", `{"year":1999}`)
	require.NoError(t, err)
	require.NoError(t, insertEdge("ended-2", `{"year":2001}`))
	require.NoError(t, insertEdge("open-3", nil), "a new open-ended period is allowed after an ended one")

	// A rollback over two legitimate periods cannot restore the old full-tuple
	// index without deleting one of them. It must fail loudly, not lose data.
	err = MigrateDown(dbPath)
	require.Error(t, err, "the down migration must refuse a database with multiple periods")
	assert.Contains(t, err.Error(), "UNIQUE constraint failed")

	// On a database that never recorded a second period the down migration is a
	// clean schema inverse.
	cleanPath := filepath.Join(t.TempDir(), "relationship-edge-current-key-clean.db")
	require.NoError(t, MigrateUp(cleanPath))
	require.NoError(t, MigrateDown(cleanPath)) // 000111_session_device_grant
	require.NoError(t, MigrateDown(cleanPath)) // 000110_self_contact_initialized
	require.NoError(t, MigrateDown(cleanPath)) // 000109_saved_contact_views
	require.NoError(t, MigrateDown(cleanPath)) // 000108_link_field_type_gaming_defaults
	require.NoError(t, MigrateDown(cleanPath)) // 000107_notification_channel_health_apns
	require.NoError(t, MigrateDown(cleanPath)) // 000106_secret_field_values_atrest
	require.NoError(t, MigrateDown(cleanPath)) // 000105_birthday_filter
	require.NoError(t, MigrateDown(cleanPath)) // 000104_sync_terminal_reason_params
	require.NoError(t, MigrateDown(cleanPath)) // 000103_device_authorizations
	require.NoError(t, MigrateDown(cleanPath)) // 000102_mcp_tool_calls
	require.NoError(t, MigrateDown(cleanPath)) // 000101_notification_channel_health
	require.NoError(t, MigrateDown(cleanPath)) // 000100_custom_field_search_fts
	require.NoError(t, MigrateDown(cleanPath)) // 000099_custom_field_retired_state
	require.NoError(t, MigrateDown(cleanPath)) // 000098_relationship_edge_current_key
	cleanDB, err := sql.Open("sqlite", openDSN(cleanPath))
	require.NoError(t, err)
	defer cleanDB.Close()
	require.NoError(t, cleanDB.QueryRow(
		"SELECT COUNT(*) FROM sqlite_master WHERE type='index' AND name='idx_relationship_edges_natural_key'",
	).Scan(&oldCount))
	assert.Equal(t, int64(1), oldCount, "the down migration must restore the pre-up index")
	require.NoError(t, cleanDB.QueryRow(
		"SELECT COUNT(*) FROM sqlite_master WHERE type='index' AND name='idx_relationship_edges_current_key'",
	).Scan(&newCount))
	assert.Zero(t, newCount, "the down migration must drop the current-key index")
}
