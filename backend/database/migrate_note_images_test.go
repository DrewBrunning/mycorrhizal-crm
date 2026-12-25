package database

import (
	"database/sql"
	"path/filepath"
	"testing"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// TestMigrationsAddNoteImages covers 000087 (ADR 0040 slice b, issue
// #2004): the note_images table is created with its ownership indexes, a
// valid row inserts, and the down migration drops it without touching the
// pre-existing contact, note or attachment rows.
func TestMigrationsAddNoteImages(t *testing.T) {
	t.Parallel()
	dbPath := filepath.Join(t.TempDir(), "note-images.db")

	db, err := InitDB(dbPath)
	require.NoError(t, err, "full migration chain incl. 000087 must apply to an empty database")
	sqlDB, err := db.DB()
	require.NoError(t, err)

	var tableCount int64
	require.NoError(t, sqlDB.QueryRow(
		"SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name='note_images'",
	).Scan(&tableCount))
	assert.Equal(t, int64(1), tableCount)

	var idxCount int64
	require.NoError(t, sqlDB.QueryRow(
		"SELECT COUNT(*) FROM sqlite_master WHERE type='index' AND name IN ('idx_note_images_uuid','idx_note_images_user_id','idx_note_images_note_id')",
	).Scan(&idxCount))
	assert.Equal(t, int64(3), idxCount)

	_, err = sqlDB.Exec(`INSERT INTO users (created_at, updated_at, username, password, email, is_admin) VALUES (datetime('now'), datetime('now'), 'migrate-images', 'x', 'migrate-images@example.com', 0)`)
	require.NoError(t, err)
	var userID int64
	require.NoError(t, sqlDB.QueryRow("SELECT id FROM users WHERE username = 'migrate-images'").Scan(&userID))
	_, err = sqlDB.Exec(`INSERT INTO notes (created_at, updated_at, user_id, content, date, uuid, etag, revision) VALUES (datetime('now'), datetime('now'), ?, 'hello', datetime('now'), 'a-1', 'e-1-1', 1)`, userID)
	require.NoError(t, err)
	var noteID int64
	require.NoError(t, sqlDB.QueryRow("SELECT id FROM notes WHERE uuid = 'a-1'").Scan(&noteID))
	_, err = sqlDB.Exec(`INSERT INTO note_images (created_at, updated_at, user_id, uuid, note_id, stored_name, thumb_name, mime_type, thumb_mime_type, width, height, size_bytes, thumb_size_bytes, sensitivity) VALUES (datetime('now'), datetime('now'), ?, 'i-1', ?, 's.jpg', 's_t.jpg', 'image/jpeg', 'image/jpeg', 10, 10, 100, 10, 'normal')`, userID, noteID)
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
	require.NoError(t, MigrateDown(dbPath)) // 000090_share_grants
	require.NoError(t, MigrateDown(dbPath)) // 000089_ntfy_access_token
	require.NoError(t, MigrateDown(dbPath)) // 000088_contact_images
	require.NoError(t, MigrateDown(dbPath))

	sqlDB2, err := sql.Open("sqlite", openDSN(dbPath))
	require.NoError(t, err)
	defer sqlDB2.Close()
	require.NoError(t, sqlDB2.QueryRow(
		"SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name='note_images'",
	).Scan(&tableCount))
	assert.Zero(t, tableCount, "the down migration must drop note_images")

	// Existing production data is untouched by the down migration.
	var notes, users int64
	require.NoError(t, sqlDB2.QueryRow("SELECT COUNT(*) FROM notes").Scan(&notes))
	require.NoError(t, sqlDB2.QueryRow("SELECT COUNT(*) FROM users").Scan(&users))
	assert.Equal(t, int64(1), notes)
	assert.Equal(t, int64(1), users)
}
