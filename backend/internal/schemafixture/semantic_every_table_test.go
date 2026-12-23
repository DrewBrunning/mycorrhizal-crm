package schemafixture

import (
	"sort"
	"strings"
	"testing"
	"time"

	"mycorrhizal/internal/dbtest"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// Issue #3488 (part of #3461): the guard that keeps the release fixtures from
// silently regressing to "0 rows before, 0 rows after".
//
// TestMigrationsPreserveSemanticContent compares every cell of every table
// before and after a migration, but an EMPTY table compares equal to itself, so
// a table nobody seeds proves nothing about the migration that touches it.
// assertCriteriaPopulated names the milestone's criteria; this test closes the
// remaining gap generically: every table that exists in a release's schema must
// hold at least one row after the fixture is loaded and seeded, unless it is
// listed in one of the exemption sets below, each with a written reason.
//
// Exemptions are explicit table names — never a prefix or pattern match — so a
// NEW table can only join an exemption list by someone writing its name and its
// reason, and the stale-exemption check below rejects entries for tables that
// no supported release has.

// everyTableFTSBases are the FTS5 virtual tables; each owns the shadow tables
// listed in ftsShadowSuffixes. Content in them is derived by triggers from the
// seeded base tables, never seeded directly.
var everyTableFTSBases = []string{
	"activities_fts",
	"contacts_fts",
	"entities_fts",
	"field_values_fts",
	"notes_fts",
}

var ftsShadowSuffixes = []string{"", "_config", "_content", "_data", "_docsize", "_idx"}

// everyTableOperationalExemptions are the tables that are not user data: they
// hold operational state, bookkeeping or secrets of the running instance, which
// a release fixture of *user* content neither can nor should carry. They mirror
// the `exempt` bucket of controllers.declaredCascadeCoverage (the delete-cascade
// registry, which this package cannot import from a _test file), minus
// contact_sync_links, which is user data and seeded.
var everyTableOperationalExemptions = map[string]string{
	"alert_states":              "alerting state (issue #427/#428); written by the running instance, no user FK",
	"data_backfills":            "one-shot maintenance-backfill ledger (issue #485); the migration chain writes it, not the fixture",
	"data_encryption_keys":      "at-rest DEK envelope (issue #380); key material is generated per instance",
	"job_executions":            "scheduler bookkeeping; written by the running scheduler",
	"job_runs":                  "background-job run history (issue #391); written by the running scheduler, retention-purged",
	"operational_check_results": "DB-integrity diagnostics (issue #273); written by the running instance",
	"schema_migrations":         "migration bookkeeping (always has exactly the version row)",
	"server_settings":           "instance-wide settings; defaults are applied on first use, not stored",
	"storage_samples":           "storage-growth history (issue #652); written by the running instance, retention-purged",
	"sqlite_sequence":           "SQLite's internal AUTOINCREMENT counter table",
	"system_events":             "operational diagnostics (issue #424); written by the running instance, retention-purged",
}

// everyTableExemptions is the full explicit exemption map: table name -> reason.
func everyTableExemptions() map[string]string {
	out := make(map[string]string, len(everyTableOperationalExemptions)+len(everyTableFTSBases)*len(ftsShadowSuffixes))
	for name, reason := range everyTableOperationalExemptions {
		out[name] = reason
	}
	for _, base := range everyTableFTSBases {
		for _, suffix := range ftsShadowSuffixes {
			out[base+suffix] = "FTS5 table or shadow table of " + base + ": derived by triggers from the seeded base tables"
		}
	}
	return out
}

// seedRemainingUserData seeds the five user-data tables that none of the
// earlier seeding groups own, found empty by
// TestSemanticFixturePopulatesEveryUserDataTable (issue #3488). Their columns
// are identical in every supported release, but the pre-floor fixtures some
// tests load (v0.6.0 is migration 31) predate three of the tables, so each
// insert is gated on the migration that created its table.
func seedRemainingUserData(t *testing.T, f *Fixture, now time.Time) {
	t.Helper()
	userID := f.Dataset.User.ID
	ada := f.Dataset.Contacts["ada"]

	var subscriptionID, webhookID uint
	require.NoError(t, f.DB.Raw("SELECT id FROM contact_subscriptions WHERE user_id = ? ORDER BY id LIMIT 1", userID).Scan(&subscriptionID).Error)
	require.NoError(t, f.DB.Raw("SELECT id FROM webhooks WHERE user_id = ? ORDER BY id LIMIT 1", userID).Scan(&webhookID).Error)
	require.NotZero(t, subscriptionID, "seedMigrationScopeData seeds the contact subscription before this helper runs")
	require.NotZero(t, webhookID, "seedAuthNotificationDeviceData seeds the webhook before this helper runs")

	version := f.Release.Version
	insertSeedRow(t, f, "carddav_sync", // 000001
		[]string{"user_id", "sync_token", "last_modified"},
		[]any{userID, "fixture-server-sync-token-1", now})
	if version >= 32 {
		insertSeedRow(t, f, "contact_sync_conflicts", // 000032
			[]string{"id", "created_at", "updated_at", "user_id", "subscription_id", "contact_id", "field", "local_value", "remote_value", "status"},
			[]any{"fixture-conflict-1", now, now, userID, subscriptionID, ada.ID, "email", "ada@local.example", "ada@remote.example", "pending"})
	}
	if version >= 47 {
		insertSeedRow(t, f, "idempotency_keys", // 000047
			[]string{"user_id", "idempotency_key", "method", "path", "request_fingerprint", "state", "response_status", "response_body", "created_at", "updated_at"},
			[]any{userID, "fixture-idempotency-key-1", "POST", "/api/v1/contacts", "fingerprint-1", "completed", 201, `{"id":1}`, now, now})
	}
	if version >= 31 {
		insertSeedRow(t, f, "reach_out_cursors", // 000031
			[]string{"user_id", "last_audit_event_id", "updated_at"},
			[]any{userID, 2, now})
	}
	insertSeedRow(t, f, "webhook_deliveries", // 000001
		[]string{"created_at", "updated_at", "webhook_id", "event_type", "payload", "status_code", "attempts"},
		[]any{now, now, webhookID, "contact.created", `{"event":"contact.created"}`, 200, 1})
}

// releaseTables lists every table in the loaded fixture's schema.
func releaseTables(t *testing.T, f *Fixture) []string {
	t.Helper()
	var names []string
	require.NoError(t, f.DB.Raw("SELECT name FROM sqlite_master WHERE type = 'table' ORDER BY name").Scan(&names).Error)
	return names
}

func TestSemanticFixturePopulatesEveryUserDataTable(t *testing.T) {
	exemptions := everyTableExemptions()

	for _, from := range SupportedReleases {
		t.Run(from.Tag, func(t *testing.T) {
			f := Load(t, from)
			seedMigrationScopeData(t, f)

			var checked, empty []string
			for _, table := range releaseTables(t, f) {
				if _, exempt := exemptions[table]; exempt {
					continue
				}
				checked = append(checked, table)
				var n int64
				require.NoErrorf(t, f.DB.Raw("SELECT count(*) FROM "+quoteIdent(table)).Scan(&n).Error,
					"%s: counting rows in %s", from.Tag, table)
				if n == 0 {
					empty = append(empty, table)
				}
			}
			t.Logf("%s: checked %d user-data tables: %s", from.Tag, len(checked), strings.Join(checked, ", "))

			require.NotEmpty(t, checked, "%s: no user-data tables were checked; the exemption list swallowed the schema", from.Tag)
			assert.Emptyf(t, empty,
				"%s: user-data tables with no rows in the loaded fixture, so the migration suite compares 0 rows to 0 rows for them. "+
					"Seed them in seedMigrationScopeData (or, if one is genuinely not user data, add it to everyTableOperationalExemptions with a reason): %v",
				from.Tag, empty)
		})
	}

}

// TestEveryTableExemptionsNameRealTables: an exemption for a table the current
// schema no longer has would silently outlive a rename or drop, and an
// exemption that is not in the schema cannot be doing its job. Checked against
// a freshly migrated database, so a table added after the newest supported
// release (field_values_fts, #3158) is still covered.
func TestEveryTableExemptionsNameRealTables(t *testing.T) {
	var current []string
	require.NoError(t, dbtest.New(t).Raw("SELECT name FROM sqlite_master WHERE type = 'table'").Scan(&current).Error)
	have := make(map[string]bool, len(current))
	for _, name := range current {
		have[name] = true
	}
	var stale []string
	for name := range everyTableExemptions() {
		if !have[name] {
			stale = append(stale, name)
		}
	}
	sort.Strings(stale)
	assert.Emptyf(t, stale, "exemptions naming tables the current schema does not have (remove them): %v", stale)
}
