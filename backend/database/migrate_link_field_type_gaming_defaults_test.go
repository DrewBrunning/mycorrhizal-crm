package database

import (
	"database/sql"
	"fmt"
	"io/fs"
	"path/filepath"
	"testing"

	"mycorrhizal/middleware"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// Issue #3881: migration 000108 adds Steam, Xbox, PlayStation and Nintendo
// Switch to every user who already has link field types, without resurrecting
// a name the user already created (any case) or deliberately soft-deleted.
const (
	preGamingLinkFieldTypesMigration  = uint(107)
	gamingLinkFieldTypesMigration     = uint(108)
	gamingLinkFieldTypesMigrationFile = "migrations/000108_link_field_type_gaming_defaults.up.sql"
)

var oldLinkFieldTypeDefaults = []string{
	"Signal", "Messenger", "WhatsApp", "Telegram", "Discord", "Wire", "Session",
	"Line", "Element", "GroupMe", "Slack", "X/Twitter", "BlueSky", "Instagram",
	"Threads", "TikTok", "Reddit", "Spotify", "Twitch",
}

type linkFieldTypeMigrationRow struct {
	ID        string
	Name      string
	Protocol  string
	Category  string
	Icon      string
	IsDefault int
	Position  int
	CreatedAt string
	UpdatedAt string
	DeletedAt sql.NullString
}

func openGamingLinkTypeDB(t *testing.T, dbPath string) *sql.DB {
	t.Helper()
	sqlDB, err := sql.Open("sqlite", openDSN(dbPath))
	require.NoError(t, err)
	return sqlDB
}

func insertGamingLinkTypeUser(t *testing.T, sqlDB *sql.DB, username string) int64 {
	t.Helper()
	res, err := sqlDB.Exec(
		`INSERT INTO users (created_at, updated_at, username, password, email)
		 VALUES (datetime('now'), datetime('now'), ?, 'x', ?)`,
		username, username+"@example.com",
	)
	require.NoError(t, err)
	id, err := res.LastInsertId()
	require.NoError(t, err)
	return id
}

func insertGamingLinkTypeRow(t *testing.T, sqlDB *sql.DB, userID int64, id, name, protocol, category, icon string, isDefault bool, position int, deletedAt any) {
	t.Helper()
	_, err := sqlDB.Exec(
		`INSERT INTO link_field_types
		  (id, created_at, updated_at, deleted_at, user_id, name, protocol, category, icon, is_default, position)
		 VALUES (?, '2026-01-01 00:00:00', '2026-01-01 00:00:00', ?, ?, ?, ?, ?, ?, ?, ?)`,
		id, deletedAt, userID, name, protocol, category, icon, isDefault, position,
	)
	require.NoError(t, err)
}

func seedOldLinkFieldTypeDefaults(t *testing.T, sqlDB *sql.DB, userID int64, positions []int) {
	t.Helper()
	require.Len(t, positions, len(oldLinkFieldTypeDefaults))
	for i, name := range oldLinkFieldTypeDefaults {
		category := "messaging"
		if i >= 11 {
			category = "social"
		}
		insertGamingLinkTypeRow(t, sqlDB, userID,
			fmt.Sprintf("old-default-%d", i), name, "https://example.com/{value}", category, "mdiChatOutline", true, positions[i], nil)
	}
}

func queryGamingLinkTypeRows(t *testing.T, sqlDB *sql.DB, userID int64, orderBy string) []linkFieldTypeMigrationRow {
	t.Helper()
	rows, err := sqlDB.Query(`
		SELECT id, name, protocol, category, icon, is_default, position,
		       CAST(created_at AS TEXT), CAST(updated_at AS TEXT), deleted_at
		FROM link_field_types
		WHERE user_id = ?
		ORDER BY `+orderBy, userID)
	require.NoError(t, err)
	defer rows.Close()
	var out []linkFieldTypeMigrationRow
	for rows.Next() {
		var r linkFieldTypeMigrationRow
		require.NoError(t, rows.Scan(&r.ID, &r.Name, &r.Protocol, &r.Category, &r.Icon, &r.IsDefault, &r.Position, &r.CreatedAt, &r.UpdatedAt, &r.DeletedAt))
		out = append(out, r)
	}
	require.NoError(t, rows.Err())
	return out
}

func findGamingLinkTypeRow(t *testing.T, rows []linkFieldTypeMigrationRow, name string) (linkFieldTypeMigrationRow, bool) {
	t.Helper()
	for _, r := range rows {
		if r.Name == name {
			return r, true
		}
	}
	return linkFieldTypeMigrationRow{}, false
}

func assertGamingDefaultRow(t *testing.T, row linkFieldTypeMigrationRow, name, protocol, icon string, position int) {
	t.Helper()
	assert.Equal(t, name, row.Name)
	assert.Equal(t, protocol, row.Protocol, name)
	assert.Equal(t, "social", row.Category, name)
	assert.Equal(t, icon, row.Icon, name)
	assert.Equal(t, 1, row.IsDefault, name)
	assert.Equal(t, position, row.Position, name)
	assert.False(t, row.DeletedAt.Valid, name)
	assert.NotEmpty(t, row.CreatedAt, name)
	assert.Equal(t, row.CreatedAt, row.UpdatedAt, "insertion timestamps must match", name)
	assert.Truef(t, middleware.ValidateVar(row.ID, "uuid4"),
		"inserted id %q must satisfy the uuid4 path-id validation", row.ID)
}

func TestMigrationLinkFieldTypeGamingDefaults_ExistingOldDefaultsBecome23(t *testing.T) {
	t.Parallel()
	dbPath := filepath.Join(t.TempDir(), "gaming-defaults-old19.db")
	require.NoError(t, MigrateUpTo(dbPath, preGamingLinkFieldTypesMigration))

	sqlDB := openGamingLinkTypeDB(t, dbPath)
	userID := insertGamingLinkTypeUser(t, sqlDB, "gaming-old19")
	positions := make([]int, len(oldLinkFieldTypeDefaults))
	for i := range positions {
		positions[i] = i
	}
	seedOldLinkFieldTypeDefaults(t, sqlDB, userID, positions)
	require.NoError(t, sqlDB.Close())

	require.NoError(t, MigrateUp(dbPath))
	latest, err := LatestMigrationVersion()
	require.NoError(t, err)
	require.GreaterOrEqual(t, latest, gamingLinkFieldTypesMigration)

	sqlDB = openGamingLinkTypeDB(t, dbPath)
	defer sqlDB.Close()
	rows := queryGamingLinkTypeRows(t, sqlDB, userID, "position")
	require.Len(t, rows, 23)
	want := []struct {
		name, protocol, icon string
		position             int
	}{
		{"Steam", "https://steamcommunity.com/id/{value}", "mdiSteam", 19},
		{"Xbox", "https://account.xbox.com/en-us/profile?gamertag={value}", "mdiMicrosoftXbox", 20},
		{"PlayStation", "", "mdiSonyPlaystation", 21},
		{"Nintendo Switch", "", "mdiNintendoSwitch", 22},
	}
	for i, w := range want {
		assertGamingDefaultRow(t, rows[19+i], w.name, w.protocol, w.icon, w.position)
	}
	for i, old := range rows[:19] {
		assert.Equal(t, oldLinkFieldTypeDefaults[i], old.Name)
		assert.Equal(t, fmt.Sprintf("old-default-%d", i), old.ID)
		assert.Equal(t, i, old.Position)
	}
}

func TestMigrationLinkFieldTypeGamingDefaults_PositionsFollowUsersMax(t *testing.T) {
	t.Parallel()
	dbPath := filepath.Join(t.TempDir(), "gaming-defaults-max.db")
	require.NoError(t, MigrateUpTo(dbPath, preGamingLinkFieldTypesMigration))

	sqlDB := openGamingLinkTypeDB(t, dbPath)
	userID := insertGamingLinkTypeUser(t, sqlDB, "gaming-max")
	insertGamingLinkTypeRow(t, sqlDB, userID, "custom-low", "Custom Low", "", "other", "mdiChatOutline", false, 5, nil)
	insertGamingLinkTypeRow(t, sqlDB, userID, "custom-high", "Custom High", "", "other", "mdiChatOutline", false, 50, nil)
	require.NoError(t, sqlDB.Close())

	require.NoError(t, MigrateUp(dbPath))
	sqlDB = openGamingLinkTypeDB(t, dbPath)
	defer sqlDB.Close()
	rows := queryGamingLinkTypeRows(t, sqlDB, userID, "position")
	require.Len(t, rows, 6)
	for i, w := range []struct {
		name, protocol, icon string
	}{
		{"Steam", "https://steamcommunity.com/id/{value}", "mdiSteam"},
		{"Xbox", "https://account.xbox.com/en-us/profile?gamertag={value}", "mdiMicrosoftXbox"},
		{"PlayStation", "", "mdiSonyPlaystation"},
		{"Nintendo Switch", "", "mdiNintendoSwitch"},
	} {
		assertGamingDefaultRow(t, rows[2+i], w.name, w.protocol, w.icon, 51+i)
	}
}

func TestMigrationLinkFieldTypeGamingDefaults_SkipsExistingNameCaseInsensitively(t *testing.T) {
	t.Parallel()
	for _, existingName := range []string{"steam", "Steam", "STEAM"} {
		t.Run(existingName, func(t *testing.T) {
			t.Parallel()
			dbPath := filepath.Join(t.TempDir(), "gaming-defaults-existing-steam.db")
			require.NoError(t, MigrateUpTo(dbPath, preGamingLinkFieldTypesMigration))

			sqlDB := openGamingLinkTypeDB(t, dbPath)
			userID := insertGamingLinkTypeUser(t, sqlDB, "gaming-steam-"+existingName)
			insertGamingLinkTypeRow(t, sqlDB, userID, "user-steam", existingName, "https://my.custom/steam/{value}", "social", "mdiAccount", false, 7, nil)
			require.NoError(t, sqlDB.Close())

			require.NoError(t, MigrateUp(dbPath))
			sqlDB = openGamingLinkTypeDB(t, dbPath)
			defer sqlDB.Close()
			rows := queryGamingLinkTypeRows(t, sqlDB, userID, "position")
			require.Len(t, rows, 4)

			assert.Equal(t, "user-steam", rows[0].ID)
			assert.Equal(t, existingName, rows[0].Name)
			assert.Equal(t, "https://my.custom/steam/{value}", rows[0].Protocol)
			assert.Equal(t, 0, rows[0].IsDefault)
			assert.Equal(t, 7, rows[0].Position)
			assertGamingDefaultRow(t, rows[1], "Xbox", "https://account.xbox.com/en-us/profile?gamertag={value}", "mdiMicrosoftXbox", 8)
			assertGamingDefaultRow(t, rows[2], "PlayStation", "", "mdiSonyPlaystation", 9)
			assertGamingDefaultRow(t, rows[3], "Nintendo Switch", "", "mdiNintendoSwitch", 10)
		})
	}
}

func TestMigrationLinkFieldTypeGamingDefaults_SkipsSoftDeletedName(t *testing.T) {
	t.Parallel()
	dbPath := filepath.Join(t.TempDir(), "gaming-defaults-deleted-xbox.db")
	require.NoError(t, MigrateUpTo(dbPath, preGamingLinkFieldTypesMigration))

	sqlDB := openGamingLinkTypeDB(t, dbPath)
	userID := insertGamingLinkTypeUser(t, sqlDB, "gaming-deleted-xbox")
	insertGamingLinkTypeRow(t, sqlDB, userID, "live-signal", "Signal", "https://signal.me/#p/{value}", "messaging", "mdiMessageLock", true, 5, nil)
	insertGamingLinkTypeRow(t, sqlDB, userID, "deleted-xbox", "xbox", "https://deleted/xbox/{value}", "social", "mdiMicrosoftXbox", true, 99, "2026-02-01 00:00:00")
	require.NoError(t, sqlDB.Close())

	require.NoError(t, MigrateUp(dbPath))
	sqlDB = openGamingLinkTypeDB(t, dbPath)
	defer sqlDB.Close()
	rows := queryGamingLinkTypeRows(t, sqlDB, userID, "position")
	require.Len(t, rows, 5)

	var liveNames []string
	var xboxRows int
	for _, r := range rows {
		if !r.DeletedAt.Valid {
			liveNames = append(liveNames, r.Name)
		}
		if r.Name == "xbox" {
			xboxRows++
			assert.Equal(t, "deleted-xbox", r.ID)
			assert.Equal(t, "https://deleted/xbox/{value}", r.Protocol)
			assert.True(t, r.DeletedAt.Valid)
		}
	}
	assert.Equal(t, 1, xboxRows, "the soft-deleted xbox row must be the only xbox row")
	assert.Equal(t, []string{"Signal", "Steam", "PlayStation", "Nintendo Switch"}, liveNames)
	assertGamingDefaultRow(t, rows[2], "Steam", "https://steamcommunity.com/id/{value}", "mdiSteam", 100)
	assertGamingDefaultRow(t, rows[3], "PlayStation", "", "mdiSonyPlaystation", 101)
	assertGamingDefaultRow(t, rows[4], "Nintendo Switch", "", "mdiNintendoSwitch", 102)
}

func TestMigrationLinkFieldTypeGamingDefaults_SoftDeletedRowAloneTriggersMigration(t *testing.T) {
	t.Parallel()
	dbPath := filepath.Join(t.TempDir(), "gaming-defaults-only-deleted.db")
	require.NoError(t, MigrateUpTo(dbPath, preGamingLinkFieldTypesMigration))

	sqlDB := openGamingLinkTypeDB(t, dbPath)
	userID := insertGamingLinkTypeUser(t, sqlDB, "gaming-only-deleted")
	insertGamingLinkTypeRow(t, sqlDB, userID, "deleted-custom", "Old Custom", "https://old.example/{value}", "other", "mdiChatOutline", false, 12, "2026-02-01 00:00:00")
	require.NoError(t, sqlDB.Close())

	require.NoError(t, MigrateUp(dbPath))
	sqlDB = openGamingLinkTypeDB(t, dbPath)
	defer sqlDB.Close()
	rows := queryGamingLinkTypeRows(t, sqlDB, userID, "position")
	require.Len(t, rows, 5, "a soft-deleted row still means the user is an existing link-field-type owner")
	var live []string
	for _, r := range rows {
		if !r.DeletedAt.Valid {
			live = append(live, r.Name)
		}
	}
	assert.Equal(t, []string{"Steam", "Xbox", "PlayStation", "Nintendo Switch"}, live)
	assertGamingDefaultRow(t, rows[1], "Steam", "https://steamcommunity.com/id/{value}", "mdiSteam", 13)
	assertGamingDefaultRow(t, rows[4], "Nintendo Switch", "", "mdiNintendoSwitch", 16)
}

func TestMigrationLinkFieldTypeGamingDefaults_ZeroRowsUntouched(t *testing.T) {
	t.Parallel()
	dbPath := filepath.Join(t.TempDir(), "gaming-defaults-zero.db")
	require.NoError(t, MigrateUpTo(dbPath, preGamingLinkFieldTypesMigration))

	sqlDB := openGamingLinkTypeDB(t, dbPath)
	userID := insertGamingLinkTypeUser(t, sqlDB, "gaming-zero")
	require.NoError(t, sqlDB.Close())

	require.NoError(t, MigrateUp(dbPath))
	sqlDB = openGamingLinkTypeDB(t, dbPath)
	defer sqlDB.Close()
	assert.Empty(t, queryGamingLinkTypeRows(t, sqlDB, userID, "position"),
		"a user with zero rows is seeded lazily by the first list call, not by the migration")
}

func TestMigrationLinkFieldTypeGamingDefaults_RerunIsIdempotent(t *testing.T) {
	t.Parallel()
	dbPath := filepath.Join(t.TempDir(), "gaming-defaults-rerun.db")
	require.NoError(t, MigrateUpTo(dbPath, preGamingLinkFieldTypesMigration))

	sqlDB := openGamingLinkTypeDB(t, dbPath)
	userID := insertGamingLinkTypeUser(t, sqlDB, "gaming-rerun")
	positions := make([]int, len(oldLinkFieldTypeDefaults))
	for i := range positions {
		positions[i] = i
	}
	seedOldLinkFieldTypeDefaults(t, sqlDB, userID, positions)
	require.NoError(t, sqlDB.Close())

	require.NoError(t, MigrateUp(dbPath))
	sqlDB = openGamingLinkTypeDB(t, dbPath)
	before := queryGamingLinkTypeRows(t, sqlDB, userID, "id")
	require.Len(t, before, 23)

	sqlText, err := fs.ReadFile(migrationsFS, gamingLinkFieldTypesMigrationFile)
	require.NoError(t, err)
	_, err = sqlDB.Exec(string(sqlText))
	require.NoError(t, err, "re-running the migration SQL on an already-migrated database must not fail")
	after := queryGamingLinkTypeRows(t, sqlDB, userID, "id")
	assert.Equal(t, before, after, "re-running the migration must insert nothing")
	require.NoError(t, sqlDB.Close())
}

func TestMigrationLinkFieldTypeGamingDefaults_DownPreservesUserEdits(t *testing.T) {
	t.Parallel()
	dbPath := filepath.Join(t.TempDir(), "gaming-defaults-down.db")
	require.NoError(t, MigrateUpTo(dbPath, preGamingLinkFieldTypesMigration))

	sqlDB := openGamingLinkTypeDB(t, dbPath)
	userID := insertGamingLinkTypeUser(t, sqlDB, "gaming-down-edits")
	positions := make([]int, len(oldLinkFieldTypeDefaults))
	for i := range positions {
		positions[i] = i
	}
	seedOldLinkFieldTypeDefaults(t, sqlDB, userID, positions)

	customSteamUser := insertGamingLinkTypeUser(t, sqlDB, "gaming-down-custom-steam")
	insertGamingLinkTypeRow(t, sqlDB, customSteamUser, "user-steam", "steam", "https://my.custom/steam/{value}", "social", "mdiAccount", false, 3, nil)
	require.NoError(t, sqlDB.Close())

	require.NoError(t, MigrateUp(dbPath))
	sqlDB = openGamingLinkTypeDB(t, dbPath)
	_, err := sqlDB.Exec(`UPDATE link_field_types SET protocol = 'https://edited/steam/{value}', updated_at = '2030-01-01 00:00:00' WHERE user_id = ? AND name = 'Steam'`, userID)
	require.NoError(t, err)
	_, err = sqlDB.Exec(`UPDATE link_field_types SET name = 'My Xbox', updated_at = '2030-01-01 00:00:00' WHERE user_id = ? AND name = 'Xbox'`, userID)
	require.NoError(t, err)
	_, err = sqlDB.Exec(`UPDATE link_field_types SET updated_at = '2030-01-01 00:00:00' WHERE user_id = ? AND name = 'Nintendo Switch'`, userID)
	require.NoError(t, err)
	require.NoError(t, sqlDB.Close())

	require.NoError(t, MigrateDown(dbPath)) // 000111_session_device_grant
	require.NoError(t, MigrateDown(dbPath)) // 000110_self_contact_initialized
	require.NoError(t, MigrateDown(dbPath)) // 000109_saved_contact_views
	require.NoError(t, MigrateDown(dbPath)) // 000108_link_field_type_gaming_defaults
	version, dirty, ok, err := MigrationVersion(dbPath)
	require.NoError(t, err)
	require.True(t, ok)
	assert.EqualValues(t, preGamingLinkFieldTypesMigration, version)
	assert.False(t, dirty)

	sqlDB = openGamingLinkTypeDB(t, dbPath)
	defer sqlDB.Close()
	rows := queryGamingLinkTypeRows(t, sqlDB, userID, "position")
	require.Len(t, rows, 22, "only the untouched inserted PlayStation default is removed")
	steam, ok := findGamingLinkTypeRow(t, rows, "Steam")
	require.True(t, ok)
	assert.Equal(t, "https://edited/steam/{value}", steam.Protocol)
	_, ok = findGamingLinkTypeRow(t, rows, "My Xbox")
	assert.True(t, ok, "a renamed default must survive rollback")
	nintendo, ok := findGamingLinkTypeRow(t, rows, "Nintendo Switch")
	require.True(t, ok, "a touched default must survive rollback")
	assert.Equal(t, "2030-01-01 00:00:00", nintendo.UpdatedAt)
	_, ok = findGamingLinkTypeRow(t, rows, "PlayStation")
	assert.False(t, ok, "the untouched inserted PlayStation default is removed")

	customRows := queryGamingLinkTypeRows(t, sqlDB, customSteamUser, "position")
	require.Len(t, customRows, 1, "a user-authored link type must never be deleted by down")
	assert.Equal(t, "user-steam", customRows[0].ID)
	assert.Equal(t, "steam", customRows[0].Name)
	assert.Equal(t, 0, customRows[0].IsDefault)
}

func TestMigrationLinkFieldTypeGamingDefaults_UpDownUpRoundTrip(t *testing.T) {
	t.Parallel()
	dbPath := filepath.Join(t.TempDir(), "gaming-defaults-roundtrip.db")
	require.NoError(t, MigrateUpTo(dbPath, preGamingLinkFieldTypesMigration))

	sqlDB := openGamingLinkTypeDB(t, dbPath)
	userID := insertGamingLinkTypeUser(t, sqlDB, "gaming-roundtrip")
	positions := make([]int, len(oldLinkFieldTypeDefaults))
	for i := range positions {
		positions[i] = i
	}
	seedOldLinkFieldTypeDefaults(t, sqlDB, userID, positions)
	before := queryGamingLinkTypeRows(t, sqlDB, userID, "position")
	require.NoError(t, sqlDB.Close())

	require.NoError(t, MigrateUp(dbPath))
	sqlDB = openGamingLinkTypeDB(t, dbPath)
	firstUp := queryGamingLinkTypeRows(t, sqlDB, userID, "position")
	require.Len(t, firstUp, 23)
	require.NoError(t, sqlDB.Close())

	require.NoError(t, MigrateDown(dbPath)) // 000111_session_device_grant
	require.NoError(t, MigrateDown(dbPath)) // 000110_self_contact_initialized
	require.NoError(t, MigrateDown(dbPath)) // 000109_saved_contact_views
	require.NoError(t, MigrateDown(dbPath)) // 000108_link_field_type_gaming_defaults
	sqlDB = openGamingLinkTypeDB(t, dbPath)
	afterDown := queryGamingLinkTypeRows(t, sqlDB, userID, "position")
	assert.Equal(t, before, afterDown, "down must restore the pre-up rows exactly")
	require.NoError(t, sqlDB.Close())

	require.NoError(t, MigrateUp(dbPath))
	sqlDB = openGamingLinkTypeDB(t, dbPath)
	defer sqlDB.Close()
	secondUp := queryGamingLinkTypeRows(t, sqlDB, userID, "position")
	require.Len(t, secondUp, 23)
	assert.Equal(t, before, secondUp[:19], "re-up must leave the user's original rows untouched")
	for _, r := range secondUp[19:] {
		assert.Truef(t, middleware.ValidateVar(r.ID, "uuid4"), "re-up id %q must satisfy uuid4", r.ID)
		assert.Equal(t, r.CreatedAt, r.UpdatedAt)
	}
	assert.NotEqual(t, firstUp, secondUp, "re-up inserts new uuid/timestamp rows rather than old deleted ones")
}
