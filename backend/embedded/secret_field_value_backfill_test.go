package embedded

import (
	"context"
	"testing"

	"mycorrhizal/config"
	"mycorrhizal/database"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// Issue #3728: a failing secret custom-field value backfill aborts boot rather
// than serving secret values still in plaintext.
func TestStart_SecretFieldValueBackfillFailureReturnsError(t *testing.T) {
	cfg := newTestConfig(t, config.DeploymentServer)
	db, err := database.InitDB(cfg.DBPath)
	require.NoError(t, err)
	sqlDB, err := db.DB()
	require.NoError(t, err)
	require.NoError(t, db.Exec("ALTER TABLE data_backfills RENAME TO data_backfills_hidden").Error)
	require.NoError(t, sqlDB.Close())

	ln, _ := listenUnix(t, "backfill-fail.sock")
	_, err = Start(context.Background(), cfg, Options{Listener: ln, disableInitialTriggers: true})
	require.Error(t, err)
	assert.Contains(t, err.Error(), "secret custom-field value encryption")
}
