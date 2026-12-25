package database

import (
	"database/sql"
	"path/filepath"
	"testing"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// TestMigrationsAddSystemEvents covers 000038: the system_events table is
// created with its CHECK vocabularies and indexes, accepts a valid row,
// rejects an out-of-vocabulary event_type, and the down migration drops it
// cleanly. system_events holds only system-generated diagnostic data, so
// there is no existing-data-preservation concern — the table is new.
func TestMigrationsAddSystemEvents(t *testing.T) {
	t.Parallel()
	dbPath := filepath.Join(t.TempDir(), "sys-events.db")

	db, err := InitDB(dbPath)
	require.NoError(t, err, "full migration chain incl. 000038 must apply to an empty database")
	sqlDB, err := db.DB()
	require.NoError(t, err)

	var tableCount int64
	require.NoError(t, sqlDB.QueryRow(
		"SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name='system_events'",
	).Scan(&tableCount))
	assert.Equal(t, int64(1), tableCount)

	var idxCount int64
	require.NoError(t, sqlDB.QueryRow(
		"SELECT COUNT(*) FROM sqlite_master WHERE type='index' AND name='idx_system_events_correlation_id'",
	).Scan(&idxCount))
	assert.Equal(t, int64(1), idxCount, "correlation_id index must exist for the timeline drill-down")

	// A valid row inserts.
	_, err = sqlDB.Exec(`
		INSERT INTO system_events (created_at, occurred_at, event_type, severity, component, correlation_id)
		VALUES (datetime('now'), datetime('now'), 'sync_completed', 'info', 'contact_sync', 'chain-1')`)
	require.NoError(t, err)

	// RunMigrations records its own migration_completed operational event
	// (issue #424) once 000038 has created the table — so a fresh InitDB that
	// applied the whole chain must have left one behind.
	var migRows int64
	require.NoError(t, sqlDB.QueryRow(
		"SELECT COUNT(*) FROM system_events WHERE event_type = 'migration_completed' AND component = 'migration'",
	).Scan(&migRows))
	assert.Equal(t, int64(1), migRows, "InitDB's migration run must record a migration_completed event")

	// An out-of-vocabulary event_type is rejected by the CHECK constraint.
	_, err = sqlDB.Exec(`
		INSERT INTO system_events (created_at, occurred_at, event_type, severity)
		VALUES (datetime('now'), datetime('now'), 'totally_made_up', 'info')`)
	require.Error(t, err, "CHECK constraint must reject an unknown event_type token")
	assert.ErrorContains(t, err, "CHECK constraint failed")

	// An out-of-vocabulary result is rejected too.
	_, err = sqlDB.Exec(`
		INSERT INTO system_events (created_at, occurred_at, event_type, severity, result)
		VALUES (datetime('now'), datetime('now'), 'job_completed', 'info', 'maybe')`)
	require.Error(t, err, "CHECK constraint must reject an unknown result token")
	assert.ErrorContains(t, err, "CHECK constraint failed")

	require.NoError(t, sqlDB.Close())

	// Down drops the table. 000038 is no longer the migration tip — later
	// migrations sit on top — so roll each of them back first, then 000038's
	// own down migration.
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
	require.NoError(t, MigrateDown(dbPath)) // rolls back 000042_import_runs
	require.NoError(t, MigrateDown(dbPath)) // rolls back 000041_job_runs
	require.NoError(t, MigrateDown(dbPath)) // rolls back 000040_alert_states
	require.NoError(t, MigrateDown(dbPath)) // rolls back 000039_sync_health_fields
	require.NoError(t, MigrateDown(dbPath)) // rolls back 000038_system_events

	sqlDB2, err := sql.Open("sqlite", openDSN(dbPath))
	require.NoError(t, err)
	defer sqlDB2.Close()
	require.NoError(t, sqlDB2.QueryRow(
		"SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name='system_events'",
	).Scan(&tableCount))
	assert.Equal(t, int64(0), tableCount, "the down migration must drop system_events")
}
