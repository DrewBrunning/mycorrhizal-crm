package schemafixture

import (
	"database/sql"
	"io/fs"
	"os"
	"path/filepath"
	"testing"
	"time"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// TestLiteralCoversEverySQLValueType pins the value-serialization switch used
// to build the data-copy INSERTs. Every database/sql value class must render
// to a valid SQL literal — NULL, INTEGER, REAL, bool (defensive; SQLite has no
// bool), BLOB, TEXT, time.Time (the type a DATETIME column scans as), and
// anything unexpected.
func TestLiteralCoversEverySQLValueType(t *testing.T) {
	type customValue string
	cases := []struct {
		in   any
		want string
	}{
		{nil, "NULL"},
		{int64(42), "42"},
		{int64(-7), "-7"},
		{float64(3.5), "3.5"},
		{true, "1"},
		{false, "0"},
		{[]byte{0x41, 0x00, 0xFF}, "X'4100ff'"},
		{[]byte{}, "X''"},
		{"it's", "'it''s'"},
		{"plain", "'plain'"},
		{customValue("it's unexpected"), "'it''s unexpected'"},
	}
	for _, c := range cases {
		assert.Equal(t, c.want, literal(c.in), "literal(%v)", c.in)
	}

	// time.Time (a DATETIME column's scanned type) renders as RFC3339Nano
	// UTC — the format production migration-written rows use, and one GORM's
	// SQLite driver can scan back into a time.Time field. A non-UTC input is
	// normalised to UTC.
	when := time.Date(2026, 8, 4, 12, 0, 0, 0, time.UTC)
	assert.Equal(t, "'2026-08-04T12:00:00Z'", literal(when))
	loc := time.FixedZone("CDT", -5*3600)
	assert.Equal(t, "'2026-08-04T17:30:00Z'", literal(time.Date(2026, 8, 4, 12, 30, 0, 0, loc)))
	assert.Equal(t, "'2026-08-04T12:00:00.123456789Z'", literal(time.Date(2026, 8, 4, 12, 0, 0, 123456789, time.UTC)))
}

// TestQuoteIdentRoundTrips tests the identifier quoting used on internal
// sqlite_master-derived names: embedded double quotes are doubled, and the
// result survives a round trip through SQLite as an identifier.
func TestQuoteIdentRoundTrips(t *testing.T) {
	assert.Equal(t, `"contacts"`, quoteIdent("contacts"))
	assert.Equal(t, `"weird""name"`, quoteIdent(`weird"name`))
	assert.Equal(t, `"a", "b"`, quoteIdents([]string{"a", "b"}))
	assert.Equal(t, `""`, quoteIdents([]string{""}))
}

// TestSortedKeysIsDeterministic pins the stable copy order copyData relies on.
func TestSortedKeysIsDeterministic(t *testing.T) {
	m := map[string]tableData{
		"z": {Table: "z"},
		"a": {Table: "a"},
		"m": {Table: "m"},
	}
	assert.Equal(t, []string{"a", "m", "z"}, sortedKeys(m))
}

// TestDumpFileNamesMatchConvention pins the v0.6.N.sql naming the loader,
// completeness test, and docker-publish gate all depend on.
func TestDumpFileNamesMatchConvention(t *testing.T) {
	assert.Equal(t, "v0.6.0.sql", DumpFile(Release{Tag: "v0.6.0", Version: 31}))
	assert.Equal(t, "v0.6.3.sql", DumpFile(Release{Tag: "v0.6.3", Version: 44}))
}

// TestIsShadowOfVirtual pins the shadow-table prefix predicate: a virtual
// table is not its own shadow, a distinct table sharing the prefix is, and an
// unrelated name is not. The predicate is prefix-based — filterShadowTables
// applies it only to type='table' rows, so an FTS trigger (which shares the
// naming) is dropped from filtering at the caller, not here.
func TestIsShadowOfVirtual(t *testing.T) {
	virtual := map[string]bool{"contacts_fts": true}
	assert.False(t, isShadowOfVirtual("contacts_fts", virtual))
	assert.True(t, isShadowOfVirtual("contacts_fts_data", virtual))
	assert.True(t, isShadowOfVirtual("contacts_fts_config", virtual))
	assert.False(t, isShadowOfVirtual("contacts", virtual))
	assert.False(t, isShadowOfVirtual("users", virtual))
}

// TestReadDumpMissingRelease is a direct unit test of readDump's error path:
// a release with no committed dump fails loudly rather than returning empty
// bytes (a fixture silently built from nothing would be a worse failure).
func TestReadDumpMissingRelease(t *testing.T) {
	_, err := readDump(Release{Tag: "v0.6.999", Version: 999})
	require.ErrorIs(t, err, fs.ErrNotExist, "a release with no committed dump must surface a not-exist error, not a different failure")
}

// TestFindRepoRootFromNonRepoDir exercises the walk-up failure path: from a
// directory that is not under the repository, findRepoRoot must error rather
// than loop forever.
func TestFindRepoRootFromNonRepoDir(t *testing.T) {
	empty := t.TempDir()
	t.Chdir(empty)
	_, err := findRepoRoot()
	require.ErrorContains(t, err, "repo root not found")
}

// TestFindSchemaDirFromNonRepoDir mirrors the above for findSchemaDir.
func TestFindSchemaDirFromNonRepoDir(t *testing.T) {
	empty := t.TempDir()
	t.Chdir(empty)
	_, err := findSchemaDir()
	require.ErrorContains(t, err, "repo root not found", "findSchemaDir must propagate findRepoRoot's failure, not return an empty dir")
}

// TestFindSchemaDirMissingSchemasDir covers the repo-root-found-but-dumps-
// directory-missing diagnostic: findSchemaDir must name the expected path
// rather than silently returning a directory that does not exist.
func TestFindSchemaDirMissingSchemasDir(t *testing.T) {
	root := t.TempDir()
	require.NoError(t, os.MkdirAll(filepath.Join(root, "backend", "database", "migrations"), 0o755))
	t.Chdir(root)
	_, err := findSchemaDir()
	require.ErrorContains(t, err, "schemas dir backend/database/testdata/schemas not found")
}

// TestCopyDataSkipsTablesAbsentEmptyOrWithNoSharedColumns pins copyData's
// version-appropriate subsetting contract at its skip boundaries: a source
// table missing from the target schema, an empty source table, and a table
// with no overlapping columns are all skipped without error, while a table
// with a subset of shared columns copies only those columns and every row.
func TestCopyDataSkipsTablesAbsentEmptyOrWithNoSharedColumns(t *testing.T) {
	conn, err := sql.Open("sqlite", filepath.Join(t.TempDir(), "target.db"))
	require.NoError(t, err)
	t.Cleanup(func() { _ = conn.Close() })

	_, err = conn.Exec(`CREATE TABLE shared (
		id INTEGER,
		keep TEXT,
		target_only TEXT
	);
	CREATE TABLE empty_target (id INTEGER);
	CREATE TABLE no_shared (target_only TEXT);`)
	require.NoError(t, err)

	data := map[string]tableData{
		"absent_target": {
			Table:   "absent_target",
			Columns: []string{"id"},
			Rows:    [][]any{{int64(1)}},
		},
		"empty_target": {
			Table:   "empty_target",
			Columns: []string{"id"},
		},
		"no_shared": {
			Table:   "no_shared",
			Columns: []string{"source_only"},
			Rows:    [][]any{{"discarded"}},
		},
		"shared": {
			Table:   "shared",
			Columns: []string{"id", "keep", "source_only"},
			Rows: [][]any{
				{int64(1), "it's kept", "not copied"},
				{int64(2), "also kept", "not copied either"},
			},
		},
	}

	require.NoError(t, copyData(conn, data))

	var absent int64
	require.NoError(t, conn.QueryRow(`SELECT count(*) FROM sqlite_master WHERE type = 'table' AND name = 'absent_target'`).Scan(&absent))
	assert.Zero(t, absent, "a table absent from the target schema must not be created")
	for _, table := range []string{"empty_target", "no_shared"} {
		var rows int64
		require.NoError(t, conn.QueryRow(`SELECT count(*) FROM `+quoteIdent(table)).Scan(&rows))
		assert.Zero(t, rows, "%s must have no rows after copyData", table)
	}

	rows, err := conn.Query(`SELECT id, keep, target_only FROM shared ORDER BY id`)
	require.NoError(t, err)
	defer rows.Close()
	type gotRow struct {
		id         int64
		keep       string
		targetOnly sql.NullString
	}
	var got []gotRow
	for rows.Next() {
		var r gotRow
		require.NoError(t, rows.Scan(&r.id, &r.keep, &r.targetOnly))
		got = append(got, r)
	}
	require.NoError(t, rows.Err())
	assert.Equal(t, []gotRow{
		{id: 1, keep: "it's kept"},
		{id: 2, keep: "also kept"},
	}, got, "only the shared columns must be copied, with target-only columns left NULL")
}
