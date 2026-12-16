// Package auditcli opens a database for the audit maintenance CLIs
// (cmd/audit-verify, cmd/audit-backfill; issue #3731) the way cmd/doctor does:
// without running migrations, refusing a schema-version mismatch, and with the
// at-rest encryption layer armed so encrypted audit snapshots can be read.
package auditcli

import (
	"fmt"
	"os"

	"mycorrhizal/atrest"
	"mycorrhizal/database"

	"gorm.io/gorm"
)

// Test seams for failures that cannot be produced from a real file.
var (
	latestVersion = database.LatestMigrationVersion
	openFile      = database.OpenMigratedFile
)

// Open opens the SQLite file at path. It never migrates and never writes a
// pre-migration snapshot: a file whose applied schema version differs from the
// version bundled in this binary is refused, so a rolled-back database stays
// rolled back. The caller must close the returned handle.
func Open(path string) (*gorm.DB, error) {
	if _, err := os.Stat(path); err != nil {
		if os.IsNotExist(err) {
			err = fmt.Errorf("no such file")
		}
		return nil, fmt.Errorf("open %q: %w", path, err)
	}
	// Check the version on a separate connection BEFORE opening the app handle
	// so a mismatched file is never touched.
	applied, dirty, ok, err := database.MigrationVersion(path)
	if err != nil {
		return nil, fmt.Errorf("reading schema version of %q: %w", path, err)
	}
	latest, err := latestVersion()
	if err != nil {
		return nil, fmt.Errorf("reading bundled schema version: %w", err)
	}
	if !ok || dirty || applied != latest {
		return nil, fmt.Errorf("schema version mismatch on %q: database is at %d (dirty=%t, applied=%t) but this binary expects %d; this tool never migrates — run the matching release's migrate (or migrate-down) first", path, applied, dirty, ok, latest)
	}

	db, err := openFile(path)
	if err != nil {
		return nil, fmt.Errorf("open %q: %w", path, err)
	}
	kek, err := atrest.EncryptionKey()
	if err != nil {
		closeDB(db)
		return nil, fmt.Errorf("resolving the at-rest master key: %w", err)
	}
	if kek != nil {
		if err := atrest.Initialize(db, kek); err != nil {
			closeDB(db)
			return nil, fmt.Errorf("initializing at-rest encryption: %w", err)
		}
	}
	return db, nil
}

func closeDB(db *gorm.DB) {
	if s, err := db.DB(); err == nil {
		_ = s.Close()
	}
}
