package schemafixture

import (
	"database/sql"
	"fmt"
	"path/filepath"
	"sort"
	"strings"
	"testing"

	"mycorrhizal/database"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// TestUpgradeFixtureToCurrent is MIG-02's headline upgrade test (issue #437,
// action 1): every supported-release fixture is migrated to the CURRENT schema
// through database.InitDB — the exact path the server boots through, not a
// reconstructed migration call (CLAUDE.md backend trap 1) — asserting the
// final version, a clean (non-dirty) flag, and that every table's row count
// survived. A migration that drops a table exits zero, so exit status alone
// proves nothing; the row counts are the "ran" half of the MIG-02/MIG-03
// boundary (MIG-03 proves the migration preserved *meaning*).
//
// Each release is a NAMED subtest so the CI matrix can run one release per
// job (`-run TestUpgradeFixtureToCurrent/v0.6.1`) and a failure names the
// release that broke. The v1.0.0 entry IS the longest supported skip
// (v1.0.0 -> current, issue #529) — a single additional matrix entry that is
// the higher-value shape, run here through the whole chain at once.
func TestUpgradeFixtureToCurrent(t *testing.T) {
	latest, err := database.LatestMigrationVersion()
	require.NoError(t, err)

	for _, r := range SupportedReleases {
		t.Run(r.Tag, func(t *testing.T) {
			f := Load(t, r)
			before := tableCounts(t, f.DB)
			closeFixtureDB(t, f.DB)

			db, err := database.InitDB(f.Path)
			require.NoError(t, err, "InitDB must migrate the %s fixture to the current schema", r.Tag)
			t.Cleanup(func() {
				if sqlDB, err := db.DB(); err == nil {
					_ = sqlDB.Close()
				}
			})

			version, dirty, ok, err := database.AppliedMigrationVersion(db)
			require.NoError(t, err)
			require.True(t, ok, "the upgraded %s fixture must carry a schema_migrations row", r.Tag)
			assert.EqualValuesf(t, latest, version, "%s -> current must land on the current schema", r.Tag)
			assert.False(t, dirty)

			assertRowCountsPreserved(t, fmt.Sprintf("%s -> current", r.Tag), before, tableCounts(t, db))
		})
	}
}

// migrationDiagnosticTables are system-generated bookkeeping tables that a
// migration run itself legitimately appends to — RunMigrations records a
// migration_completed row into system_events on every schema advance — so
// their row counts are not stable across an upgrade and must not be asserted
// equal. Every other table is user data and must survive exactly.
var migrationDiagnosticTables = map[string]bool{
	"system_events": true,
}

// assertRowCountsPreserved asserts that every table in before still holds the
// same row count in after, skipping migrationDiagnosticTables. The step name
// identifies the failing leg in the message.
func assertRowCountsPreserved(t *testing.T, step string, before, after map[string]int64) {
	t.Helper()
	for table, want := range before {
		if migrationDiagnosticTables[table] {
			continue
		}
		assert.Equalf(t, want, after[table],
			"%s must preserve %s row counts", step, table)
	}
}

// TestEveryMigrationRoundTripsUpDownUp is MIG-02's down-direction gate (issue
// #437 action 6): every migration in the chain must round-trip up -> down ->
// up against a POPULATED fixture — an empty-schema round trip proves nothing
// (issue #530 keeps .down.sql required), and the populated fixture is what
// shows a down migration that destroys pre-existing data. Each migration v is
// tested on a fixture built at version v-1 from the canonical manifest data
// intersected to that schema, so:
//
//   - the up migration runs over real rows;
//   - MigrateDown (exactly one step, the migration this test is about) must
//     reverse it AND leave the version v-1 rows intact;
//   - the re-up must apply cleanly again on top of the restored rows.
//
// Row CONTENT is compared too, not just row counts (issue #3489): the pre-up
// content snapshot and the post-down snapshot must be identical cell-for-cell,
// so a down that rewrites a column value (while keeping the row count) fails.
// A down documented as lossy may lose exactly the rows or columns it names in
// lossyDowns, with a written reason; anything else fails.
//
// Row counts are asserted after every leg, in both directions. The schema is
// asserted byte-exact too (MIG-05, issue #440 action 4): the fingerprint after
// a down must equal the fingerprint before its up, so "what `make migrate-down`
// destroys" is specified by the migration itself and pinned by CI — exactly the
// objects and columns its up created, and nothing pre-existing — rather than
// discovered by an operator at 2am. The re-up leg independently guards this
// (a leftover table/column/index breaks it), but only the fingerprint catches a
// down that removes MORE than its up created.
func TestEveryMigrationRoundTripsUpDownUp(t *testing.T) {
	data := extractManifestData(t)

	latest, err := database.LatestMigrationVersion()
	require.NoError(t, err)

	for v := uint(1); v <= latest; v++ {
		t.Run(fmt.Sprintf("%06d", v), func(t *testing.T) {
			path := buildVersionFixturePath(t, data, v-1)
			before := tableCountsAtPath(t, path)
			beforeSchema := schemaFingerprintAtPath(t, path)
			beforeContent := contentSnapshotAtPath(t, path)

			require.NoError(t, database.MigrateUpTo(path, v), "migration %06d up must apply", v)
			assertFixtureVersion(t, path, v)
			assertRowCountsPreserved(t, fmt.Sprintf("up %06d", v), before, tableCountsAtPath(t, path))

			require.NoError(t, database.MigrateDown(path), "migration %06d down must apply", v)
			assertFixtureVersion(t, path, v-1)
			assertRowCountsPreserved(t, fmt.Sprintf("down %06d", v), before, tableCountsAtPath(t, path))
			assert.Equal(t, beforeSchema, schemaFingerprintAtPath(t, path),
				"down %06d must restore the pre-up schema exactly: a down migration destroys exactly what its up created, and nothing more", v)
			assertContentRoundTrip(t, v, beforeContent, contentSnapshotAtPath(t, path))

			require.NoError(t, database.MigrateUpTo(path, v), "migration %06d re-up must apply", v)
			assertFixtureVersion(t, path, v)
			assertRowCountsPreserved(t, fmt.Sprintf("re-up %06d", v), before, tableCountsAtPath(t, path))
		})
	}
}

// schemaFingerprintAtPath opens path, returns the canonical schema fingerprint
// of the database at it, and closes the handle again — the same pattern as
// tableCountsAtPath: a migration step must never run against a stale open
// connection.
func schemaFingerprintAtPath(t *testing.T, path string) string {
	t.Helper()
	db, err := database.OpenMigratedFile(path)
	require.NoError(t, err)
	defer func() {
		if sqlDB, err := db.DB(); err == nil {
			_ = sqlDB.Close()
		}
	}()
	return schemaFingerprint(t, db)
}

// contentSnapshotAtPath opens path, returns the canonical content snapshot of
// the database at it, and closes the handle again — the same pattern as
// schemaFingerprintAtPath: a migration step must never run against a stale open
// connection.
func contentSnapshotAtPath(t *testing.T, path string) *contentSnapshot {
	t.Helper()
	db, err := database.OpenMigratedFile(path)
	require.NoError(t, err)
	defer func() {
		if sqlDB, err := db.DB(); err == nil {
			_ = sqlDB.Close()
		}
	}()
	return captureContentSnapshot(t, db)
}

// snapshotColumn names one table column in a contentSnapshot.
type snapshotColumn struct {
	table  string
	column string
}

// lossyDownException documents a down migration that is expected to lose user
// data. reason is the written justification. allowedColumns exempts exactly the
// cells the down changes or drops; discardRows names exactly the rows it
// deletes (nil means none). Every other row and cell is still compared
// strictly, so an exception can never hide an unrelated destructive change.
// Prefer the narrowest entry possible.
type lossyDownException struct {
	reason         string
	allowedColumns []snapshotColumn
	discardRows    func(table string, row map[string]string) bool
}

// lossyDowns is the complete allowlist of down migrations that lose data by
// design, each with the reason recorded in its SQL. A down that loses data
// without an entry here fails the round trip. Keep this list short: it records
// deliberate, documented loss — it is not a place to silence a failing
// migration.
var lossyDowns = map[uint]lossyDownException{
	22: {
		reason: "000022_flat_address_substreet_fields.down.sql is a documented deliberate no-op: its up " +
			"re-derives contacts.addresses from the authoritative card (a one-way data recovery), and the " +
			"down must not strip the recovered keys back out or the next save would lose them. The pre-up " +
			"fixture is populated from current-shape JSON, so the recovered address data appears as a value " +
			"change across up/down; only contacts.addresses is exempt, the rest of the row is compared.",
		allowedColumns: []snapshotColumn{{table: "contacts", column: "addresses"}},
	},
	71: {
		reason: "000071_address_ids.down.sql is documented destructive for the flat contacts.addresses " +
			"copy: it removes the id, coordinates and sensitivity keys the upgrade added. The pre-up " +
			"fixture is populated from current-shape JSON (already carrying ids), so the round trip " +
			"legitimately loses exactly those keys in that one column; the card copy and every other " +
			"column are still compared.",
		allowedColumns: []snapshotColumn{{table: "contacts", column: "addresses"}},
	},
	99: {
		reason: "000099_custom_field_retired_state.down.sql rebuilds audit_events with the narrower " +
			"pre-'retire' CHECK and explicitly discards rows whose operation is 'retire'; those rows " +
			"cannot exist in the pre-up schema, so their loss is unavoidable and documented in the down SQL.",
		discardRows: func(table string, row map[string]string) bool {
			return table == "audit_events" && row["operation"] == "retire"
		},
	},
}

// contentRoundTripDiffs returns the differences between the pre-up content and
// the post-down content for migration version, after applying only that
// version's documented loss. An unchanged round trip returns nil; anything else
// names the loss.
func contentRoundTripDiffs(version uint, before, after *contentSnapshot) []string {
	expected := before
	if ex, ok := lossyDowns[version]; ok {
		expected = cloneSnapshot(before)
		for _, col := range ex.allowedColumns {
			dropSnapshotColumn(expected, col.table, col.column)
		}
		discardLossyRows(expected, ex.discardRows)
	}
	return diffSnapshots(expected, after)
}

// dropSnapshotColumn removes one column from a snapshot before comparison: the
// down is documented to change or drop it, so its pre-up value cannot be
// asserted. Row identity and every other column stay under comparison.
func dropSnapshotColumn(snap *contentSnapshot, table, column string) {
	cols := snap.columns[table]
	kept := make([]string, 0, len(cols))
	for _, c := range cols {
		if c != column {
			kept = append(kept, c)
		}
	}
	snap.columns[table] = kept
	for _, row := range snap.rows[table] {
		delete(row, column)
	}
}

// discardLossyRows removes from snap every row the down is documented to lose.
// Deleting the row from the expected state (rather than the observed state)
// keeps the comparison honest: the observed database must still contain every
// row the exception does NOT name.
func discardLossyRows(snap *contentSnapshot, discard func(table string, row map[string]string) bool) {
	if discard == nil {
		return
	}
	for table, rows := range snap.rows {
		for rid, row := range rows {
			if discard(table, row) {
				delete(rows, rid)
			}
		}
	}
}

// assertContentRoundTrip asserts the post-down content equals the pre-up
// content, allowing only the rows or columns a documented lossy down names.
func assertContentRoundTrip(t *testing.T, version uint, before, after *contentSnapshot) {
	t.Helper()
	for _, d := range contentRoundTripDiffs(version, before, after) {
		t.Errorf("down %06d must restore the pre-up row content: %s", version, d)
	}
}

// TestContentRoundTripComparisonIsNotVacuous is the positive control for the
// up/down content round trip: it proves the comparison is not a vacuous 0==0
// pass. An unchanged snapshot matches; a mutated cell and a lost row fail; a
// documented lossy down permits only the rows it names — an unrelated loss in
// the same migration still fails, and a lossy table outside the allowlist is
// never excused.
func TestContentRoundTripComparisonIsNotVacuous(t *testing.T) {
	base := buildTestSnapshot(map[string]map[string]map[string]string{
		"contacts": {
			"1": {"vcard_uid": "uid-ada", "firstname": "Ada"},
		},
		"audit_events": {
			"7": {"operation": "retire"},
			"8": {"operation": "update"},
		},
		"notes": {
			"1": {"date": "2026-01-02 03:04:05+00:00"},
		},
	})

	t.Run("unchanged snapshot is equal", func(t *testing.T) {
		assert.Empty(t, contentRoundTripDiffs(1, base, cloneSnapshot(base)))
	})

	t.Run("mutated cell fails", func(t *testing.T) {
		after := cloneSnapshot(base)
		after.rows["contacts"]["1"]["firstname"] = "Grace"
		diffs := contentRoundTripDiffs(1, base, after)
		require.NotEmpty(t, diffs, "a changed column value must be reported")
		assert.Contains(t, strings.Join(diffs, "\n"),
			`contacts row 1 column firstname: "Ada" -> "Grace"`)
	})

	t.Run("lost row outside the allowlist fails", func(t *testing.T) {
		after := cloneSnapshot(base)
		delete(after.rows["notes"], "1")
		diffs := contentRoundTripDiffs(1, base, after)
		require.NotEmpty(t, diffs, "a lossy table not named by lossyDowns must fail")
		assert.Contains(t, strings.Join(diffs, "\n"), "table notes: row 1 was removed")
	})

	t.Run("documented lossy down permits its named rows only", func(t *testing.T) {
		after := cloneSnapshot(base)
		delete(after.rows["audit_events"], "7")
		assert.Empty(t, contentRoundTripDiffs(99, base, after),
			"000099 may discard the retire audit row it documents")
	})

	t.Run("documented lossy down still fails on an unrelated loss", func(t *testing.T) {
		after := cloneSnapshot(base)
		delete(after.rows["audit_events"], "7")
		delete(after.rows["notes"], "1")
		diffs := contentRoundTripDiffs(99, base, after)
		require.NotEmpty(t, diffs, "a documented exception must not hide an unrelated loss")
		assert.Contains(t, strings.Join(diffs, "\n"), "table notes: row 1 was removed")
	})

	t.Run("documented lossy down still fails on a non-retire audit row", func(t *testing.T) {
		after := cloneSnapshot(base)
		delete(after.rows["audit_events"], "8")
		diffs := contentRoundTripDiffs(99, base, after)
		require.NotEmpty(t, diffs, "the 000099 exception names only 'retire' rows")
		assert.Contains(t, strings.Join(diffs, "\n"), "table audit_events: row 8 was removed")
	})

	t.Run("allowed column does not excuse another column", func(t *testing.T) {
		after := cloneSnapshot(base)
		after.rows["contacts"]["1"]["firstname"] = "Grace" // never exempt
		diffs := contentRoundTripDiffs(71, base, after)
		require.NotEmpty(t, diffs, "000071 exempts contacts.addresses only")
		assert.Contains(t, strings.Join(diffs, "\n"),
			`contacts row 1 column firstname: "Ada" -> "Grace"`)
	})

	t.Run("every exception has a written reason and names its loss", func(t *testing.T) {
		for version, ex := range lossyDowns {
			assert.NotEmptyf(t, strings.TrimSpace(ex.reason),
				"lossyDowns[%d] must document why its down is allowed to lose data", version)
			assert.Truef(t, len(ex.allowedColumns) > 0 || ex.discardRows != nil,
				"lossyDowns[%d] must name the columns or rows its down may lose", version)
		}
	})
}

// schemaFingerprint returns a canonical, sorted text encoding of the database's
// schema: every non-internal sqlite_master object (tables, virtual tables,
// indexes, triggers) with its CREATE statement, plus every table's full column
// definition (PRAGMA table_info) — the latter because SQLite never rewrites the
// original CREATE TABLE statement in sqlite_master on ALTER TABLE ADD/DROP
// COLUMN, so a column-level destruction would be invisible to the sqlite_master
// text alone. Two databases with identical fingerprints hold the same schema
// objects with the same columns.
func schemaFingerprint(t *testing.T, db *gorm.DB) string {
	t.Helper()
	var objects []struct {
		Type    string
		Name    string
		SQL     string
		TblName string
	}
	// schema_migrations is golang-migrate's own bookkeeping, not application
	// schema: it is created lazily and left behind (empty) after the final
	// down, so a version-0 fixture has it and an unmigrated file does not.
	// Filtered by tbl_name so its version_unique index is excluded too.
	require.NoError(t, db.Raw(`
		SELECT type, name, COALESCE(sql, '') AS sql, tbl_name FROM sqlite_master
		WHERE name NOT LIKE 'sqlite_%' AND tbl_name != 'schema_migrations'
		ORDER BY type, name`).Scan(&objects).Error)

	var b strings.Builder
	for _, o := range objects {
		// SQLite rewrites the CREATE statement's table name with double quotes
		// when a table is recreated via ALTER TABLE ... RENAME (migration
		// 000034's audit_events rebuild does this in both directions). The
		// quotes are identifier quoting, never literal content in this DDL
		// (CHECK/DEFAULT bodies use single quotes), so stripping them makes the
		// fingerprint compare semantics rather than quoting cosmetics.
		fmt.Fprintf(&b, "%s|%s|%s\n", o.Type, o.Name, strings.ReplaceAll(strings.TrimSpace(o.SQL), `"`, ""))
		if o.Type != "table" {
			continue
		}
		var cols []struct {
			CID     int
			Name    string
			Type    string
			NotNull int
			Default *string
			PK      int
		}
		require.NoError(t, db.Raw(`PRAGMA table_info("`+strings.ReplaceAll(o.Name, `"`, `""`)+`")`).Scan(&cols).Error)
		sort.Slice(cols, func(i, j int) bool { return cols[i].CID < cols[j].CID })
		for _, c := range cols {
			dflt := ""
			if c.Default != nil {
				dflt = *c.Default
			}
			fmt.Fprintf(&b, "  col|%d|%s|%s|%d|%s|%d\n", c.CID, c.Name, c.Type, c.NotNull, dflt, c.PK)
		}
	}
	return b.String()
}

// extractManifestData populates one current-schema scratch database from the
// canonical manifest and extracts its data, so the down-direction test can
// build every version's fixture from a single population (the expensive part
// of Load) instead of repopulating per version.
func extractManifestData(t *testing.T) map[string]tableData {
	t.Helper()
	data, _, err := populateCurrentSchema(t, Release{})
	if err != nil {
		t.Fatalf("schemafixture: populating manifest dataset: %v", err) // # pragma: no cover — a committed manifest against a migrated scratch DB always populates
	}
	return data
}

// buildVersionFixturePath builds a populated fixture DATABASE FILE whose
// schema is exactly migration version v (via MigrateUpTo over the frozen
// embedded chain — equivalent to a release whose highest applied migration is
// v), copies the pre-extracted manifest data into it (columns intersected to
// that version), and returns the CLOSED file path. The connection is closed
// so the caller can migrate the file without a stale handle, mirroring
// closeFixtureDB in the release-fixture tests.
//
// Version 0 (no schema) is special-cased: MigrateUpTo(0) is not a real
// migration target, and the initial-schema migration's fixture is empty by
// definition — the copy is a no-op because no tables exist yet.
func buildVersionFixturePath(t *testing.T, data map[string]tableData, version uint) string {
	t.Helper()
	path := filepath.Join(t.TempDir(), "fixture.db")
	if version > 0 {
		if err := database.MigrateUpTo(path, version); err != nil {
			t.Fatalf("schemafixture: building version-%d schema: %v", version, err) // # pragma: no cover — the frozen chain always migrates a fresh file
		}
	}

	conn, err := sqlOpenFixture(path)
	if err != nil {
		t.Fatalf("schemafixture: opening version-%d fixture: %v", version, err) // # pragma: no cover — a driver already registered cannot fail to open a file DSN
	}
	// The copy inserts in alphabetical table order, so foreign-key enforcement
	// must be off for the copying connection (openDSN enables it; the release
	// path relies on the dump's own PRAGMA foreign_keys=OFF for the same).
	if _, err := conn.Exec("PRAGMA foreign_keys=OFF"); err != nil {
		_ = conn.Close()
		t.Fatalf("schemafixture: disabling foreign keys for version-%d copy: %v", version, err) // # pragma: no cover — a fresh connection accepts PRAGMA
	}
	if err := copyData(conn, data); err != nil {
		_ = conn.Close()
		t.Fatalf("schemafixture: populating version-%d schema with manifest data: %v", version, err) // # pragma: no cover — an INSERT against columns just read from this schema cannot fail
	}
	if err := conn.Close(); err != nil {
		t.Fatalf("schemafixture: closing version-%d schema connection: %v", version, err) // # pragma: no cover — Close on an open handle does not fail
	}
	return path
}

// sqlOpenFixture opens a raw connection to a fixture database file with the
// app's standard DSN, for the raw data copy in buildVersionFixturePath.
func sqlOpenFixture(path string) (*sql.DB, error) {
	return sql.Open("sqlite", path+"?_pragma=journal_mode(WAL)&_pragma=foreign_keys(1)&_pragma=busy_timeout(5000)&_txlock=immediate")
}

// tableCountsAtPath opens path read-only, returns every table's row count (the
// same shape tableCounts produces for an open GORM handle), and closes the
// handle again — a migration step must never run against a stale open
// connection (the closeFixtureDB pattern).
func tableCountsAtPath(t *testing.T, path string) map[string]int64 {
	t.Helper()
	db, err := database.OpenMigratedFile(path)
	require.NoError(t, err)
	defer func() {
		if sqlDB, err := db.DB(); err == nil {
			_ = sqlDB.Close()
		}
	}()
	return tableCounts(t, db)
}

// assertFixtureVersion asserts the database at path is at exactly want,
// clean. Version 0 is represented by an absent schema_migrations row
// (golang-migrate deletes it on the final down), which MigrationVersion
// reports as ok=false.
func assertFixtureVersion(t *testing.T, path string, want uint) {
	t.Helper()
	version, dirty, ok, err := database.MigrationVersion(path)
	require.NoError(t, err)
	if want == 0 {
		assert.False(t, ok, "a database at version 0 must report no applied migration")
		return
	}
	require.Truef(t, ok, "a database at version %d must carry a schema_migrations row", want)
	assert.EqualValues(t, want, version)
	assert.False(t, dirty)
}
