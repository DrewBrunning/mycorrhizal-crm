package database

import (
	"database/sql"
	"fmt"
	"path/filepath"
	"testing"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// TestMigrationsAddSavedContactViews covers 000109 (issue #3835): the table is
// created empty without touching existing rows, names are unique per user among
// live rows only, circle_id is not a foreign key, sort/order are
// CHECK-constrained, and down/up round-trips.
func TestMigrationsAddSavedContactViews(t *testing.T) {
	dbPath := filepath.Join(t.TempDir(), "saved-views.db")
	db, err := sql.Open("sqlite", openDSN(dbPath))
	require.NoError(t, err)
	m, err := newMigrator(db)
	require.NoError(t, err)
	require.NoError(t, m.Steps(108), "everything before 000109")

	for _, stmt := range []string{
		`INSERT INTO users (id, created_at, updated_at, username, password, email) VALUES (1, datetime('now'), datetime('now'), 'sv', 'x', 'sv@example.com')`,
		`INSERT INTO users (id, created_at, updated_at, username, password, email) VALUES (2, datetime('now'), datetime('now'), 'sv2', 'x', 'sv2@example.com')`,
		`INSERT INTO contacts (created_at, updated_at, user_id, firstname, vcard_uid) VALUES (datetime('now'), datetime('now'), 1, 'Ada', 'uid-ada')`,
		`INSERT INTO circles (id, created_at, updated_at, user_id, name) VALUES ('circle-1', datetime('now'), datetime('now'), 1, 'Family')`,
	} {
		_, err = db.Exec(stmt)
		require.NoError(t, err, stmt)
	}
	before := dumpExistingRows(t, db)
	require.NoError(t, db.Close())

	require.NoError(t, MigrateUp(dbPath))
	db2, err := sql.Open("sqlite", openDSN(dbPath))
	require.NoError(t, err)
	assert.Equal(t, before, dumpExistingRows(t, db2), "existing rows are unchanged")

	insert := `INSERT INTO saved_contact_views
		(id, created_at, updated_at, user_id, name, search, circle_id, favorites, has_contact_info, include_archived, sort, sort_order)
		VALUES (?, datetime('now'), datetime('now'), ?, ?, ?, ?, ?, ?, ?, ?, ?)`
	_, err = db2.Exec(insert, "view-1", 1, "Family favorites", "ada", "circle-1", 1, 0, 1, "updated_at", "desc")
	require.NoError(t, err)

	_, err = db2.Exec(insert, "view-2", 1, "family FAVORITES", "", nil, 0, 0, 0, "name", "asc")
	assert.Error(t, err, "duplicate live name for the same user is rejected")
	_, err = db2.Exec(insert, "view-3", 2, "Family favorites", "", nil, 0, 0, 0, "name", "asc")
	require.NoError(t, err, "another user may use the same name")

	_, err = db2.Exec(`UPDATE saved_contact_views SET deleted_at = datetime('now') WHERE id = 'view-1'`)
	require.NoError(t, err)
	_, err = db2.Exec(insert, "view-4", 1, "Family Favorites", "", "circle-1", 0, 0, 0, "name", "asc")
	require.NoError(t, err, "a soft-deleted name can be reused")

	// circle_id has no foreign key: circles are hard-deleted and the view stays.
	_, err = db2.Exec(`DELETE FROM circles WHERE id = 'circle-1'`)
	require.NoError(t, err)
	var circleID string
	require.NoError(t, db2.QueryRow("SELECT circle_id FROM saved_contact_views WHERE id = 'view-4'").Scan(&circleID))
	assert.Equal(t, "circle-1", circleID)

	_, err = db2.Exec(insert, "view-bad-sort", 1, "Bad sort", "", nil, 0, 0, 0, "created_at", "asc")
	assert.Error(t, err, "sort is CHECK-constrained to the web list's sort keys")
	_, err = db2.Exec(insert, "view-bad-order", 1, "Bad order", "", nil, 0, 0, 0, "name", "sideways")
	assert.Error(t, err, "sort_order is CHECK-constrained to asc/desc")

	_, err = db2.Exec(`DELETE FROM users WHERE id = 2`)
	require.NoError(t, err)
	var gone int
	require.NoError(t, db2.QueryRow("SELECT COUNT(*) FROM saved_contact_views WHERE user_id = 2").Scan(&gone))
	assert.Zero(t, gone)
	afterInserts := dumpExistingRows(t, db2)
	require.NoError(t, db2.Close())

	require.NoError(t, MigrateDown(dbPath)) // 000111_session_device_grant
	require.NoError(t, MigrateDown(dbPath)) // 000110_self_contact_initialized
	require.NoError(t, MigrateDown(dbPath)) // 000109
	db3, err := sql.Open("sqlite", openDSN(dbPath))
	require.NoError(t, err)
	defer db3.Close()
	var tableCount int
	require.NoError(t, db3.QueryRow("SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name='saved_contact_views'").Scan(&tableCount))
	assert.Zero(t, tableCount, "the down migration drops saved_contact_views")
	assert.Equal(t, afterInserts, dumpExistingRows(t, db3), "existing data survives the rollback")

	require.NoError(t, MigrateUp(dbPath), "the migration re-applies after a rollback")
}

func dumpExistingRows(t *testing.T, db *sql.DB) []string {
	t.Helper()
	var out []string
	for _, query := range []string{
		"SELECT id || '|' || username || '|' || email FROM users ORDER BY id",
		"SELECT id || '|' || user_id || '|' || firstname || '|' || vcard_uid || '|' || updated_at FROM contacts ORDER BY id",
		"SELECT id || '|' || user_id || '|' || name || '|' || updated_at FROM circles ORDER BY id",
	} {
		rows, err := db.Query(query)
		require.NoError(t, err, query)
		for rows.Next() {
			var row string
			require.NoError(t, rows.Scan(&row))
			out = append(out, fmt.Sprintf("%.12s:%s", query, row))
		}
		require.NoError(t, rows.Err())
		require.NoError(t, rows.Close())
	}
	return out
}
