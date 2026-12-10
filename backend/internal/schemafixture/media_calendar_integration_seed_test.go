package schemafixture

import (
	"strings"
	"testing"
	"time"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// Issue #3487 (part of #3461): the media, calendar and integration tables the
// canonical contact manifest does not populate. Without rows here the MIG-03
// content comparison is a vacuous 0-row-before/0-row-after check, so a lossy
// rebuild on any of them goes undetected.

// mediaCalendarIntegrationTables is the exact table set this seeding group
// owns, paired with the migration that created it. It drives both the seed's
// version gates and the focused population guard below, so the two cannot
// drift.
var mediaCalendarIntegrationTables = []struct {
	table   string
	created uint
}{
	{"contact_images", 88},
	{"note_images", 87},
	{"activity_images", 86},
	{"conversation_agenda", 3},
	{"data_decay_policies", 65},
	{"external_activities", 5},
	{"import_source_links", 45},
	{"import_runs", 42},
	{"feeds", 69},
	{"calendar_event_links", 1},
	{"calendar_subscriptions", 1},
	{"carddav_sync_scopes", 85},
	{"carddav_sync_scope_circles", 85},
	{"dismissed_household_suggestions", 14},
	{"dismissed_duplicate_pairs", 23},
	{"dismissed_entity_pairs", 91},
	{"life_event_suggestion_resolutions", 60},
	{"link_field_types", 9},
	{"immich_configs", 6},
	{"paperless_configs", 25},
	{"seafile_configs", 26},
	{"webdav_configs", 27},
	{"geopulse_configs", 72},
}

// seedMediaCalendarIntegrationData writes rows into every media, calendar and
// integration table that exists at the fixture's release version. Each insert
// is gated on `f.Release.Version` against the migration that created the table
// (mediaCalendarIntegrationTables) and, for columns added later, against the
// migration that added the column. Raw SQL is deliberate: the current GORM
// models (and their hooks) assume columns a historical schema may not have.
func seedMediaCalendarIntegrationData(t *testing.T, f *Fixture, now time.Time) {
	t.Helper()
	version := f.Release.Version
	userID := f.Dataset.User.ID
	ada := f.Dataset.Contacts["ada"]

	require.NotEmpty(t, f.Dataset.Activities, "the manifest must carry an activity for the media/calendar rows")
	activityID := f.Dataset.Activities[0].ID
	require.NotEmpty(t, f.Dataset.Notes, "the manifest must carry a note for the note image row")
	noteID := f.Dataset.Notes[0].ID
	require.NotEmpty(t, f.Dataset.Circles, "the manifest must carry a circle for the CardDAV scope row")
	circleID := f.Dataset.Circles[0].ID

	// Images attached to an activity (000086), a note (000087) and a contact
	// (000088). The image bytes live on disk; these are the metadata and
	// ownership rows the migration must carry.
	if version >= 86 {
		insertMediaCalendarIntegrationRow(t, f, "activity_images", []string{
			"created_at", "updated_at", "user_id", "uuid", "activity_id",
			"stored_name", "thumb_name", "mime_type", "thumb_mime_type",
			"width", "height", "size_bytes", "thumb_size_bytes", "sensitivity",
			"taken_at", "taken_date",
		}, []any{
			now, now, userID, "fixture-activity-image", activityID,
			"fixture-activity.avif", "fixture-activity-thumb.avif",
			"image/avif", "image/avif", 1600, 900, 123456, 6789, "normal",
			now, "2026-08-24",
		})
	}
	if version >= 87 {
		insertMediaCalendarIntegrationRow(t, f, "note_images", []string{
			"created_at", "updated_at", "user_id", "uuid", "note_id",
			"stored_name", "thumb_name", "mime_type", "thumb_mime_type",
			"width", "height", "size_bytes", "thumb_size_bytes", "sensitivity",
			"taken_at", "taken_date",
		}, []any{
			now, now, userID, "fixture-note-image", noteID,
			"fixture-note.avif", "fixture-note-thumb.avif",
			"image/avif", "image/avif", 1200, 800, 98765, 5432, "normal",
			now, "2026-08-24",
		})
	}
	if version >= 88 {
		insertMediaCalendarIntegrationRow(t, f, "contact_images", []string{
			"created_at", "updated_at", "user_id", "uuid", "contact_vcard_uid",
			"stored_name", "thumb_name", "mime_type", "thumb_mime_type",
			"width", "height", "size_bytes", "thumb_size_bytes", "sensitivity",
			"taken_at", "taken_date",
		}, []any{
			now, now, userID, "fixture-contact-image", ada.VCardUID,
			"fixture-contact.avif", "fixture-contact-thumb.avif",
			"image/avif", "image/avif", 1800, 1200, 234567, 7654, "normal",
			now, "2026-08-24",
		})
	}

	// Conversation agenda (000003): an unscheduled item to raise next time,
	// linked to the activity that covered it.
	if version >= 3 {
		insertMediaCalendarIntegrationRow(t, f, "conversation_agenda", []string{
			"id", "created_at", "updated_at", "user_id", "entity_id",
			"content", "reference_url", "discussed_at", "activity_id",
		}, []any{
			"fixture-conversation-agenda", now, now, userID, ada.VCardUID,
			"Ask about the Analytical Engine collaboration",
			"https://example.com/analytical-engine", now, activityID,
		})
	}

	// Data-decay policy (000065): the per-contact re-verification reminder.
	if version >= 65 {
		insertMediaCalendarIntegrationRow(t, f, "data_decay_policies", []string{
			"id", "created_at", "updated_at", "user_id", "entity_id",
			"interval_days", "last_verified_at", "active",
		}, []any{
			"fixture-data-decay-policy", now, now, userID, ada.VCardUID,
			180, now.Add(-30 * 24 * time.Hour), 1,
		})
	}

	// External activity (000005): an integration event linkable into the
	// contact timeline.
	if version >= 5 {
		insertMediaCalendarIntegrationRow(t, f, "external_activities", []string{
			"id", "created_at", "updated_at", "user_id", "entity_id",
			"source_system", "external_id", "type", "occurred_at", "payload",
			"provenance", "sync_state",
		}, []any{
			"fixture-external-activity", now, now, userID, ada.VCardUID,
			"immich", "fixture-external-activity", "photo-appearance",
			now.Add(-48 * time.Hour), `{"summary":"Ada at the museum"}`,
			"external", "synced",
		})
	}

	// Import ledger (000045) and run history (000042; rebuilt at 000046 and
	// 000068, with issue detail added at 000093).
	if version >= 45 {
		insertMediaCalendarIntegrationRow(t, f, "import_source_links", []string{
			"created_at", "updated_at", "user_id", "system", "external_id",
			"entity_kind", "entity_uid",
		}, []any{
			now, now, userID, "monica", "contact/7", "contact", ada.VCardUID,
		})
	}
	if version >= 42 {
		cols := []string{
			"user_id", "format", "total_processed", "created", "updated",
			"skipped", "error_count", "created_at",
		}
		vals := []any{userID, "csv", 10, 4, 3, 2, 1, now}
		if version >= 93 {
			cols = append(cols, "issues", "issue_count")
			vals = append(vals, `[{"row":2,"reason":"fixture"}]`, 1)
		}
		insertMediaCalendarIntegrationRow(t, f, "import_runs", cols, vals)
	}

	// Atom feed credential (000069): the token hash, not the token itself.
	if version >= 69 {
		insertMediaCalendarIntegrationRow(t, f, "feeds", []string{
			"id", "user_id", "name", "kind", "entity_id", "detail",
			"token_hash", "last_accessed_at", "revoked_at", "created_at",
			"updated_at",
		}, []any{
			"fixture-feed", userID, "Ada timeline", "contact", ada.VCardUID,
			"headlines", "fixture-feed-token-hash", now, nil, now, now,
		})
	}

	// Calendar subscription (000001; sync-health columns at 000039 and
	// terminal-failure columns at 000049) and its event link (000001;
	// remote etag/path at 000015).
	if version >= 1 {
		subCols := []string{
			"created_at", "updated_at", "user_id", "name", "url",
			"username", "password_encrypted", "sync_enabled", "past_days",
			"future_days", "last_synced_at", "last_sync_status",
			"last_sync_error",
		}
		subVals := []any{
			now, now, userID, "Fixture Calendar",
			"https://example.com/calendar.ics", "fixture-user",
			"fixture-encrypted-password", 1, 7, 14, now, "success", "",
		}
		if version >= 39 {
			subCols = append(subCols,
				"last_attempt_at", "last_success_at", "last_failure_at",
				"consecutive_failures", "incident_first_failure_at",
				"last_run_duration_ms", "last_run_stats")
			subVals = append(subVals,
				now, now, nil, 0, nil, 321, `{"created":2,"updated":1}`)
		}
		if version >= 49 {
			subCols = append(subCols, "terminal_failure_at", "terminal_reason")
			subVals = append(subVals, nil, "")
		}
		insertMediaCalendarIntegrationRow(t, f, "calendar_subscriptions", subCols, subVals)

		var subscriptionID uint
		require.NoError(t, f.DB.Raw(
			"SELECT id FROM calendar_subscriptions WHERE user_id = ? AND name = ?",
			userID, "Fixture Calendar").Scan(&subscriptionID).Error)
		require.NotZero(t, subscriptionID, "the calendar subscription must exist for its event link")

		linkCols := []string{
			"created_at", "updated_at", "subscription_id", "user_id", "uid",
			"activity_id", "content_hash",
		}
		linkVals := []any{
			now, now, subscriptionID, userID, "fixture-event.ics", activityID,
			"sha256:fixture-calendar-event",
		}
		if version >= 15 {
			linkCols = append(linkCols, "remote_etag", "remote_path")
			linkVals = append(linkVals, `W/"fixture-remote-etag"`, "/calendars/fixture/event.ics")
		}
		insertMediaCalendarIntegrationRow(t, f, "calendar_event_links", linkCols, linkVals)
	}

	// CardDAV sync scope (000085): the per-user mode plus the selected circle.
	if version >= 85 {
		insertMediaCalendarIntegrationRow(t, f, "carddav_sync_scopes", []string{
			"user_id", "mode", "default_circle_id", "created_at", "updated_at",
		}, []any{userID, "include", circleID, now, now})
		insertMediaCalendarIntegrationRow(t, f, "carddav_sync_scope_circles", []string{
			"user_id", "circle_id",
		}, []any{userID, circleID})
	}

	// Permanent dismissal memory: household suggestions (000014), duplicate
	// pairs (000023) and entity pairs (000091).
	if version >= 14 {
		insertMediaCalendarIntegrationRow(t, f, "dismissed_household_suggestions", []string{
			"created_at", "updated_at", "user_id", "address_hash", "member_hash",
		}, []any{now, now, userID, "fixture-address-hash", "fixture-member-hash"})
	}
	if version >= 23 {
		uidLow, uidHigh := ada.VCardUID, f.Dataset.Contacts["bob"].VCardUID
		if uidLow > uidHigh {
			uidLow, uidHigh = uidHigh, uidLow
		}
		insertMediaCalendarIntegrationRow(t, f, "dismissed_duplicate_pairs", []string{
			"created_at", "updated_at", "user_id", "uid_low", "uid_high",
		}, []any{now, now, userID, uidLow, uidHigh})
	}
	if version >= 91 {
		insertMediaCalendarIntegrationRow(t, f, "dismissed_entity_pairs", []string{
			"created_at", "updated_at", "user_id", "id_low", "id_high",
		}, []any{now, now, userID, "fixture-entity-a", "fixture-entity-b"})
	}

	// Life-event suggestion resolution (000060): the decision memory that
	// keeps a dismissed candidate from being offered again.
	if version >= 60 {
		insertMediaCalendarIntegrationRow(t, f, "life_event_suggestion_resolutions", []string{
			"created_at", "updated_at", "user_id", "entity_id", "source_kind",
			"source_entry_id", "event_type", "resolution",
		}, []any{
			now, now, userID, ada.VCardUID, "address", "fixture-address-entry",
			"address_start", "dismissed",
		})
	}

	// User-configurable link field type (000009).
	if version >= 9 {
		insertMediaCalendarIntegrationRow(t, f, "link_field_types", []string{
			"id", "created_at", "updated_at", "user_id", "name", "protocol",
			"category", "icon", "is_default", "position",
		}, []any{
			"fixture-link-field-type", now, now, userID, "Fixture Messaging",
			"https://example.com/{value}", "messaging", "chat", 0, 1,
		})
	}

	// Per-user integration config rows: Immich (000006), Paperless-ngx
	// (000025), Seafile (000026), Nextcloud/WebDAV (000027) and GeoPulse
	// (000072). Credentials are stored encrypted; the fixture only needs a
	// non-empty ciphertext placeholder.
	if version >= 6 {
		insertMediaCalendarIntegrationRow(t, f, "immich_configs", []string{
			"created_at", "updated_at", "user_id", "base_url",
			"api_key_encrypted", "sync_enabled", "last_synced_at",
			"last_sync_status", "last_sync_error",
		}, []any{
			now, now, userID, "https://immich.example.com",
			"fixture-immich-ciphertext", 1, now, "success", "",
		})
	}
	if version >= 25 {
		insertMediaCalendarIntegrationRow(t, f, "paperless_configs", []string{
			"created_at", "updated_at", "user_id", "base_url",
			"api_token_encrypted",
		}, []any{
			now, now, userID, "https://paperless.example.com",
			"fixture-paperless-ciphertext",
		})
	}
	if version >= 26 {
		insertMediaCalendarIntegrationRow(t, f, "seafile_configs", []string{
			"created_at", "updated_at", "user_id", "base_url",
			"api_token_encrypted",
		}, []any{
			now, now, userID, "https://seafile.example.com",
			"fixture-seafile-ciphertext",
		})
	}
	if version >= 27 {
		insertMediaCalendarIntegrationRow(t, f, "webdav_configs", []string{
			"created_at", "updated_at", "user_id", "base_url", "username",
			"app_password_encrypted",
		}, []any{
			now, now, userID, "https://cloud.example.com", "fixture-user",
			"fixture-webdav-ciphertext",
		})
	}
	if version >= 72 {
		insertMediaCalendarIntegrationRow(t, f, "geopulse_configs", []string{
			"created_at", "updated_at", "user_id", "base_url",
			"api_key_encrypted",
		}, []any{
			now, now, userID, "https://geopulse.example.com",
			"fixture-geopulse-ciphertext",
		})
	}
}

// insertMediaCalendarIntegrationRow inserts one row with raw SQL. Values are
// bound parameters; the column and table names are internal constants, never
// request input. (Named distinctly from the sibling seeding helpers so the
// branches merge without a duplicate declaration.)
func insertMediaCalendarIntegrationRow(t *testing.T, f *Fixture, table string, columns []string, values []any) {
	t.Helper()
	require.Equalf(t, len(columns), len(values),
		"seeding %s: %d columns but %d values", table, len(columns), len(values))
	placeholders := strings.TrimSuffix(strings.Repeat("?, ", len(columns)), ", ")
	query := "INSERT INTO " + quoteIdent(table) + " (" + strings.Join(columns, ", ") + ") VALUES (" + placeholders + ")"
	require.NoErrorf(t, f.DB.Exec(query, values...).Error, "seeding a %s row", table)
}

// TestSeedMigrationScopeDataPopulatesMediaCalendarIntegrationTables is the
// focused guard for issue #3487 until the parent's every-table guard (#3488)
// lands. Loading the newest supported release plus the seed must leave every
// table this group owns non-empty, so removing one gated insert fails by name
// instead of silently restoring a vacuous 0-row content comparison.
func TestSeedMigrationScopeDataPopulatesMediaCalendarIntegrationTables(t *testing.T) {
	newest := SupportedReleases[len(SupportedReleases)-1]
	f := Load(t, newest)
	seedMigrationScopeData(t, f)

	for _, entry := range mediaCalendarIntegrationTables {
		require.GreaterOrEqualf(t, newest.Version, entry.created,
			"%s: table %s was created after this release; the seed gate list is stale", newest.Tag, entry.table)
		var n int64
		require.NoErrorf(t, f.DB.Raw("SELECT count(*) FROM "+quoteIdent(entry.table)).Scan(&n).Error,
			"%s: reading %s", newest.Tag, entry.table)
		assert.Positivef(t, n,
			"%s: table %s must be populated by seedMigrationScopeData so the migration suite exercises it (issue #3487)",
			newest.Tag, entry.table)
	}
}
