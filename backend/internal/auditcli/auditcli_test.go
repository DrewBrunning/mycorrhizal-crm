package auditcli

import (
	"os"
	"path/filepath"
	"testing"

	"mycorrhizal/atrest"
	"mycorrhizal/database"

	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

func TestOpen_MissingFile(t *testing.T) {
	_, err := Open(filepath.Join(t.TempDir(), "absent.db"))
	require.ErrorContains(t, err, "no such file")
}

func TestOpen_RefusesStaleSchemaWithoutMigrating(t *testing.T) {
	path := filepath.Join(t.TempDir(), "stale.db")
	db, err := database.InitDB(path)
	require.NoError(t, err)
	sqlDB, _ := db.DB()
	require.NoError(t, sqlDB.Close())
	require.NoError(t, database.MigrateDown(path))
	before, _, _, err := database.MigrationVersion(path)
	require.NoError(t, err)

	_, err = Open(path)
	require.ErrorContains(t, err, "schema version")

	after, _, _, err := database.MigrationVersion(path)
	require.NoError(t, err)
	require.Equal(t, before, after, "Open must not migrate the file")
	entries, _ := filepath.Glob(filepath.Join(filepath.Dir(path), "pre-migration", "*"))
	require.Empty(t, entries, "Open must not write a pre-migration snapshot")
	_, err = os.Stat(filepath.Join(filepath.Dir(path), "pre-migration"))
	require.True(t, os.IsNotExist(err))
}

func TestOpen_ArmsAtRestEncryption(t *testing.T) {
	t.Setenv("JWT_SECRET_KEY", "auditcli-test-secret-key-32+chars-long-xx")
	t.Setenv("DATA_ENCRYPTION_KEY", "")
	t.Setenv("DATA_ENCRYPTION_KEY_FILE", "")
	t.Cleanup(atrest.ResetForTest)
	path := filepath.Join(t.TempDir(), "ok.db")
	db, err := database.InitDB(path)
	require.NoError(t, err)
	sqlDB, _ := db.DB()
	require.NoError(t, sqlDB.Close())

	got, err := Open(path)
	require.NoError(t, err)
	enc, err := atrest.Encrypt("probe")
	require.NoError(t, err)
	require.Contains(t, enc, "encv1:", "Open must arm at-rest encryption")
	s, _ := got.DB()
	_ = s.Close()
}

func TestOpen_BadKeyIsError(t *testing.T) {
	t.Setenv("DATA_ENCRYPTION_KEY", "not-base64-32-bytes")
	path := filepath.Join(t.TempDir(), "k.db")
	db, err := database.InitDB(path)
	require.NoError(t, err)
	sqlDB, _ := db.DB()
	require.NoError(t, sqlDB.Close())
	_, err = Open(path)
	require.ErrorContains(t, err, "at-rest master key")
}

func TestOpen_NotADatabase(t *testing.T) {
	path := filepath.Join(t.TempDir(), "garbage.db")
	require.NoError(t, os.WriteFile(path, []byte("this is not a sqlite database, just text padding to be long enough....................................."), 0o600))
	_, err := Open(path)
	require.Error(t, err)
}

func TestOpen_WrongKeyFailsToArm(t *testing.T) {
	t.Setenv("DATA_ENCRYPTION_KEY_FILE", "")
	t.Setenv("DATA_ENCRYPTION_KEY", "")
	t.Setenv("JWT_SECRET_KEY", "auditcli-key-one-32+chars-long-xxxxxxxx")
	t.Cleanup(atrest.ResetForTest)
	path := filepath.Join(t.TempDir(), "wk.db")
	db, err := database.InitDB(path)
	require.NoError(t, err)
	kek, err := atrest.EncryptionKey()
	require.NoError(t, err)
	require.NoError(t, atrest.Initialize(db, kek))
	sqlDB, _ := db.DB()
	require.NoError(t, sqlDB.Close())
	atrest.ResetForTest()

	t.Setenv("JWT_SECRET_KEY", "auditcli-key-two-32+chars-long-yyyyyyyy")
	_, err = Open(path)
	require.ErrorContains(t, err, "initializing at-rest encryption")
}

func TestOpen_StatErrorOtherThanMissing(t *testing.T) {
	f := filepath.Join(t.TempDir(), "file")
	require.NoError(t, os.WriteFile(f, []byte("x"), 0o600))
	_, err := Open(filepath.Join(f, "child.db")) // ENOTDIR, not ENOENT
	require.Error(t, err)
	require.NotContains(t, err.Error(), "no such file")
}

func TestOpen_SeamFailures(t *testing.T) {
	path := filepath.Join(t.TempDir(), "s.db")
	db, err := database.InitDB(path)
	require.NoError(t, err)
	sqlDB, _ := db.DB()
	require.NoError(t, sqlDB.Close())

	origLatest, origOpen := latestVersion, openFile
	t.Cleanup(func() { latestVersion, openFile = origLatest, origOpen })

	latestVersion = func() (uint, error) { return 0, os.ErrInvalid }
	_, err = Open(path)
	require.ErrorContains(t, err, "bundled schema version")
	latestVersion = origLatest

	openFile = func(string) (*gorm.DB, error) { return nil, os.ErrPermission }
	_, err = Open(path)
	require.ErrorIs(t, err, os.ErrPermission)
}
