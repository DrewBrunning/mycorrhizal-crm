package database

import (
	"database/sql"
	"io/fs"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"testing"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// selfContactInitializedMigration finds the migration that adds
// users.self_contact_initialized. Looked up rather than hard-coded: the number
// is whichever is free when the implementation lands.
func selfContactInitializedMigration(t *testing.T) uint {
	t.Helper()
	files, err := fs.Glob(migrationsFS, "migrations/*.up.sql")
	require.NoError(t, err)
	adds := regexp.MustCompile(`(?i)ALTER\s+TABLE\s+users\s+ADD\s+(COLUMN\s+)?self_contact_initialized\b`)
	var found []uint
	for _, f := range files {
		body, err := fs.ReadFile(migrationsFS, f)
		require.NoError(t, err)
		if adds.Match(body) {
			prefix, _, _ := strings.Cut(filepath.Base(f), "_")
			v, err := strconv.ParseUint(prefix, 10, 32)
			require.NoError(t, err)
			found = append(found, uint(v))
		}
	}
	require.Len(t, found, 1, "exactly one migration adds users.self_contact_initialized")
	return found[0]
}

// tableRows reads every row of a table, in id order, as column -> value.
func tableRows(t *testing.T, db *sql.DB, table string) []map[string]any {
	t.Helper()
	rows, err := db.Query("SELECT * FROM " + table + " ORDER BY id")
	require.NoError(t, err)
	defer rows.Close()
	cols, err := rows.Columns()
	require.NoError(t, err)
	var out []map[string]any
	for rows.Next() {
		vals, ptrs := make([]any, len(cols)), make([]any, len(cols))
		for i := range vals {
			ptrs[i] = &vals[i]
		}
		require.NoError(t, rows.Scan(ptrs...))
		row := map[string]any{}
		for i, c := range cols {
			row[c] = vals[i]
		}
		out = append(out, row)
	}
	require.NoError(t, rows.Err())
	return out
}

// Issue #3987 (TC9): the flag is true exactly for accounts that have a self
// contact at upgrade time. Nothing else moves, in either direction.
func TestMigrationAddsSelfContactInitialized(t *testing.T) {
	t.Parallel()
	version := selfContactInitializedMigration(t)
	sqlDB, err := sql.Open("sqlite", openDSN(filepath.Join(t.TempDir(), "self-contact-initialized.db")))
	require.NoError(t, err)
	defer sqlDB.Close()
	m, err := newMigrator(sqlDB)
	require.NoError(t, err)
	require.NoError(t, m.Migrate(version-1))

	const stamp = "2020-01-02 03:04:05"
	users := []struct {
		id      int
		pointer any
		deleted any
		want    bool
	}{
		{1, "uid-alice", nil, true},
		{2, nil, nil, false},
		{3, "uid-trashed", nil, true}, // points at a contact that is in the trash
		{4, "uid-dora", stamp, true},  // soft-deleted account
	}
	for _, u := range users {
		name := "user" + strconv.Itoa(u.id)
		_, err = sqlDB.Exec(`INSERT INTO users (id, created_at, updated_at, deleted_at, username, password, email, self_contact_vcard_uid)
			VALUES (?, ?, ?, ?, ?, 'x', ?, ?)`, u.id, stamp, stamp, u.deleted, name, name+"@example.com", u.pointer)
		require.NoError(t, err)
	}
	for _, c := range []struct {
		id, user int
		uid      string
		deleted  any
	}{
		{1, 1, "uid-alice", nil},
		{2, 1, "uid-friend", nil},
		{3, 2, "uid-user2", nil}, // may be a leftover of an earlier clear: not adopted, not removed
		{4, 3, "uid-trashed", stamp},
		{5, 4, "uid-dora", nil},
	} {
		_, err = sqlDB.Exec(`INSERT INTO contacts (id, created_at, updated_at, deleted_at, user_id, firstname, vcard_uid)
			VALUES (?, ?, ?, ?, ?, 'C', ?)`, c.id, stamp, stamp, c.deleted, c.user, c.uid)
		require.NoError(t, err)
	}
	usersBefore, contactsBefore := tableRows(t, sqlDB, "users"), tableRows(t, sqlDB, "contacts")
	require.Len(t, usersBefore, 4)
	require.Len(t, contactsBefore, 5)

	assertUpgraded := func() {
		t.Helper()
		for _, u := range users {
			var flag bool
			require.NoError(t, sqlDB.QueryRow("SELECT self_contact_initialized FROM users WHERE id = ?", u.id).Scan(&flag))
			assert.Equal(t, u.want, flag, "user %d", u.id)
		}
		after := tableRows(t, sqlDB, "users")
		for _, row := range after {
			delete(row, "self_contact_initialized")
		}
		assert.Equal(t, usersBefore, after, "every other user column is unchanged")
		assert.Equal(t, contactsBefore, tableRows(t, sqlDB, "contacts"), "no contact is created, changed or removed")
	}

	require.NoError(t, m.Migrate(version))
	assertUpgraded()

	// New rows start uninitialized, and the column is NOT NULL.
	_, err = sqlDB.Exec("INSERT INTO users (id, username, password, email) VALUES (9, 'n', 'x', 'n@example.com')")
	require.NoError(t, err)
	var flag bool
	require.NoError(t, sqlDB.QueryRow("SELECT self_contact_initialized FROM users WHERE id = 9").Scan(&flag))
	assert.False(t, flag)
	_, err = sqlDB.Exec("UPDATE users SET self_contact_initialized = NULL WHERE id = 9")
	require.ErrorContains(t, err, "NOT NULL")
	_, err = sqlDB.Exec("DELETE FROM users WHERE id = 9")
	require.NoError(t, err)

	require.NoError(t, m.Migrate(version-1))
	assert.Equal(t, usersBefore, tableRows(t, sqlDB, "users"), "down drops only the column and keeps the pointers")
	assert.Equal(t, contactsBefore, tableRows(t, sqlDB, "contacts"))

	require.NoError(t, m.Migrate(version), "a rolled-back database upgrades again")
	assertUpgraded()
}
