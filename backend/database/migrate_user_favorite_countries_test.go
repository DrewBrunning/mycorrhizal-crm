package database

import (
	"database/sql"
	"path/filepath"
	"testing"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// TestMigrationUserFavoriteCountries covers 000097 (issue #3206): the
// per-account favourite-countries list. Existing users must come through with
// every column intact and the new column NULL (never chosen, served as an empty
// list), a JSON list must be storable, and down must drop only the column while
// keeping the user rows.
func TestMigrationUserFavoriteCountries(t *testing.T) {
	t.Parallel()
	dbPath := filepath.Join(t.TempDir(), "user-favorite-countries.db")
	sqlDB, err := sql.Open("sqlite", openDSN(dbPath))
	require.NoError(t, err)
	defer sqlDB.Close()

	m, err := newMigrator(sqlDB)
	require.NoError(t, err)
	require.NoError(t, m.Migrate(96))

	const stamp = "2020-01-02 03:04:05"
	_, err = sqlDB.Exec(`INSERT INTO users (id, created_at, updated_at, username, password, email, language, enabled_contact_fields)
		VALUES (1, ?, ?, 'old', 'hash', 'old@example.com', 'de', '["emails"]'),
		       (2, ?, ?, 'other', 'hash2', 'other@example.com', 'en', NULL)`, stamp, stamp, stamp, stamp)
	require.NoError(t, err)

	hasColumn := func() bool {
		t.Helper()
		rows, err := sqlDB.Query("PRAGMA table_info(users)")
		require.NoError(t, err)
		defer rows.Close()
		for rows.Next() {
			var cid, notnull, pk int
			var name, typ string
			var dflt any
			require.NoError(t, rows.Scan(&cid, &name, &typ, &notnull, &dflt, &pk))
			if name == "favorite_countries" {
				return true
			}
		}
		require.NoError(t, rows.Err())
		return false
	}
	require.False(t, hasColumn())

	require.NoError(t, m.Migrate(97))
	require.True(t, hasColumn())

	var username, password, language string
	var enabled, favs sql.NullString
	require.NoError(t, sqlDB.QueryRow("SELECT username, password, language, enabled_contact_fields, favorite_countries FROM users WHERE id = 1").
		Scan(&username, &password, &language, &enabled, &favs))
	assert.Equal(t, "old", username)
	assert.Equal(t, "hash", password)
	assert.Equal(t, "de", language, "existing columns are untouched")
	assert.Equal(t, `["emails"]`, enabled.String)
	assert.False(t, favs.Valid, "existing users start NULL: never chosen, no behaviour change")

	_, err = sqlDB.Exec(`UPDATE users SET favorite_countries = '["JP","US"]' WHERE id = 1`)
	require.NoError(t, err)
	var other sql.NullString
	require.NoError(t, sqlDB.QueryRow("SELECT favorite_countries FROM users WHERE id = 2").Scan(&other))
	assert.False(t, other.Valid, "another account's row is unaffected")

	require.NoError(t, m.Migrate(96))
	require.False(t, hasColumn())
	var n int
	require.NoError(t, sqlDB.QueryRow("SELECT COUNT(*) FROM users").Scan(&n))
	assert.Equal(t, 2, n, "down drops only the column")
	require.NoError(t, sqlDB.QueryRow("SELECT language FROM users WHERE id = 1").Scan(&language))
	assert.Equal(t, "de", language)
}
