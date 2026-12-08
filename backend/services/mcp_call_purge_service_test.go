package services

import (
	"context"
	"testing"
	"time"

	"mycorrhizal/config"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

func seedMCPCall(t *testing.T, db *gorm.DB, userID uint, age time.Duration) uint {
	t.Helper()
	row := models.MCPToolCall{UserID: userID, CredentialKind: models.MCPCredentialAPIToken, Tool: "search_contacts", Result: models.MCPCallSucceeded, CreatedAt: time.Now().UTC().Add(-age)}
	require.NoError(t, db.Create(&row).Error)
	return row.ID
}

func mcpCallIDs(t *testing.T, db *gorm.DB) []uint {
	t.Helper()
	var ids []uint
	require.NoError(t, db.Model(&models.MCPToolCall{}).Order("id").Pluck("id", &ids).Error)
	return ids
}

// Rows past MCP_CALL_RETENTION_DAYS go; younger rows (any user) stay.
func TestPurgeExpiredMCPCalls(t *testing.T) {
	db := dbtest.New(t)
	u, _ := createTestUserAndContact(t, db, "", "")
	old := seedMCPCall(t, db, u.ID, 100*24*time.Hour)
	fresh := seedMCPCall(t, db, u.ID, 24*time.Hour)
	edge := seedMCPCall(t, db, u.ID, 89*24*time.Hour)

	require.NoError(t, PurgeExpiredMCPCalls(context.Background(), db, config.Config{MCPCallRetentionDays: 90}))
	assert.Equal(t, []uint{fresh, edge}, mcpCallIDs(t, db))
	assert.NotContains(t, mcpCallIDs(t, db), old)
}

func TestPurgeExpiredMCPCalls_DisabledAtZero(t *testing.T) {
	db := dbtest.New(t)
	u, _ := createTestUserAndContact(t, db, "", "")
	seedMCPCall(t, db, u.ID, 4000*24*time.Hour)
	require.NoError(t, PurgeExpiredMCPCalls(context.Background(), db, config.Config{MCPCallRetentionDays: 0}))
	assert.Len(t, mcpCallIDs(t, db), 1, "0 disables the purge, it must not delete everything")
}

func TestPurgeExpiredMCPCalls_DBErrorPropagates(t *testing.T) {
	db := dbtest.New(t)
	dbtest.HideTable(t, db, "mcp_tool_calls")
	require.Error(t, PurgeExpiredMCPCalls(context.Background(), db, config.Config{MCPCallRetentionDays: 90}))
}

func TestPurgeExpiredMCPCallsScheduled_JobLock(t *testing.T) {
	db := dbtest.New(t)
	cfg := config.Config{MCPCallRetentionDays: 90}
	u, _ := createTestUserAndContact(t, db, "", "")
	seedMCPCall(t, db, u.ID, 400*24*time.Hour)

	require.NoError(t, db.Create(&models.JobExecution{JobName: models.JobNameMCPCallPurge, LastRunAt: time.Now()}).Error)
	require.NoError(t, PurgeExpiredMCPCallsScheduled(db, cfg))
	assert.Len(t, mcpCallIDs(t, db), 1, "a rate-limited run must not purge")

	require.NoError(t, db.Where("job_name = ?", models.JobNameMCPCallPurge).Unscoped().Delete(&models.JobExecution{}).Error)
	require.NoError(t, PurgeExpiredMCPCallsScheduled(db, cfg))
	assert.Empty(t, mcpCallIDs(t, db))
}
