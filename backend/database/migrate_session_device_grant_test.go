package database

import (
	"database/sql"
	"path/filepath"
	"testing"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// Issue #4021 (TC8): upgrading adds sessions.device_grant_id. Every existing
// session and grant is kept unchanged and the new column is NULL.
func TestMigrationAddsSessionDeviceGrant(t *testing.T) {
	t.Parallel()
	const version = 111
	sqlDB, err := sql.Open("sqlite", openDSN(filepath.Join(t.TempDir(), "session-device-grant.db")))
	require.NoError(t, err)
	defer sqlDB.Close()
	m, err := newMigrator(sqlDB)
	require.NoError(t, err)
	require.NoError(t, m.Migrate(version-1))

	const stamp = "2020-01-02 03:04:05"
	_, err = sqlDB.Exec(`INSERT INTO users (id, username, password, email) VALUES (1, 'a', 'x', 'a@example.com')`)
	require.NoError(t, err)
	for _, g := range []struct {
		id      int
		revoked any
		deleted any
	}{{1, nil, nil}, {2, stamp, nil}, {3, nil, stamp}} {
		_, err = sqlDB.Exec(`INSERT INTO device_grants (id, created_at, updated_at, deleted_at, user_id, token_hash, label, revoked_at)
			VALUES (?, ?, ?, ?, 1, 'hash-' || ?, 'phone', ?)`, g.id, stamp, stamp, g.deleted, g.id, g.revoked)
		require.NoError(t, err)
	}
	for _, s := range []struct {
		id      string
		revoked any
	}{{"live", nil}, {"ended", stamp}} {
		_, err = sqlDB.Exec(`INSERT INTO sessions (id, user_id, created_at, last_seen_at, expires_at, revoked_at, user_agent, ip)
			VALUES (?, 1, ?, ?, ?, ?, 'ua', '10.0.0.1')`, s.id, stamp, stamp, stamp, s.revoked)
		require.NoError(t, err)
	}
	sessionsBefore, grantsBefore := tableRows(t, sqlDB, "sessions"), tableRows(t, sqlDB, "device_grants")
	require.Len(t, sessionsBefore, 2)
	require.Len(t, grantsBefore, 3)

	assertUpgraded := func() {
		t.Helper()
		after := tableRows(t, sqlDB, "sessions")
		for _, row := range after {
			value, ok := row["device_grant_id"]
			require.True(t, ok, "sessions.device_grant_id exists")
			assert.Nil(t, value)
			delete(row, "device_grant_id")
		}
		assert.Equal(t, sessionsBefore, after)
		assert.Equal(t, grantsBefore, tableRows(t, sqlDB, "device_grants"))
	}

	require.NoError(t, m.Migrate(version))
	assertUpgraded()

	require.NoError(t, m.Migrate(version-1))
	assert.Equal(t, sessionsBefore, tableRows(t, sqlDB, "sessions"), "down drops only the column")
	assert.Equal(t, grantsBefore, tableRows(t, sqlDB, "device_grants"))

	require.NoError(t, m.Migrate(version), "a rolled-back database upgrades again")
	assertUpgraded()
}
