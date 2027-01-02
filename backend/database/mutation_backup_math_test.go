package database

// Arithmetic behind the backup preflight and reports, written to raise the
// database mutation floor (issue #4596).

import (
	"os"
	"path/filepath"
	"testing"
	"time"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

func TestBackupSpaceEstimate_SumsTheFootprintAndAddsAMargin(t *testing.T) {
	dir := t.TempDir()
	path := filepath.Join(dir, "db")
	assert.Zero(t, backupSpaceEstimate(path), "nothing to measure")

	// Sparse files: 300 MiB main, 20 MiB WAL, so a tenth (32 MiB) beats the
	// 16 MiB minimum margin.
	write := func(name string, size int64) {
		f, err := os.Create(name)
		require.NoError(t, err)
		require.NoError(t, f.Truncate(size))
		require.NoError(t, f.Close())
	}
	write(path, 300<<20)
	write(path+"-wal", 20<<20)
	assert.EqualValues(t, (320+32)<<20, backupSpaceEstimate(path))

	small := filepath.Join(dir, "small")
	write(small, 1<<20)
	assert.EqualValues(t, 17<<20, backupSpaceEstimate(small))
}

func TestBackupSetReport_Totals(t *testing.T) {
	r := &BackupSetReport{}
	r.MissingAttachments = append(r.MissingAttachments, make([]MissingRef, 3)...)
	r.MissingPhotos = append(r.MissingPhotos, make([]MissingRef, 5)...)
	r.MissingImages = append(r.MissingImages, make([]MissingRef, 7)...)
	r.OrphanAttachmentFiles = make([]string, 1)
	r.OrphanPhotoFiles = make([]string, 2)
	r.OrphanImageFiles = make([]string, 4)
	assert.Equal(t, 15, r.TotalMissing())
	assert.Equal(t, 7, r.TotalOrphans())
}

func TestMigrationStepElapsed_AddsReadAndRun(t *testing.T) {
	assert.EqualValues(t, 30, migrationStepElapsed([]interface{}{"name", 10 * time.Millisecond, 20 * time.Millisecond}))
}

func TestLatestMigrationVersion_MatchesTheNewestUpFile(t *testing.T) {
	entries, err := os.ReadDir("migrations")
	require.NoError(t, err)
	latest, err := LatestMigrationVersion()
	require.NoError(t, err)
	var ups int
	for _, e := range entries {
		if filepath.Ext(e.Name()) == ".sql" && len(e.Name()) > 7 && e.Name()[len(e.Name())-7:] == ".up.sql" {
			ups++
		}
	}
	assert.EqualValues(t, ups, latest, "migrations are numbered without gaps")
}
