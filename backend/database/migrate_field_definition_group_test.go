package database

import (
	"database/sql"
	"path/filepath"
	"testing"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// TestMigrationFieldDefinitionGroup covers 000074 (issue #1730): existing
// definitions survive the ADD COLUMN untouched and come out ungrouped (”), a
// grouped row can be written, and the down migration drops only the column.
func TestMigrationFieldDefinitionGroup(t *testing.T) {
	t.Parallel()
	dbPath := filepath.Join(t.TempDir(), "field-definition-group.db")
	sqlDB, err := sql.Open("sqlite", openDSN(dbPath))
	require.NoError(t, err)
	defer sqlDB.Close()

	m, err := newMigrator(sqlDB)
	require.NoError(t, err)
	require.NoError(t, m.Steps(73)) // everything before 000074

	_, err = sqlDB.Exec("INSERT INTO users (created_at, updated_at, username, password, email) VALUES (datetime('now'), datetime('now'), 'grp', 'x', 'grp@example.com')")
	require.NoError(t, err)
	var userID int64
	require.NoError(t, sqlDB.QueryRow("SELECT id FROM users WHERE username = 'grp'").Scan(&userID))
	_, err = sqlDB.Exec(`
		INSERT INTO field_definitions (id, created_at, updated_at, user_id, label, key, target, type, projection, sensitivity)
		VALUES ('d1', datetime('now'), datetime('now'), ?, 'Airline', 'airline', 'contact', 'string', 'internal-only', 'normal')`, userID)
	require.NoError(t, err)

	require.NoError(t, m.Steps(1)) // 000074

	var label, group string
	require.NoError(t, sqlDB.QueryRow("SELECT label, group_label FROM field_definitions WHERE id = 'd1'").Scan(&label, &group))
	assert.Equal(t, "Airline", label, "existing definition is preserved")
	assert.Equal(t, "", group, "existing definitions come out ungrouped")

	_, err = sqlDB.Exec("UPDATE field_definitions SET group_label = 'Travel profile' WHERE id = 'd1'")
	require.NoError(t, err)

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
	require.NoError(t, MigrateDown(dbPath)) // 000101_notification_channel_health
	require.NoError(t, MigrateDown(dbPath)) // 000100_custom_field_search_fts
	require.NoError(t, MigrateDown(dbPath)) // 000099_custom_field_retired_state
	require.NoError(t, MigrateDown(dbPath)) // 000098_relationship_edge_current_key
	require.NoError(t, MigrateDown(dbPath)) // 000097_user_favorite_countries
	require.NoError(t, MigrateDown(dbPath)) // 000096_webhook_include_sensitive
	require.NoError(t, MigrateDown(dbPath)) // 000095_notes_zero_date_backfill
	require.NoError(t, MigrateDown(dbPath)) // 000094_entity_search_fts
	require.NoError(t, MigrateDown(dbPath)) // 000093_import_run_issues
	require.NoError(t, MigrateDown(dbPath)) // 000092_share_grant_lifecycle
	require.NoError(t, MigrateDown(dbPath)) // 000091_reusable_entities
	require.NoError(t, MigrateDown(dbPath)) // rolls back 000088_contact_images
	require.NoError(t, MigrateDown(dbPath)) // rolls back 000087_note_images
	require.NoError(t, MigrateDown(dbPath)) // rolls back 000086_activity_images
	require.NoError(t, MigrateDown(dbPath)) // rolls back 000085_carddav_sync_scope
	require.NoError(t, MigrateDown(dbPath)) // rolls back 000084_contact_field_overrides
	require.NoError(t, MigrateDown(dbPath)) // rolls back 000083_activity_end_date
	require.NoError(t, MigrateDown(dbPath)) // rolls back 000082_self_contact_ambient_set
	require.NoError(t, MigrateDown(dbPath)) // rolls back 000081_contact_trash
	require.NoError(t, MigrateDown(dbPath)) // rolls back 000080_circle_description_color
	require.NoError(t, MigrateDown(dbPath)) // rolls back 000079_relationship_edge_dates
	require.NoError(t, MigrateDown(dbPath)) // rolls back 000078_app_password_scopes
	require.NoError(t, MigrateDown(dbPath)) // rolls back 000077_user_time_format
	require.NoError(t, MigrateDown(dbPath)) // rolls back 000076_target_closeness
	require.NoError(t, MigrateDown(dbPath)) // rolls back 000075_contact_ambient
	require.NoError(t, MigrateDown(dbPath)) // rolls back 000074

	reopened, err := sql.Open("sqlite", openDSN(dbPath))
	require.NoError(t, err)
	defer reopened.Close()
	require.NoError(t, reopened.QueryRow("SELECT label FROM field_definitions WHERE id = 'd1'").Scan(&label))
	assert.Equal(t, "Airline", label, "down keeps the definition")
	var n int
	require.NoError(t, reopened.QueryRow("SELECT COUNT(*) FROM pragma_table_info('field_definitions') WHERE name = 'group_label'").Scan(&n))
	assert.Equal(t, 0, n, "down drops the column")
}
