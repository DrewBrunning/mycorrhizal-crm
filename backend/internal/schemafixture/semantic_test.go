package schemafixture

import (
	"encoding/json"
	"sort"
	"strings"
	"testing"
	"time"

	"mycorrhizal/contactmodel"
	"mycorrhizal/database"
	"mycorrhizal/internal/canonicalfixture"
	"mycorrhizal/internal/semanticequal"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// MIG-03 (issue #438) — semantic migration validation.
//
// MIG-02 (#437, upgrade_test.go in this package) proves a migration RAN: the
// matrix of release fixtures migrates and every table keeps its row counts. A
// migration that renames a column and forgets the backfill passes every one of
// those checks while silently emptying a field — the `etag`/`e_tag` class of
// CLAUDE.md backend trap #1, and the `RecordFromContact` class of trap #3.
//
// This suite proves the migration PRESERVED MEANING:
//
//   - the default is "nothing changes": every cell of every fixture table is
//     compared before and after the migration at the column granularity, and
//     per-contact canonical Records are compared under TEST-03's semantic-
//     equivalence oracle (internal/semanticequal), the sanctioned notion of
//     "the same contact";
//   - a migration that intentionally transforms data declares exactly that in
//     NNNNNN_name.expect.yaml next to its SQL (see migration_expectation_test.go),
//     and the suite asserts the declared changeset equals the actual one in
//     both directions so the file cannot rot;
//   - soft-deleted rows are read Unscoped, so a migration that hard-deletes
//     what should survive (or a count that cannot distinguish "gone" from
//     "marked") fails here;
//   - the TEST-07 migrate(migrate(db)) non-destructiveness property
//     (internal/propertytest) is wired in there, not duplicated here.
//
// Every milestone-named criterion is covered with real data (assertCriteriaPopulated),
// so the checks are never vacuous 0==0 comparisons.
func TestMigrationsPreserveSemanticContent(t *testing.T) {
	latest, err := database.LatestMigrationVersion()
	require.NoError(t, err)
	expectDir := committedMigrationsDir(t)

	for _, from := range SupportedReleases {
		t.Run(from.Tag, func(t *testing.T) {
			f := Load(t, from)
			seedMigrationScopeData(t, f)
			assertCriteriaPopulated(t, f)

			before := captureContentSnapshot(t, f.DB)
			beforeContacts := contactRecords(t, f.DB, f.Dataset)

			declared := loadExpectationFiles(t, expectDir, from.Version, latest)
			afterDB := migrateFixtureToWithExpectations(t, f, latest, declared)
			f.DB = afterDB

			after := captureContentSnapshot(t, f.DB)
			afterContacts := contactRecords(t, f.DB, f.Dataset)

			if len(declared) == 0 {
				// Default: nothing changed. The raw content comparison is
				// strict (catches renames, drops, reorders, hard deletes); the
				// semantic oracle is the issue's mandated comparison and names
				// the concept that was lost (trap #3's flat-column class).
				assertContentIdentical(t, from.Tag, before, after)
				assertContactsSemanticallyEqual(t, from.Tag, beforeContacts, afterContacts)
			} else {
				// A declared transform: the strict comparison runs against the
				// before state with every declared change applied, so both the
				// migration's behavior AND the file's honesty are asserted.
				assertContentMatchesExpectations(t, from.Tag, before, after, declared)
			}
		})
	}
}

// seedMigrationScopeData writes the milestone criteria the canonical manifest
// does not cover — audit history, CardDAV sync state (the `etag`/`e_tag`
// trap), and the auth, notification and device rows (issue #3485) — into the
// fixture so the migration chain actually carries them. The manifest is a
// contact dataset; these are the system-, sync- and auth-generated rows MIG-03
// exists to protect, and a fixture without them would make "audit history
// preserved", "etag preserved" and "credentials preserved" vacuous.
//
// Rows are inserted with exactly the columns the release schema has (raw SQL,
// no GORM — a historical schema may predate model fields), so migration
// 000034's audit_events rebuild and 000039's sync-health backfill run against
// real rows.
func seedMigrationScopeData(t *testing.T, f *Fixture) {
	t.Helper()
	userID := f.Dataset.User.ID
	ada := f.Dataset.Contacts["ada"]
	bob := f.Dataset.Contacts["bob"]
	now := time.Date(2026, 8, 24, 12, 0, 0, 0, time.UTC)

	// Entity, sharing and trash rows (issue #3486), grouped in their own
	// helper so the sibling seeding issues extend one clearly scoped call.
	seedEntitySharingTrashData(t, f, now)

	// Audit history. hash/prev_hash exist only from migration 000034
	// (v0.6.1+); a v0.6.0 fixture carries the pre-hash-chain shape, which is
	// exactly the state 000034 must carry through its table rebuild.
	auditCols := []string{"created_at", "updated_at", "entity_type", "entity_id", "operation", "user_id", "before_snapshot"}
	auditVals := func() []any { return []any{now, now} }
	if f.Release.Version >= 34 {
		auditCols = append(auditCols, "hash", "prev_hash")
	}
	auditQ := "INSERT INTO audit_events (" + strings.Join(auditCols, ", ") + ") VALUES (" + strings.TrimSuffix(strings.Repeat("?, ", len(auditCols)), ", ") + ")"

	create := append(auditVals(), "contact", ada.VCardUID, "create", userID, nil)
	if f.Release.Version >= 34 {
		create = append(create, "", "")
	}
	require.NoError(t, f.DB.Exec(auditQ, create...).Error, "seeding an audit create event")

	update := append(auditVals(), "contact", bob.VCardUID, "update", userID, `{"firstname":"Bob"}`)
	if f.Release.Version >= 34 {
		update = append(update, "", "")
	}
	require.NoError(t, f.DB.Exec(auditQ, update...).Error, "seeding an audit update event")

	// CardDAV sync state: one subscription and two sync links carrying
	// non-empty etags — the exact columns a rename without a backfill would
	// empty (CLAUDE.md backend trap #1's `etag`/`e_tag` shape).
	require.NoError(t, f.DB.Exec(`
		INSERT INTO contact_subscriptions (created_at, updated_at, user_id, name, url, username, sync_enabled, sync_token)
		VALUES (?, ?, ?, 'CardDAV Fixture', 'https://example.com/carddav', 'fixture-user', 1, '')`,
		now, now, userID).Error, "seeding a contact subscription")

	var subscriptionID uint
	require.NoError(t, f.DB.Raw("SELECT id FROM contact_subscriptions WHERE user_id = ?", userID).Scan(&subscriptionID).Error)

	links := []struct {
		href        string
		contactID   uint
		etag        string
		contentHash string
	}{
		{"/dav/ada.vcf", ada.ID, `W/"fixture-etag-1"`, "sha256:ada"},
		{"/dav/bob.vcf", bob.ID, `W/"fixture-etag-2"`, "sha256:bob"},
	}
	for _, l := range links {
		require.NoError(t, f.DB.Exec(`
			INSERT INTO contact_sync_links (created_at, updated_at, subscription_id, user_id, href, contact_id, etag, content_hash)
			VALUES (?, ?, ?, ?, ?, ?, ?, ?)`,
			now, now, subscriptionID, userID, l.href, l.contactID, l.etag, l.contentHash).Error, "seeding a contact sync link")
	}

	// Auth, notification and device rows (issue #3485). Kept in its own
	// helper so the sibling seeding issues extend one clearly grouped call
	// rather than restructuring the audit/sync block above.
	seedAuthNotificationDeviceData(t, f, now)

	// Media, calendar and integration rows (issue #3487), grouped in their own
	// helper so the sibling seeding issues extend one clearly scoped call.
	seedMediaCalendarIntegrationData(t, f, now)

	// The remaining user-data tables no group above owns (issue #3488): CardDAV
	// server sync state, sync conflicts, idempotency keys, reach-out cursors and
	// webhook delivery history.
	seedRemainingUserData(t, f, now)

	// Saved contact-list views (migration 000109, v1.10.0).
	if f.Release.Version >= 109 {
		require.NoError(t, f.DB.Exec(`
			INSERT INTO saved_contact_views (id, created_at, updated_at, user_id, name, search, favorites, sort, sort_order)
			VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)`,
			"fixture-saved-view", now, now, userID, "Favourites by name", "ada", true, "name", "asc").Error, "seeding a saved contact view")
	}
}

// authNotificationDeviceTables is the exact table set this seeding group owns,
// paired with the migration that created it. It drives both the seed's version
// gates and the focused population guard below, so the two cannot drift.
var authNotificationDeviceTables = []struct {
	table   string
	created uint
}{
	{"reminders", 1},
	{"reminder_completions", 1},
	{"notification_deliveries", 13},
	{"notification_configs", 13},
	{"api_tokens", 1},
	{"sessions", 53},
	{"recovery_codes", 24},
	{"webauthn_credentials", 70},
	{"webhooks", 1},
	{"device_grants", 51},
	{"device_registrations", 19},
	{"push_subscriptions", 13},
}

// seedAuthNotificationDeviceData writes one or more raw rows into every auth,
// notification and device table that exists at the fixture's release version.
// Each insert is gated on `f.Release.Version` against the migration that
// created the table (authNotificationDeviceTables) and, for columns added
// later, against the migration that added the column. Raw SQL is deliberate:
// the current GORM models (and their hooks) assume columns a historical schema
// may not have.
func seedAuthNotificationDeviceData(t *testing.T, f *Fixture, now time.Time) {
	t.Helper()
	userID := f.Dataset.User.ID
	ada := f.Dataset.Contacts["ada"]
	version := f.Release.Version

	// Reminders (000001). revision/etag arrived in 000044,
	// occasion_obligation_id in 000062 and uuid in 000067.
	reminderMessage := "Fixture reminder for Ada"
	if version >= 1 {
		cols := []string{
			"created_at", "updated_at", "message", "by_mail", "remind_at",
			"recurrence", "reoccur_from_completion", "contact_id", "completed",
			"user_id", "email_sent",
		}
		vals := []any{
			now, now, reminderMessage, 1, now.Add(24 * time.Hour),
			"none", 1, ada.ID, false, userID, false,
		}
		if version >= 44 {
			cols = append(cols, "revision", "etag")
			vals = append(vals, 1, "fixture-reminder-etag")
		}
		if version >= 62 {
			cols = append(cols, "occasion_obligation_id")
			vals = append(vals, nil)
		}
		if version >= 67 {
			cols = append(cols, "uuid")
			vals = append(vals, "fixture-reminder-uuid")
		}
		insertSeedRow(t, f, "reminders", cols, vals)
	}

	// A completed occurrence of that reminder (000001; uuid from 000067).
	if version >= 1 {
		var reminderID uint
		require.NoError(t, f.DB.Raw(
			"SELECT id FROM reminders WHERE message = ? AND user_id = ?",
			reminderMessage, userID).Scan(&reminderID).Error)
		require.NotZero(t, reminderID, "the seeded reminder must be readable")

		cols := []string{
			"created_at", "updated_at", "user_id", "reminder_id",
			"contact_id", "message", "completed_at",
		}
		vals := []any{now, now, userID, reminderID, ada.ID, reminderMessage, now}
		if version >= 67 {
			cols = append(cols, "uuid")
			vals = append(vals, "fixture-reminder-completion-uuid")
		}
		insertSeedRow(t, f, "reminder_completions", cols, vals)
	}

	// API tokens (000001; scopes from 000078). The secret is only ever stored
	// as a hash in production, so the fixture stores a hash-shaped value.
	if version >= 1 {
		cols := []string{
			"created_at", "updated_at", "user_id", "name", "token_hash",
			"last_used_at", "scope",
		}
		vals := []any{
			now, now, userID, "Fixture API token",
			"sha256:fixture-api-token-hash", now, "full",
		}
		if version >= 78 {
			cols = append(cols, "scopes")
			vals = append(vals, `["carddav","caldav","api:read","api:write","mcp"]`)
		}
		insertSeedRow(t, f, "api_tokens", cols, vals)
	}

	// Webhooks (000001; include_sensitive from 000096).
	if version >= 1 {
		cols := []string{
			"created_at", "updated_at", "user_id", "name", "url", "events",
			"secret", "is_active",
		}
		vals := []any{
			now, now, userID, "Fixture webhook",
			"https://example.com/mycorrhizal-webhook", `["contact.created"]`,
			"fixture-webhook-secret", 1,
		}
		if version >= 96 {
			cols = append(cols, "include_sensitive")
			vals = append(vals, 1)
		}
		insertSeedRow(t, f, "webhooks", cols, vals)
	}

	// Notification channels (000013): one config, one browser push
	// subscription, and one delivered reminder (000013's notifications).
	if version >= 13 {
		cols := []string{
			"created_at", "updated_at", "user_id", "ntfy_url", "ntfy_topic",
			"gotify_url", "gotify_token_encrypted",
		}
		vals := []any{
			now, now, userID, "https://ntfy.example.com", "mycorrhizal-fixture",
			"https://gotify.example.com", "fixture-encrypted-gotify-token",
		}
		if version >= 89 {
			cols = append(cols, "ntfy_token_encrypted")
			vals = append(vals, "fixture-encrypted-ntfy-token")
		}
		insertSeedRow(t, f, "notification_configs", cols, vals)

		insertSeedRow(t, f, "push_subscriptions", []string{
			"created_at", "updated_at", "user_id", "endpoint", "p256dh", "auth", "device_label",
		}, []any{
			now, now, userID, "https://push.example.com/fixture",
			"fixture-p256dh-key", "fixture-auth-secret", "Fixture browser",
		})

		var reminderID uint
		require.NoError(t, f.DB.Raw(
			"SELECT id FROM reminders WHERE message = ? AND user_id = ?",
			reminderMessage, userID).Scan(&reminderID).Error)
		require.NotZero(t, reminderID, "notification deliveries need the seeded reminder")
		insertSeedRow(t, f, "notification_deliveries", []string{
			"created_at", "updated_at", "reminder_id", "channel", "sent_at", "status", "error",
		}, []any{now, now, reminderID, "email", now, "sent", nil})
	}

	// Device registrations (000019).
	if version >= 19 {
		insertSeedRow(t, f, "device_registrations", []string{
			"created_at", "updated_at", "user_id", "token", "client", "device_label",
		}, []any{
			now, now, userID, "fixture-fcm-device-token", "fcm", "Fixture phone",
		})
	}

	// Recovery codes (000024): two unused single-use fallbacks.
	if version >= 24 {
		for i, hash := range []string{
			"sha256:fixture-recovery-code-1",
			"sha256:fixture-recovery-code-2",
		} {
			insertSeedRow(t, f, "recovery_codes", []string{
				"created_at", "updated_at", "user_id", "code_hash",
			}, []any{now.Add(time.Duration(i) * time.Second), now, userID, hash})
		}
	}

	// Device grants (000051): a long-lived biometric-unlock grant.
	if version >= 51 {
		insertSeedRow(t, f, "device_grants", []string{
			"created_at", "updated_at", "user_id", "token_hash", "label",
			"last_used_at", "revoked_at",
		}, []any{
			now, now, userID, "sha256:fixture-device-grant-hash",
			"Fixture phone", now, nil,
		})
	}

	// Server-side sessions (000053): one live, one revoked, so the
	// active-session and revocation reads have both shapes.
	if version >= 53 {
		for i, revokedAt := range []any{nil, now} {
			id := "fixture-session-live"
			if i == 1 {
				id = "fixture-session-revoked"
			}
			insertSeedRow(t, f, "sessions", []string{
				"id", "user_id", "created_at", "last_seen_at", "expires_at",
				"revoked_at", "user_agent", "ip",
			}, []any{
				id, userID, now, now, now.Add(96 * time.Hour), revokedAt,
				"fixture-user-agent", "192.0.2.10",
			})
		}
	}

	// WebAuthn credentials (000070). A credential counts as a live second
	// factor for its user (services.SecondFactorMethods), so it belongs to a
	// dedicated account: attaching it to the manifest user would make the
	// DEPLOY-02 upgrade suite's password-only login demand a passkey.
	if version >= 70 {
		var passkeyUserID uint
		require.NoError(t, f.DB.Raw(
			"SELECT id FROM users WHERE username = ?", "fixture-passkey-user").Scan(&passkeyUserID).Error)
		if passkeyUserID == 0 {
			insertSeedRow(t, f, "users", []string{
				"created_at", "updated_at", "username", "password", "email",
			}, []any{
				now, now, "fixture-passkey-user", "fixture-password-1!",
				"fixture-passkey-user@example.com",
			})
			require.NoError(t, f.DB.Raw(
				"SELECT id FROM users WHERE username = ?", "fixture-passkey-user").Scan(&passkeyUserID).Error)
		}
		require.NotZero(t, passkeyUserID, "the passkey account must exist")
		insertSeedRow(t, f, "webauthn_credentials", []string{
			"id", "user_id", "credential_id", "public_key", "attestation_type",
			"aaguid", "sign_count", "transports", "backup_eligible",
			"backup_state", "name", "created_at", "last_used_at",
		}, []any{
			"fixture-passkey-credential", passkeyUserID,
			[]byte("fixture-webauthn-credential-id"),
			[]byte("fixture-webauthn-public-key"),
			"none", []byte{0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00},
			1, "internal", 0, 0, "Fixture passkey", now, now,
		})
	}

	// v1.9.0 tables (000101 notification health, 000102 MCP call history,
	// 000103 device authorization). They are gated here rather than listed in
	// authNotificationDeviceTables, because that list's focused guard requires
	// every entry to exist in the newest *registered* release, and release.yml
	// registers v1.9.0 only at cut time. TestSemanticFixturePopulatesEveryUserDataTable
	// is the guard that proves these rows exist once v1.9.0 is registered.
	var apiTokenID uint
	if version >= 102 {
		require.NoError(t, f.DB.Raw(
			"SELECT id FROM api_tokens WHERE user_id = ? ORDER BY id LIMIT 1", userID).Scan(&apiTokenID).Error)
		require.NotZero(t, apiTokenID, "the fixture API token must exist before MCP call history is seeded")
	}
	if version >= 101 {
		insertSeedRow(t, f, "notification_channel_health", []string{
			"created_at", "updated_at", "user_id", "channel", "device_kind",
			"device_id", "consecutive_failures", "last_success_at",
			"last_failure_at", "last_failure_reason", "last_failure_status",
		}, []any{
			now, now, userID, "ntfy", "", 0, 2, now, now, "auth_rejected", 401,
		})
	}
	if version >= 102 {
		insertSeedRow(t, f, "mcp_tool_calls", []string{
			"user_id", "api_token_id", "credential_kind", "tool", "operation",
			"result", "reason_code", "duration_ms", "request_id", "params",
			"response", "params_truncated", "response_truncated", "created_at",
		}, []any{
			userID, apiTokenID, "api_token", "update_contact", "update",
			"succeeded", "", 12, "fixture-mcp-request-1",
			`{"contact_id":"` + ada.VCardUID + `","fields":["notes"]}`,
			`{"id":"` + ada.VCardUID + `"}`, 0, 0, now,
		})
	}
	if version >= 103 {
		insertSeedRow(t, f, "device_authorizations", []string{
			"created_at", "updated_at", "device_code_hash", "user_code_hash",
			"client_id", "client_name", "scopes", "status", "user_id",
			"expires_at", "interval_seconds", "decided_at",
		}, []any{
			now, now, "sha256:fixture-device-code-hash", "sha256:fixture-user-code-hash",
			"fixture-native-client", "Fixture phone", `["api:read"]`, "approved", userID,
			now.Add(10 * time.Minute), 5, now,
		})
	}
}

// insertSeedRow inserts one row with raw SQL. Values are bound parameters; the
// column and table names are internal constants, never request input.
func insertSeedRow(t *testing.T, f *Fixture, table string, columns []string, values []any) {
	t.Helper()
	require.Equalf(t, len(columns), len(values),
		"seeding %s: %d columns but %d values", table, len(columns), len(values))
	placeholders := strings.TrimSuffix(strings.Repeat("?, ", len(columns)), ", ")
	query := "INSERT INTO " + quoteIdent(table) + " (" + strings.Join(columns, ", ") + ") VALUES (" + placeholders + ")"
	require.NoErrorf(t, f.DB.Exec(query, values...).Error, "seeding a %s row", table)
}

// TestSeedMigrationScopeDataPopulatesAuthNotificationDeviceTables is the
// focused guard for issue #3485, kept alongside the every-table guard (#3488).
// Loading the newest supported release plus the seed must leave every
// table this group owns non-empty, so removing one gated insert (or a version
// gate going stale) fails by name instead of silently restoring a vacuous
// 0-row-before/0-row-after content comparison.
func TestSeedMigrationScopeDataPopulatesAuthNotificationDeviceTables(t *testing.T) {
	newest := SupportedReleases[len(SupportedReleases)-1]
	f := Load(t, newest)
	seedMigrationScopeData(t, f)

	for _, entry := range authNotificationDeviceTables {
		require.GreaterOrEqualf(t, newest.Version, entry.created,
			"%s: table %s was created after this release; the seed gate list is stale", newest.Tag, entry.table)
		var n int64
		require.NoErrorf(t, f.DB.Raw("SELECT count(*) FROM "+quoteIdent(entry.table)).Scan(&n).Error,
			"%s: reading %s", newest.Tag, entry.table)
		assert.Positivef(t, n,
			"%s: table %s must be populated by seedMigrationScopeData so the migration suite exercises it (issue #3485)",
			newest.Tag, entry.table)
	}
}

// TestSeedMigrationScopeDataSkipsTablesMissingAtPreTableRelease proves the
// other half of the version gate: a release that predates a table must load
// and seed without referencing it. v0.6.0 (migration 31) is a committed frozen
// dump that predates sessions (000053), device_grants (000051) and WebAuthn
// credentials (000070), so it exercises both a missing table and missing
// later-added columns (reminders.revision/etag, api_tokens.scopes, ...).
func TestSeedMigrationScopeDataSkipsTablesMissingAtPreTableRelease(t *testing.T) {
	oldest := Release{Tag: "v0.6.0", Version: 31}
	f := Load(t, oldest)
	seedMigrationScopeData(t, f) // must not error: absent tables/columns are gated out

	for _, entry := range authNotificationDeviceTables {
		var present int64
		require.NoError(t, f.DB.Raw(
			"SELECT count(*) FROM sqlite_master WHERE type = 'table' AND name = ?",
			entry.table).Scan(&present).Error)
		if oldest.Version < entry.created {
			assert.Zerof(t, present,
				"%s: table %s did not exist at this release, so the seed must skip it", oldest.Tag, entry.table)
			continue
		}
		require.Equalf(t, int64(1), present,
			"%s: expected table %s to exist at this release", oldest.Tag, entry.table)
		var n int64
		require.NoErrorf(t, f.DB.Raw("SELECT count(*) FROM "+quoteIdent(entry.table)).Scan(&n).Error,
			"%s: reading %s", oldest.Tag, entry.table)
		assert.Positivef(t, n,
			"%s: table %s exists at this release and must be seeded", oldest.Tag, entry.table)
	}
}

// assertCriteriaPopulated proves the milestone's named criteria are covered
// with real rows, not vacuous 0==0 comparisons: contacts, relationships
// (direction lives in the source_id/target_id/type/directional columns the
// content snapshot compares), custom fields, notes, life events, gifts, files,
// circles, tags, external references, audit history, preferences,
// households/household members, activities/activity participants, circle
// membership, and tag assignments. A future fixture change that stops
// populating one of them fails here.
//
// The last seven were the F8 gap (issue #911): the canonical TEST-02 manifest
// (internal/canonicalfixture) has always populated preferences, households,
// household_members, activities, activity_contacts, circle_members, and
// contact_tags, but this guard never asserted it — so a loader regression
// that stopped writing any of them would compare 0 rows before to 0 rows
// after and report success, the exact vacuous comparison this function exists
// to prevent.
func assertCriteriaPopulated(t *testing.T, f *Fixture) {
	t.Helper()
	criteria := map[string]string{
		"contact counts":        "contacts",
		"relationships":         "relationship_edges",
		"custom fields":         "field_values",
		"notes":                 "notes",
		"life events":           "life_events",
		"gifts":                 "gifts",
		"files (attachments)":   "attachments",
		"circles":               "circles",
		"tags":                  "tags",
		"external references":   "external_identities",
		"audit history":         "audit_events",
		"preferences":           "preferences",
		"households":            "households",
		"household members":     "household_members",
		"activities":            "activities",
		"activity participants": "activity_contacts",
		"circle membership":     "circle_members",
		"tag assignments":       "contact_tags",
	}
	for name, table := range criteria {
		var n int64
		require.NoError(t, f.DB.Raw("SELECT count(*) FROM "+quoteIdentForSnapshot(table)).Scan(&n).Error)
		assert.Positivef(t, n, "%s criterion: table %s must be populated in the %s fixture so the migration suite exercises it", name, table, f.Release.Tag)
	}
}

// contactRecord pairs a manifest contact name with its canonical Record as
// read from the database (RecordForContact — the authoritative read, CLAUDE.md
// backend trap #3; RecordFromContact is never used here because it rebuilds
// from flat fields and drops exactly the data this suite protects).
type contactRecord struct {
	name   string
	record *contactmodel.Record
}

// contactRecords reads every fixture contact's canonical Record, Unscoped so
// a soft-deleted contact is still read (a migration that hard-deletes it must
// fail this suite, not vanish from it).
func contactRecords(t *testing.T, db *gorm.DB, ds *canonicalfixture.Dataset) []contactRecord {
	t.Helper()
	names := make([]string, 0, len(ds.Contacts))
	for name := range ds.Contacts {
		names = append(names, name)
	}
	sort.Strings(names)

	out := make([]contactRecord, 0, len(names))
	for _, name := range names {
		out = append(out, contactRecordFromDB(t, db, ds.Contacts[name].ID, name))
	}
	return out
}

// contactRecordFromDB reads one contact's canonical Record through
// RecordForContact — the mandated read, never RecordFromContact (CLAUDE.md
// backend trap #3). The historical fixtures store DATETIME columns as TEXT
// (the schema-copy serializes them losslessly but not with the driver's time
// affinity), so a full gorm.Model scan fails on CreatedAt; the row is read
// column-by-column instead and the neutral card/crm/passthrough columns are
// deserialized exactly the way the storage serializer does, so RecordForContact
// sees the same Card the app sees. The explicit column tags are load-bearing
// (backend trap #1): GORM's scan would otherwise derive `v_card_uid`/`e_tag`
// and silently read neither.
func contactRecordFromDB(t *testing.T, db *gorm.DB, id uint, name string) contactRecord {
	t.Helper()
	var row struct {
		ID           uint
		VCardUID     string `gorm:"column:vcard_uid"`
		ETag         string `gorm:"column:etag"`
		CardJSON     string `gorm:"column:card"`
		CRMJSON      string `gorm:"column:crm"`
		PassJSON     string `gorm:"column:passthrough"`
		Firstname    string
		Lastname     string
		Organization string
		Email        string
		Phone        string
		Birthday     string
	}
	require.NoError(t, db.Unscoped().Raw(`
		SELECT id, vcard_uid, etag, card, crm, passthrough,
		       firstname, lastname, organization, email, phone, birthday
		FROM contacts WHERE id = ?`, id).Scan(&row).Error)
	require.NotEmptyf(t, row.VCardUID, "contact %s: the stored row must carry its vcard_uid (GORM column-mapping regression?)", name)

	var c models.Contact
	c.ID = row.ID
	c.VCardUID = row.VCardUID
	c.ETag = row.ETag
	c.Firstname = row.Firstname
	c.Lastname = row.Lastname
	c.Organization = row.Organization
	c.Email = row.Email
	c.Phone = row.Phone
	c.Birthday = row.Birthday
	if row.CardJSON != "" {
		require.NoError(t, json.Unmarshal([]byte(row.CardJSON), &c.Card), "contact %s: card column is not valid neutral JSON", name)
	}
	if row.CRMJSON != "" {
		require.NoError(t, json.Unmarshal([]byte(row.CRMJSON), &c.CRM), "contact %s: crm column is not valid neutral JSON", name)
	}
	if row.PassJSON != "" {
		require.NoError(t, json.Unmarshal([]byte(row.PassJSON), &c.Passthrough), "contact %s: passthrough column is not valid neutral JSON", name)
	}

	rec := models.RecordForContact(&c, "", nil)
	require.NotNil(t, rec, "RecordForContact must never return nil for contact %s", name)
	return contactRecord{name: name, record: rec}
}

// assertContactsSemanticallyEqual is the issue's decided oracle: every
// contact's canonical Record must be semantically equivalent before and after
// the migration, per TEST-03's comparison (internal/semanticequal). A
// migration that silently drops a field with no flat-column home (trap #3)
// fails here NAMING the concept (email, adr, name.full, ...).
func assertContactsSemanticallyEqual(t *testing.T, fromTag string, before, after []contactRecord) {
	t.Helper()
	for i := range before {
		rep := semanticequal.Compare(before[i].record, after[i].record)
		if !rep.Equal() {
			t.Errorf("%s: contact %s is not semantically equivalent after the migration:\n%s", fromTag, before[i].name, rep.DiffText())
		}
	}
}
