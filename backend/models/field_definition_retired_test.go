package models

import (
	"testing"
	"time"

	"mycorrhizal/internal/dbtest"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// ADR 0046 decision 1: retirement is a nullable retired_at timestamp, not a
// GORM soft delete. The real migrated schema is the oracle (backend trap #1).
func TestFieldDefinitionRetiredAtColumnAndQueries(t *testing.T) {
	t.Parallel()
	db := dbtest.New(t)
	user := User{Username: "retired", Password: "x", Email: "retired@example.com"}
	require.NoError(t, db.Create(&user).Error)

	active := FieldDefinition{
		UserID: user.ID, Label: "Active", Key: "active",
		Target: FieldDefinitionTargetContact, Type: FieldTypeString,
		Projection: "internal-only", Sensitivity: RelationshipSensitivityNormal,
	}
	retiredAt := time.Now().UTC().Truncate(time.Second)
	retired := FieldDefinition{
		UserID: user.ID, Label: "Retired", Key: "retired",
		Target: FieldDefinitionTargetContact, Type: FieldTypeString,
		Projection: "internal-only", Sensitivity: RelationshipSensitivityNormal,
		RetiredAt: &retiredAt,
	}
	require.NoError(t, db.Create(&active).Error)
	require.NoError(t, db.Create(&retired).Error)

	// A definition created without retired_at stays active, and retired_at
	// round-trips through the real column.
	var reloadedActive, reloadedRetired FieldDefinition
	require.NoError(t, db.Where("id = ?", active.ID).First(&reloadedActive).Error)
	require.NoError(t, db.Where("id = ?", retired.ID).First(&reloadedRetired).Error)
	assert.Nil(t, reloadedActive.RetiredAt)
	require.NotNil(t, reloadedRetired.RetiredAt)
	assert.True(t, reloadedRetired.RetiredAt.Equal(retiredAt))
	assert.False(t, reloadedActive.IsRetired())
	assert.True(t, reloadedRetired.IsRetired())

	// The shared helpers are the one place the active/retired predicate lives.
	var actives, retiredDefs []FieldDefinition
	require.NoError(t, ActiveFieldDefinitionsForUser(db, user.ID).Order("key").Find(&actives).Error)
	require.NoError(t, RetiredFieldDefinitionsForUser(db, user.ID).Order("key").Find(&retiredDefs).Error)
	require.Len(t, actives, 1)
	require.Len(t, retiredDefs, 1)
	assert.Equal(t, active.ID, actives[0].ID)
	assert.Equal(t, retired.ID, retiredDefs[0].ID)

	// Retiring is not a delete: the definition and its values remain, and the
	// key stays reserved by the unique (user_id, target, key) index.
	require.NoError(t, db.Create(&FieldValue{
		FieldDefinitionID: retired.ID, UserID: user.ID, EntityID: "11111111-1111-4111-8111-111111111111",
		Value: []byte(`"kept"`),
	}).Error)
	var valueCount int64
	require.NoError(t, db.Model(&FieldValue{}).Where("field_definition_id = ?", retired.ID).Count(&valueCount).Error)
	assert.EqualValues(t, 1, valueCount, "retiring must not cascade to values")

	duplicate := FieldDefinition{
		UserID: user.ID, Label: "Reuse", Key: retired.Key,
		Target: FieldDefinitionTargetContact, Type: FieldTypeString,
		Projection: "internal-only", Sensitivity: RelationshipSensitivityNormal,
	}
	require.ErrorContains(t, db.Create(&duplicate).Error,
		"UNIQUE constraint failed: field_definitions.user_id, field_definitions.target, field_definitions.key",
		"a retired definition still reserves its key (ADR 0046 decision 1)")
}
