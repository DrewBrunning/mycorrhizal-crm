package database

import (
	"database/sql"
	"path/filepath"
	"testing"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// TestMigrationsAddStorageSamples covers 000043: the storage_samples table is
// created with its taken_at index, accepts a valid row, and the down migration
// drops it cleanly on a populated database. storage_samples holds only
// timestamps + byte counts for the daily storage sampler (issue #652), so
// there is no existing-data-preservation concern — the table is new.
func TestMigrationsAddStorageSamples(t *testing.T) {
	t.Parallel()
	dbPath := filepath.Join(t.TempDir(), "storage-samples.db")

	db, err := InitDB(dbPath)
	require.NoError(t, err, "full migration chain incl. 000043 must apply to an empty database")
	sqlDB, err := db.DB()
	require.NoError(t, err)

	var tableCount int64
	require.NoError(t, sqlDB.QueryRow(
		"SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name='storage_samples'",
	).Scan(&tableCount))
	assert.Equal(t, int64(1), tableCount)

	var idxCount int64
	require.NoError(t, sqlDB.QueryRow(
		"SELECT COUNT(*) FROM sqlite_master WHERE type='index' AND name='idx_storage_samples_taken_at'",
	).Scan(&idxCount))
	assert.Equal(t, int64(1), idxCount, "the taken_at index must exist for the windowed trend query")

	// A valid row inserts; defaults fill the per-directory byte columns.
	_, err = sqlDB.Exec(`
		INSERT INTO storage_samples (taken_at, database_bytes, fs_used_bytes, fs_total_bytes)
		VALUES (datetime('now', '-1 day'), 1048576, 53687091200, 107374182400)`)
	require.NoError(t, err)

	var rowCount int64
	require.NoError(t, sqlDB.QueryRow("SELECT COUNT(*) FROM storage_samples").Scan(&rowCount))
	assert.Equal(t, int64(1), rowCount)

	require.NoError(t, sqlDB.Close())

	// Down drops the table. 000043 is no longer the migration tip — later
	// migrations sit on top — so roll those back first, then 000043's own down
	// migration.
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
	require.NoError(t, MigrateDown(dbPath)) // rolls back 000090_share_grants
	require.NoError(t, MigrateDown(dbPath)) // rolls back 000089_ntfy_access_token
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
	require.NoError(t, MigrateDown(dbPath)) // rolls back 000074_field_definition_group
	require.NoError(t, MigrateDown(dbPath)) // rolls back 000073_address_coordinates_backfill
	require.NoError(t, MigrateDown(dbPath)) // rolls back 000072_geopulse_configs
	require.NoError(t, MigrateDown(dbPath)) // rolls back 000071_address_ids
	require.NoError(t, MigrateDown(dbPath)) // rolls back 000070_webauthn_credentials
	require.NoError(t, MigrateDown(dbPath)) // rolls back 000069_feeds
	require.NoError(t, MigrateDown(dbPath)) // rolls back 000068_import_runs_mycorrhizal_format
	require.NoError(t, MigrateDown(dbPath)) // rolls back 000067_note_reminder_uuid
	require.NoError(t, MigrateDown(dbPath)) // rolls back 000066_field_definition_position
	require.NoError(t, MigrateDown(dbPath)) // rolls back 000065_data_decay_policies
	require.NoError(t, MigrateDown(dbPath)) // rolls back 000064_occasion_events
	require.NoError(t, MigrateDown(dbPath)) // rolls back 000063_preference_level
	require.NoError(t, MigrateDown(dbPath)) // rolls back 000062_reminders_occasion_obligation_id
	require.NoError(t, MigrateDown(dbPath)) // rolls back 000061_occasion_obligations
	require.NoError(t, MigrateDown(dbPath)) // rolls back 000060_life_event_suggestion_resolutions
	require.NoError(t, MigrateDown(dbPath)) // rolls back 000059_fts_insert_soft_delete_guard
	require.NoError(t, MigrateDown(dbPath)) // rolls back 000058_life_event_end_date
	require.NoError(t, MigrateDown(dbPath)) // rolls back 000057_data_encryption_keys_rotated_at
	require.NoError(t, MigrateDown(dbPath)) // rolls back 000056_alert_states_pending_notify
	require.NoError(t, MigrateDown(dbPath)) // rolls back 000055_relationship_edges_natural_key
	require.NoError(t, MigrateDown(dbPath)) // rolls back 000054_users_totp_last_used_step
	require.NoError(t, MigrateDown(dbPath)) // rolls back 000053_sessions
	require.NoError(t, MigrateDown(dbPath)) // rolls back 000052_data_backfills
	require.NoError(t, MigrateDown(dbPath)) // rolls back 000051_device_grants
	require.NoError(t, MigrateDown(dbPath)) // rolls back 000050_contacts_user_vcard_uid_index
	require.NoError(t, MigrateDown(dbPath)) // rolls back 000049_integration_terminal_failures
	require.NoError(t, MigrateDown(dbPath)) // rolls back 000048_job_execution_outcome
	require.NoError(t, MigrateDown(dbPath)) // rolls back 000047_idempotency_keys
	require.NoError(t, MigrateDown(dbPath)) // rolls back 000046_import_runs_add_source_formats
	require.NoError(t, MigrateDown(dbPath)) // rolls back 000045_import_source_links
	require.NoError(t, MigrateDown(dbPath)) // rolls back 000044_revision_tokens
	require.NoError(t, MigrateDown(dbPath)) // rolls back 000043_storage_samples

	sqlDB2, err := sql.Open("sqlite", openDSN(dbPath))
	require.NoError(t, err)
	defer sqlDB2.Close()
	require.NoError(t, sqlDB2.QueryRow(
		"SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name='storage_samples'",
	).Scan(&tableCount))
	assert.Equal(t, int64(0), tableCount, "the down migration must drop storage_samples")
}
