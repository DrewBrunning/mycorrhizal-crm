package database

import (
	"database/sql"
	"path/filepath"
	"testing"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// TestMigrationCustomFieldSearchFTS covers 000100 (issue #3158): existing
// custom-field values are backfilled into field_values_fts with the
// sensitivity rules (normal and private indexed, secret and retired not),
// every base row is untouched, and the triggers keep the index in step.
func TestMigrationCustomFieldSearchFTS(t *testing.T) {
	t.Parallel()
	sqlDB, err := sql.Open("sqlite", openDSN(filepath.Join(t.TempDir(), "cfsearch.db")))
	require.NoError(t, err)
	defer sqlDB.Close()
	m, err := newMigrator(sqlDB)
	require.NoError(t, err)
	require.NoError(t, m.Migrate(99))

	exec := func(q string, args ...any) {
		_, err := sqlDB.Exec(q, args...)
		require.NoError(t, err, q)
	}
	exec("INSERT INTO users (created_at, updated_at, username, password, email) VALUES (datetime('now'), datetime('now'), 'cf', 'x', 'cf@example.com')")
	var uid int64
	require.NoError(t, sqlDB.QueryRow("SELECT id FROM users WHERE username = 'cf'").Scan(&uid))
	def := func(id, key, typ, sens string, retired any) {
		exec(`INSERT INTO field_definitions (id, user_id, label, key, target, type, projection, sensitivity, position, group_label, retired_at, constraints)
			VALUES (?, ?, ?, ?, 'contact', ?, 'internal-only', ?, 0, '', ?, '{}')`, id, uid, "L"+key, key, typ, sens, retired)
	}
	def("d-normal", "school", "string", "normal", nil)
	def("d-private", "diet", "string", "private", nil)
	def("d-secret", "pin", "string", "secret", nil)
	def("d-retired", "old", "string", "normal", "2026-01-01 00:00:00")
	def("d-date", "met", "date", "normal", nil)
	def("d-multi", "langs", "string", "normal", nil)
	val := func(d, e, v string) {
		exec("INSERT INTO field_values (created_at, updated_at, field_definition_id, user_id, entity_id, value) VALUES (datetime('now'), datetime('now'), ?, ?, ?, ?)", d, uid, e, v)
	}
	val("d-normal", "e1", `"Narwhalton"`)
	val("d-private", "e1", `"quokkacodeword"`)
	val("d-secret", "e1", `"zebracodeword"`)
	val("d-retired", "e1", `"retiredword"`)
	val("d-date", "e2", `"2024-03-05"`)
	val("d-multi", "e2", `["Swahili","Quechua"]`)
	val("d-normal", "e3", `not json`)

	var before int
	require.NoError(t, sqlDB.QueryRow("SELECT COUNT(*) FROM field_values").Scan(&before))
	require.NoError(t, m.Steps(1)) // 000100

	match := func(q string) []string {
		rows, err := sqlDB.Query("SELECT entity_id FROM field_values_fts WHERE field_values_fts MATCH ? ORDER BY entity_id", q)
		require.NoError(t, err)
		defer rows.Close()
		var out []string
		for rows.Next() {
			var s string
			require.NoError(t, rows.Scan(&s))
			out = append(out, s)
		}
		return out
	}
	assert.Equal(t, []string{"e1"}, match("narwhalton"))
	assert.Equal(t, []string{"e1"}, match("quokkacodeword"), "private is indexed (label-only at query time)")
	assert.Empty(t, match("zebracodeword"), "secret is never indexed")
	assert.Empty(t, match("retiredword"), "retired is not indexed")
	assert.Equal(t, []string{"e2"}, match("march 5 2024"))
	assert.Equal(t, []string{"e2"}, match("quechua"))

	var after int
	require.NoError(t, sqlDB.QueryRow("SELECT COUNT(*) FROM field_values").Scan(&after))
	assert.Equal(t, before, after, "no base row is rewritten")

	// Triggers: retire removes, restore re-adds, sensitivity->secret removes, delete cascades.
	exec("UPDATE field_definitions SET retired_at = datetime('now') WHERE id = 'd-normal'")
	assert.Empty(t, match("narwhalton"))
	exec("UPDATE field_definitions SET retired_at = NULL WHERE id = 'd-normal'")
	assert.Equal(t, []string{"e1"}, match("narwhalton"))
	exec("UPDATE field_definitions SET sensitivity = 'secret' WHERE id = 'd-normal'")
	assert.Empty(t, match("narwhalton"))
	exec("DELETE FROM field_definitions WHERE id = 'd-private'")
	assert.Empty(t, match("quokkacodeword"))

	// Down migration drops only derived objects.
	require.NoError(t, m.Steps(-1))
	var n int
	require.NoError(t, sqlDB.QueryRow("SELECT COUNT(*) FROM field_definitions").Scan(&n))
	assert.Equal(t, 5, n)
}
