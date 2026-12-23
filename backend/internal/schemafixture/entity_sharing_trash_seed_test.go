package schemafixture

import (
	"strings"
	"testing"
	"time"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// Issue #3486 (part of #3461): the entity, sharing and trash tables the
// canonical contact manifest does not populate. Without rows here the MIG-03
// content comparison is a vacuous 0-row-before/0-row-after check, so a lossy
// rebuild on any of them goes undetected.

// entitySharingTrashTables is the exact table set this seeding group owns,
// paired with the migration that created it. It drives both the seed's version
// gates and the focused population guard below, so the two cannot drift.
var entitySharingTrashTables = []struct {
	table   string
	created uint
}{
	{"contact_shares", 8},
	{"contact_deletion_snapshots", 81},
	{"contact_field_overrides", 84},
	{"share_grants", 90},
	{"share_blocks", 90},
	{"entities", 91},
	{"contact_entity_links", 91},
	{"entity_deletion_snapshots", 91},
	{"share_grant_notifications", 92},
}

// seedEntitySharingTrashData writes rows into every entity, sharing and trash
// table that exists at the fixture's release version. Each insert is gated on
// `f.Release.Version` against the migration that created the table
// (entitySharingTrashTables); none of these tables gained columns later in the
// supported range, so the table gate is the whole version gate. Raw SQL is
// deliberate: the current GORM models (and their hooks) assume columns a
// historical schema may not have.
func seedEntitySharingTrashData(t *testing.T, f *Fixture, now time.Time) {
	t.Helper()
	version := f.Release.Version
	userID := f.Dataset.User.ID
	ada := f.Dataset.Contacts["ada"]

	// A second account on the same instance: every sharing table is a
	// cross-user edge, and share_grants carries CHECK (from_user_id <>
	// to_user_id). The fixture manifest is single-user, so create the
	// recipient raw exactly like the manifest user.
	var recipientID uint
	if version >= 8 {
		insertEntitySharingTrashRow(t, f, "users", []string{
			"created_at", "updated_at", "username", "password", "email",
		}, []any{
			now, now, "fixture-share-recipient", "fixture-password-1!",
			"fixture-share-recipient@example.com",
		})
		require.NoError(t, f.DB.Raw(
			"SELECT id FROM users WHERE username = ?", "fixture-share-recipient").Scan(&recipientID).Error)
		require.NotZero(t, recipientID, "the share recipient account must exist")
	}

	// One-time filtered contact copy (000008).
	if version >= 8 {
		insertEntitySharingTrashRow(t, f, "contact_shares", []string{
			"id", "created_at", "updated_at", "from_user_id", "to_user_id",
			"contact_display_name", "payload", "status", "responded_at",
		}, []any{
			"fixture-contact-share", now, now, userID, recipientID,
			"Ada Lovelace",
			`{"@type":"Card","version":"1.0","uid":"` + ada.VCardUID + `"}`,
			"accepted", now,
		})
	}

	// Contact trash snapshot (000081): the decommissioned contact is the
	// realistic owner of one.
	if version >= 81 {
		gina, ok := f.Dataset.Contacts["gina"]
		require.True(t, ok, "the manifest must carry the soft-deleted contact gina")
		insertEntitySharingTrashRow(t, f, "contact_deletion_snapshots", []string{
			"id", "created_at", "updated_at", "user_id", "contact_id",
			"contact_vcard_uid", "trashed_at", "payload_version", "payload",
		}, []any{
			"fixture-contact-deletion-snapshot", now, now, userID, gina.ID,
			gina.VCardUID, now, 1,
			`{"version":1,"soft_deleted":[],"hard_deleted":[]}`,
		})
	}

	// Per-contact visibility override (000084).
	if version >= 84 {
		insertEntitySharingTrashRow(t, f, "contact_field_overrides", []string{
			"created_at", "updated_at", "user_id", "contact_vcard_uid",
			"field_key", "state",
		}, []any{
			now, now, userID, ada.VCardUID, "emails", "hide",
		})
	}

	// Standing share (000090). `active` exercises the responded_at branch and
	// the live-grant partial unique index; the block below is a separate edge.
	if version >= 90 {
		insertEntitySharingTrashRow(t, f, "share_grants", []string{
			"id", "from_user_id", "to_user_id", "entity_type", "entity_id",
			"sections", "reconfirm_sections", "status", "responded_at",
			"expires_at", "revoked_at", "revoked_reason", "revision",
			"created_at", "updated_at",
		}, []any{
			"fixture-share-grant", userID, recipientID, "contact", ada.VCardUID,
			`["names","emails"]`, `[]`, "active", now,
			nil, nil, nil, 1, now, now,
		})

		// Block edge (000090): blocker -> blocked, hard delete.
		insertEntitySharingTrashRow(t, f, "share_blocks", []string{
			"blocker_user_id", "blocked_user_id", "created_at",
		}, []any{recipientID, userID, now})
	}

	// Reusable entities (000091): one live organisation and one trashed pet,
	// so both the live and soft-deleted shapes are carried through migration.
	if version >= 91 {
		insertEntitySharingTrashRow(t, f, "entities", []string{
			"id", "created_at", "updated_at", "deleted_at", "user_id", "kind",
			"name", "name_key", "core", "sensitivity", "etag", "revision",
		}, []any{
			"fixture-entity-organisation", now, now, nil, userID, "organisation",
			"Analytical Engine Co.", "analytical engine co",
			`{"organization":{"name":"Analytical Engine Co."},"notes":"Fixture organisation"}`,
			"normal", "e-fixture-entity-organisation-1", 1,
		})
		insertEntitySharingTrashRow(t, f, "entities", []string{
			"id", "created_at", "updated_at", "deleted_at", "user_id", "kind",
			"name", "name_key", "core", "sensitivity", "etag", "revision",
		}, []any{
			"fixture-entity-pet", now, now, now, userID, "pet",
			"Ada's Cat", "ada's cat",
			`{"species":"cat","breed":"Tabby","notes":"Fixture pet"}`,
			"private", "e-fixture-entity-pet-1", 1,
		})

		// Contact -> organisation link (000091), live and primary.
		insertEntitySharingTrashRow(t, f, "contact_entity_links", []string{
			"id", "created_at", "updated_at", "deleted_at", "deletion_batch_id",
			"user_id", "contact_vcard_uid", "entity_id", "kind", "role",
			"role_label", "is_primary", "period", "sensitivity", "etag",
			"revision",
		}, []any{
			"fixture-contact-entity-link", now, now, nil, nil,
			userID, ada.VCardUID, "fixture-entity-organisation", "organisation",
			"employee", "Mathematician", 1, nil, "normal",
			"e-fixture-contact-entity-link-1", 1,
		})

		// Entity trash snapshot (000091) for the trashed pet.
		insertEntitySharingTrashRow(t, f, "entity_deletion_snapshots", []string{
			"id", "created_at", "updated_at", "user_id", "entity_id",
			"deletion_batch_id", "trashed_at", "payload_version", "payload",
		}, []any{
			"fixture-entity-deletion-snapshot", now, now, userID,
			"fixture-entity-pet", "fixture-deletion-batch", now, 1,
			`{"version":1,"field_values":[]}`,
		})
	}

	// Recipient's in-app notice (000092).
	if version >= 92 {
		insertEntitySharingTrashRow(t, f, "share_grant_notifications", []string{
			"user_id", "from_user_id", "kind", "entity_type", "read_at",
			"created_at", "updated_at",
		}, []any{
			recipientID, userID, "pending", "contact", nil, now, now,
		})
	}
}

// insertEntitySharingTrashRow inserts one row with raw SQL. Values are bound
// parameters; the column and table names are internal constants, never request
// input. (Named distinctly from the sibling auth-seed helper so the two
// branches merge without a duplicate declaration.)
func insertEntitySharingTrashRow(t *testing.T, f *Fixture, table string, columns []string, values []any) {
	t.Helper()
	require.Equalf(t, len(columns), len(values),
		"seeding %s: %d columns but %d values", table, len(columns), len(values))
	placeholders := strings.TrimSuffix(strings.Repeat("?, ", len(columns)), ", ")
	query := "INSERT INTO " + quoteIdent(table) + " (" + strings.Join(columns, ", ") + ") VALUES (" + placeholders + ")"
	require.NoErrorf(t, f.DB.Exec(query, values...).Error, "seeding a %s row", table)
}

// TestSeedMigrationScopeDataPopulatesEntitySharingTrashTables is the focused
// guard for issue #3486 until the parent's every-table guard (#3488) lands.
// Loading the newest supported release plus the seed must leave every table
// this group owns non-empty, so removing one gated insert fails by name
// instead of silently restoring a vacuous 0-row content comparison.
func TestSeedMigrationScopeDataPopulatesEntitySharingTrashTables(t *testing.T) {
	newest := SupportedReleases[len(SupportedReleases)-1]
	f := Load(t, newest)
	seedMigrationScopeData(t, f)

	for _, entry := range entitySharingTrashTables {
		require.GreaterOrEqualf(t, newest.Version, entry.created,
			"%s: table %s was created after this release; the seed gate list is stale", newest.Tag, entry.table)
		var n int64
		require.NoErrorf(t, f.DB.Raw("SELECT count(*) FROM "+quoteIdent(entry.table)).Scan(&n).Error,
			"%s: reading %s", newest.Tag, entry.table)
		assert.Positivef(t, n,
			"%s: table %s must be populated by seedMigrationScopeData so the migration suite exercises it (issue #3486)",
			newest.Tag, entry.table)
	}
}
