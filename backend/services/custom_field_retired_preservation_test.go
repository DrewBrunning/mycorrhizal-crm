package services

import (
	"context"
	"encoding/json"
	"strings"
	"testing"
	"time"

	"mycorrhizal/contactmodel"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// ADR 0046 decision 5: the non-controller writers must also preserve retired
// values. These tests pin the merge, bundle-restore and CSV-import paths.

func TestRepointContactAssociationsPreservesRetiredFieldValue(t *testing.T) {
	db := dbtest.New(t)
	user := bundleTestUser(t, db, "merge-retired")
	keeper := models.Contact{UserID: user.ID, Firstname: "Keeper"}
	loser := models.Contact{UserID: user.ID, Firstname: "Loser"}
	require.NoError(t, db.Create(&keeper).Error)
	require.NoError(t, db.Create(&loser).Error)

	retired := models.FieldDefinition{
		UserID: user.ID, Label: "Legacy", Key: "legacy", Target: models.FieldDefinitionTargetContact,
		Type: models.FieldTypeString, Projection: "internal-only", Sensitivity: "normal",
	}
	require.NoError(t, db.Create(&retired).Error)
	retiredAt := time.Now().UTC()
	require.NoError(t, db.Model(&models.FieldDefinition{}).Where("id = ?", retired.ID).Update("retired_at", retiredAt).Error)
	require.NoError(t, db.Create(&models.FieldValue{
		FieldDefinitionID: retired.ID, UserID: user.ID, EntityID: loser.VCardUID,
		Value: json.RawMessage(`"kept"`),
	}).Error)

	require.NoError(t, db.Transaction(func(tx *gorm.DB) error {
		_, err := RepointContactAssociations(tx, user.ID, &keeper, &loser, nil, nil)
		return err
	}))

	var moved models.FieldValue
	require.NoError(t, db.Where("entity_id = ? AND field_definition_id = ?", keeper.VCardUID, retired.ID).First(&moved).Error)
	assert.JSONEq(t, `"kept"`, string(moved.Value))
	var loserCount int64
	require.NoError(t, db.Model(&models.FieldValue{}).Where("entity_id = ?", loser.VCardUID).Count(&loserCount).Error)
	assert.Zero(t, loserCount)
}

func TestAccountBundleRestoreThenValueReplacePreservesRetiredValue(t *testing.T) {
	ownerDB := dbtest.New(t)
	targetDB := dbtest.New(t)
	owner := bundleTestUser(t, ownerDB, "bundle-retired-owner")
	target := bundleTestUser(t, targetDB, "bundle-retired-target")
	contact := models.Contact{UserID: owner.ID, Firstname: "Ada"}
	require.NoError(t, ownerDB.Create(&contact).Error)
	retired := models.FieldDefinition{
		UserID: owner.ID, Label: "Legacy", Key: "legacy", Target: models.FieldDefinitionTargetContact,
		Type: models.FieldTypeString, Projection: "internal-only", Sensitivity: "normal",
	}
	require.NoError(t, ownerDB.Create(&retired).Error)
	retiredAt := time.Now().UTC().Truncate(time.Second)
	require.NoError(t, ownerDB.Model(&models.FieldDefinition{}).Where("id = ?", retired.ID).Update("retired_at", retiredAt).Error)
	require.NoError(t, ownerDB.Create(&models.FieldValue{
		FieldDefinitionID: retired.ID, UserID: owner.ID, EntityID: contact.VCardUID,
		Value: json.RawMessage(`"kept"`),
	}).Error)

	exported, _, err := BuildAccountBundle(ownerDB, owner.ID, "")
	require.NoError(t, err)
	report, _, err := ExecuteSourceImportWithActions(
		t.Context(), targetDB, target.ID, MapAccountBundle(exported), map[string]SourceContactAction{}, nil)
	require.NoError(t, err)
	require.Empty(t, report.Issues)

	var importedDef models.FieldDefinition
	require.NoError(t, targetDB.Where("user_id = ? AND key = ?", target.ID, "legacy").First(&importedDef).Error)
	require.NotNil(t, importedDef.RetiredAt)
	var importedValue models.FieldValue
	require.NoError(t, targetDB.Where("field_definition_id = ?", importedDef.ID).First(&importedValue).Error)

	// A full-replace on the restored contact must not delete the retired value.
	_, appErr := NewCustomFieldService(targetDB).ReplaceFieldValues(
		context.Background(), target.ID, importedValue.EntityID, models.FieldDefinitionTargetContact, nil)
	require.Nil(t, appErr)
	var count int64
	require.NoError(t, targetDB.Model(&models.FieldValue{}).
		Where("field_definition_id = ? AND entity_id = ?", importedDef.ID, importedValue.EntityID).Count(&count).Error)
	assert.EqualValues(t, 1, count)
}

func TestBuildImportFieldPlanIgnoresRetiredDefinitions(t *testing.T) {
	db := dbtest.New(t)
	user := createImportFieldMapTestUser(t, db)
	active := models.FieldDefinition{
		UserID: user.ID, Label: "Favorite Color", Key: "favorite_color",
		Target: models.FieldDefinitionTargetContact, Type: models.FieldTypeText,
		Projection: "vcard:X-FAVORITE-COLOR", Sensitivity: "normal",
	}
	require.NoError(t, db.Create(&active).Error)
	retired := models.FieldDefinition{
		UserID: user.ID, Label: "Legacy Color", Key: "legacy_color",
		Target: models.FieldDefinitionTargetContact, Type: models.FieldTypeText,
		Projection: "vcard:X-LEGACY-COLOR", Sensitivity: "normal",
	}
	require.NoError(t, db.Create(&retired).Error)
	require.NoError(t, db.Model(&models.FieldDefinition{}).Where("id = ?", retired.ID).
		Update("retired_at", time.Now().UTC()).Error)

	plan, err := buildImportFieldPlan(db, user.ID, nil)
	require.NoError(t, err)
	assert.Equal(t, active.ID, plan["x-favorite-color"].ID)
	_, mapped := plan["x-legacy-color"]
	assert.False(t, mapped, "a retired projection must not auto-map")

	// An explicit wizard mapping to the retired definition is a contract error,
	// never a write into retired data.
	_, err = buildImportFieldPlan(db, user.ID, []models.ImportFieldMapping{
		{PropertyName: "x-legacy-color", Action: "map", FieldDefinitionID: retired.ID},
	})
	require.Error(t, err)

	// A "create" decision whose derived key is held by a retired definition
	// cannot resurrect it or mint a duplicate.
	_, err = createOrReuseImportedFieldDefinition(db, user.ID, "x-legacy-color", "Legacy Color", models.FieldTypeText)
	require.Error(t, err)
	assert.Contains(t, err.Error(), "retired")
}

func TestPromoteImportedCustomFieldsLeavesRetiredValueUntouched(t *testing.T) {
	db := dbtest.New(t)
	user := createImportFieldMapTestUser(t, db)
	contact := &models.Contact{UserID: user.ID, Firstname: "Casey", VCardUID: "44444444-4444-4444-8444-444444444444"}
	retired := models.FieldDefinition{
		UserID: user.ID, Label: "Legacy", Key: "legacy", Target: models.FieldDefinitionTargetContact,
		Type: models.FieldTypeString, Projection: "internal-only", Sensitivity: "normal",
	}
	require.NoError(t, db.Create(&retired).Error)
	require.NoError(t, db.Model(&models.FieldDefinition{}).Where("id = ?", retired.ID).
		Update("retired_at", time.Now().UTC()).Error)
	require.NoError(t, db.Create(&models.FieldValue{
		FieldDefinitionID: retired.ID, UserID: user.ID, EntityID: contact.VCardUID,
		Value: json.RawMessage(`"kept"`),
	}).Error)

	active := models.FieldDefinition{
		UserID: user.ID, Label: "Favorite Color", Key: "favorite_color",
		Target: models.FieldDefinitionTargetContact, Type: models.FieldTypeText,
		Projection: "vcard:X-FAVORITE-COLOR", Sensitivity: "normal",
	}
	require.NoError(t, db.Create(&active).Error)

	props := []contactmodel.JCardProp{
		{Name: "x-favorite-color", Type: "text", Value: json.RawMessage(`"green"`)},
	}
	plan := importFieldPlan{"x-favorite-color": active}
	promoted, notes := promoteImportedCustomFields(db, user.ID, contact, props, plan)
	assert.Equal(t, []string{"x-favorite-color"}, promoted)
	assert.Empty(t, notes)

	var kept models.FieldValue
	require.NoError(t, db.Where("entity_id = ? AND field_definition_id = ?", contact.VCardUID, retired.ID).First(&kept).Error)
	assert.JSONEq(t, `"kept"`, string(kept.Value))
}

func TestRestoreEntityCSVDoesNotWriteRetiredDefinition(t *testing.T) {
	db := dbtest.New(t)
	user := bundleTestUser(t, db, "entity-csv-retired")
	retired := models.FieldDefinition{
		UserID: user.ID, Label: "Legacy", Key: "legacy_field", Target: models.FieldDefinitionTargetOrganisation,
		Type: models.FieldTypeString, Projection: "internal-only", Sensitivity: "normal",
	}
	require.NoError(t, db.Create(&retired).Error)
	require.NoError(t, db.Model(&models.FieldDefinition{}).Where("id = ?", retired.ID).
		Update("retired_at", time.Now().UTC()).Error)

	body := csvBackup(
		csvEnt1+",organisation,Acme,normal,{},,,\n",
		"",
		csvEnt1+",legacy_field,\"\"\"old\"\"\"\n")
	rep, err := RestoreEntityCSV(context.Background(), db, user.ID, strings.NewReader(body))
	require.NoError(t, err)
	assert.Zero(t, rep.FieldValuesCreated)
	var count int64
	require.NoError(t, db.Model(&models.FieldValue{}).Where("field_definition_id = ?", retired.ID).Count(&count).Error)
	assert.Zero(t, count, "a CSV column naming a retired definition must not create a value")
	var found bool
	for _, issue := range rep.Issues {
		if issue.Field == "entity_field_value.field_definition_id" {
			found = true
		}
	}
	assert.True(t, found, "the retired column should be reported as an import issue: %+v", rep.Issues)
}
