package database

import (
	"database/sql"
	"path/filepath"
	"testing"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// TestMigrationsAddSavedContactViews covers 000109 (issue #3835): the table is
// created empty, stores one saved filter+sort combination per row, enforces
// the per-user case-insensitive unique name and the sort/order CHECK constraints, and the
// down migration drops exactly that table without touching user data.
func TestMigrationsAddSavedContactViews(t *testing.T) {
	dbPath := filepath.Join(t.TempDir(), "saved-views.db")
	db, err := sql.Open("sqlite", openDSN(dbPath))
	require.NoError(t, err)
	m, err := newMigrator(db)
	require.NoError(t, err)
	require.NoError(t, m.Steps(108), "everything before 000109")

	_, err = sqlDBExec(t, db, `INSERT INTO users (created_at, updated_at, username, password, email) VALUES (datetime('now'), datetime('now'), 'sv', 'x', 'sv@example.com')`)
	require.NoError(t, err)
	var userID int64
	require.NoError(t, db.QueryRow("SELECT id FROM users WHERE username = 'sv'").Scan(&userID))
	require.NoError(t, db.Close())

	require.NoError(t, MigrateUp(dbPath))
	db2, err := sql.Open("sqlite", openDSN(dbPath))
	require.NoError(t, err)

	insert := `INSERT INTO saved_contact_views
		(id, created_at, updated_at, user_id, name, search, circle, favorites, has_contact_info, include_archived, sort, sort_order)
		VALUES (?, datetime('now'), datetime('now'), ?, ?, ?, ?, ?, ?, ?, ?, ?)`
	_, err = db2.Exec(insert, "view-1", userID, "Family favorites", "ada", "Family", 1, 0, 1, "updated_at", "desc")
	require.NoError(t, err)

	// (user_id, name) is unique case-insensitively for the same user.
	_, err = db2.Exec(insert, "view-2", userID, "family FAVORITES", "", "", 0, 0, 0, "name", "asc")
	assert.Error(t, err, "duplicate name for the same user is rejected")
	// But the same name is fine for another user.
	_, err = db2.Exec(`INSERT INTO users (created_at, updated_at, username, password, email) VALUES (datetime('now'), datetime('now'), 'sv2', 'x', 'sv2@example.com')`)
	require.NoError(t, err)
	var otherID int64
	require.NoError(t, db2.QueryRow("SELECT id FROM users WHERE username = 'sv2'").Scan(&otherID))
	_, err = db2.Exec(insert, "view-3", otherID, "Family favorites", "", "", 0, 0, 0, "name", "asc")
	require.NoError(t, err, "per-user uniqueness allows the same name for another user")

	// sort and sort_order are CHECK-constrained.
	_, err = db2.Exec(insert, "view-bad-sort", userID, "Bad sort", "", "", 0, 0, 0, "created_at", "asc")
	assert.Error(t, err, "sort is CHECK-constrained to the web list's sort keys")
	_, err = db2.Exec(insert, "view-bad-order", userID, "Bad order", "", "", 0, 0, 0, "name", "sideways")
	assert.Error(t, err, "sort_order is CHECK-constrained to asc/desc")

	// The user FK cascades at the DB level too (manual DeleteUser sweep is still
	// asserted by the controller cascade coverage test).
	_, err = db2.Exec(`DELETE FROM users WHERE id = ?`, otherID)
	require.NoError(t, err)
	var gone int
	require.NoError(t, db2.QueryRow("SELECT COUNT(*) FROM saved_contact_views WHERE user_id = ?", otherID).Scan(&gone))
	assert.Zero(t, gone)
	require.NoError(t, db2.Close())

	require.NoError(t, MigrateDown(dbPath)) // 000109
	db3, err := sql.Open("sqlite", openDSN(dbPath))
	require.NoError(t, err)
	defer db3.Close()
	var tableCount int
	require.NoError(t, db3.QueryRow("SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name='saved_contact_views'").Scan(&tableCount))
	assert.Zero(t, tableCount, "the down migration drops saved_contact_views")
	var users int
	require.NoError(t, db3.QueryRow("SELECT COUNT(*) FROM users WHERE id = ?", userID).Scan(&users))
	assert.Equal(t, 1, users, "existing user data survives the rollback")

	require.NoError(t, MigrateUp(dbPath), "the migration re-applies after a rollback")
}

func sqlDBExec(t *testing.T, db *sql.DB, query string, args ...any) (sql.Result, error) {
	t.Helper()
	return db.Exec(query, args...)
}
