package services

import (
	"context"
	"testing"
	"time"

	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// ADR 0046 decision 6 / #3158 seam: retire and restore call the search
// reindex hook inside the same transaction, after retired_at changes.
func TestFieldDefinitionReindexHookRunsOnRetireAndRestore(t *testing.T) {
	db := dbtest.New(t)
	user := bundleTestUser(t, db, "reindex-hook")
	def := models.FieldDefinition{
		UserID: user.ID, Label: "Legacy", Key: "legacy", Target: models.FieldDefinitionTargetContact,
		Type: models.FieldTypeText, Projection: "internal-only", Sensitivity: "normal",
	}
	require.NoError(t, db.Create(&def).Error)

	type call struct {
		retired bool
		inTx    bool
	}
	var calls []call
	restoreHook := SetFieldDefinitionReindexer(func(ctx context.Context, tx *gorm.DB, got models.FieldDefinition) error {
		calls = append(calls, call{retired: got.IsRetired(), inTx: tx != nil})
		return nil
	})
	defer restoreHook()

	service := NewCustomFieldService(db)
	_, appErr := service.Retire(context.Background(), user.ID, def.ID)
	require.Nil(t, appErr)
	_, appErr = service.Restore(context.Background(), user.ID, def.ID)
	require.Nil(t, appErr)

	require.Len(t, calls, 2)
	assert.True(t, calls[0].retired, "retire hook sees the retired state")
	assert.False(t, calls[1].retired, "restore hook sees the active state")
	assert.True(t, calls[0].inTx && calls[1].inTx, "the hook runs inside the lifecycle transaction")
}

// The active-definition query #3158 will use excludes retired rows and is
// scoped by user.
func TestActiveFieldDefinitionsForSearchExcludesRetired(t *testing.T) {
	db := dbtest.New(t)
	user := bundleTestUser(t, db, "search-active")
	other := bundleTestUser(t, db, "search-other")
	active := models.FieldDefinition{UserID: user.ID, Label: "A", Key: "a", Target: models.FieldDefinitionTargetContact, Type: models.FieldTypeText, Projection: "internal-only", Sensitivity: "normal"}
	retired := models.FieldDefinition{UserID: user.ID, Label: "R", Key: "r", Target: models.FieldDefinitionTargetContact, Type: models.FieldTypeText, Projection: "internal-only", Sensitivity: "normal"}
	foreign := models.FieldDefinition{UserID: other.ID, Label: "F", Key: "f", Target: models.FieldDefinitionTargetContact, Type: models.FieldTypeText, Projection: "internal-only", Sensitivity: "normal"}
	defs := []models.FieldDefinition{active, retired, foreign}
	for i := range defs {
		require.NoError(t, db.Create(&defs[i]).Error)
	}
	active, retired = defs[0], defs[1]
	require.NoError(t, db.Model(&models.FieldDefinition{}).Where("id = ?", retired.ID).
		Update("retired_at", time.Now().UTC()).Error)

	var got []models.FieldDefinition
	require.NoError(t, models.ActiveFieldDefinitionsForUser(db, user.ID).Find(&got).Error)
	require.Len(t, got, 1)
	assert.Equal(t, active.ID, got[0].ID)
}
