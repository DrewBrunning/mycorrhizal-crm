package services

import (
	"encoding/json"
	"testing"
	"time"

	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// ADR 0046 decision 6: the account bundle is the full-fidelity schema archive,
// so a retired definition and its values must round-trip; an older bundle with
// no retired_at imports as active.
func TestAccountBundleCarriesRetiredFieldDefinitionAndValues(t *testing.T) {
	ownerDB := dbtest.New(t)
	targetDB := dbtest.New(t)
	owner := bundleTestUser(t, ownerDB, "bundle-retired-owner")
	target := bundleTestUser(t, targetDB, "bundle-retired-target")

	contact := models.Contact{UserID: owner.ID, Firstname: "Ada"}
	require.NoError(t, ownerDB.Create(&contact).Error)

	retiredAt := time.Now().UTC().Truncate(time.Second)
	def := models.FieldDefinition{
		UserID: owner.ID, Label: "Retired zodiac", Key: "retired_zodiac",
		Target: models.FieldDefinitionTargetContact, Type: models.FieldTypeText,
		Projection: "internal-only", Sensitivity: models.RelationshipSensitivityNormal,
		RetiredAt: &retiredAt,
	}
	require.NoError(t, ownerDB.Create(&def).Error)
	require.NoError(t, ownerDB.Create(&models.FieldValue{
		FieldDefinitionID: def.ID, UserID: owner.ID, EntityID: contact.VCardUID,
		Value: json.RawMessage(`"Pisces"`),
	}).Error)

	exported, _, err := BuildAccountBundle(ownerDB, owner.ID, "")
	require.NoError(t, err)
	require.Len(t, exported.Plan.CustomFieldDefinitions, 1)
	require.NotNil(t, exported.Plan.CustomFieldDefinitions[0].RetiredAt)
	assert.True(t, exported.Plan.CustomFieldDefinitions[0].RetiredAt.Equal(retiredAt))
	require.Len(t, exported.Plan.CustomFieldValues, 1)

	report, _, err := ExecuteSourceImportWithActions(
		t.Context(), targetDB, target.ID, MapAccountBundle(exported), map[string]SourceContactAction{}, nil)
	require.NoError(t, err)
	require.Empty(t, report.Issues)

	var imported models.FieldDefinition
	require.NoError(t, targetDB.Where("user_id = ? AND key = ?", target.ID, "retired_zodiac").First(&imported).Error)
	require.NotNil(t, imported.RetiredAt)
	assert.True(t, imported.RetiredAt.Equal(retiredAt))

	var importedValues []models.FieldValue
	require.NoError(t, targetDB.Where("field_definition_id = ?", imported.ID).Find(&importedValues).Error)
	require.Len(t, importedValues, 1)
	assert.JSONEq(t, `"Pisces"`, string(importedValues[0].Value))

	// A pre-0046 bundle has no retired_at key; it must import as active.
	var legacy models.AccountBundle
	require.NoError(t, json.Unmarshal([]byte(`{
		"format":"mycorrhizal-account-bundle","version":1,
		"plan":{"custom_field_definitions":[{"id":"d1","label":"Legacy","key":"legacy","target":"contact","type":"text","projection":"internal-only","sensitivity":"normal","position":0,"group":""}]}
	}`), &legacy))
	legacyPlan := MapAccountBundle(&legacy)
	require.Len(t, legacyPlan.FieldDefinitions, 1)
	assert.Nil(t, legacyPlan.FieldDefinitions[0].RetiredAt)
}

// Bundle values land on the definition the account already owns under the same
// key, but the account's retirement state wins: importing a bundle must not
// retire a live definition (or resurrect a retired one). The dropped bundle
// state is reported, not silent.
func TestAccountBundleImportKeepsExistingDefinitionRetiredState(t *testing.T) {
	optTime := func(set bool) *time.Time {
		if !set {
			return nil
		}
		at := time.Now().UTC().Truncate(time.Second)
		return &at
	}

	for _, tc := range []struct {
		name            string
		bundleRetired   bool
		existingRetired bool
		state           string
	}{
		{"bundle retired over active", true, false, "active"},
		{"bundle active over retired", false, true, "retired"},
	} {
		t.Run(tc.name, func(t *testing.T) {
			ownerDB := dbtest.New(t)
			targetDB := dbtest.New(t)
			owner := bundleTestUser(t, ownerDB, "bundle-retired-conflict-owner")
			target := bundleTestUser(t, targetDB, "bundle-retired-conflict-target")

			contact := models.Contact{UserID: owner.ID, Firstname: "Ada"}
			require.NoError(t, ownerDB.Create(&contact).Error)

			def := models.FieldDefinition{
				UserID: owner.ID, Label: "Retired zodiac", Key: "conflict_zodiac",
				Target: models.FieldDefinitionTargetContact, Type: models.FieldTypeText,
				Projection: "internal-only", Sensitivity: models.RelationshipSensitivityNormal,
				RetiredAt: optTime(tc.bundleRetired),
			}
			require.NoError(t, ownerDB.Create(&def).Error)
			require.NoError(t, ownerDB.Create(&models.FieldValue{
				FieldDefinitionID: def.ID, UserID: owner.ID, EntityID: contact.VCardUID,
				Value: json.RawMessage(`"Pisces"`),
			}).Error)

			existing := models.FieldDefinition{
				UserID: target.ID, Label: "My zodiac", Key: "conflict_zodiac",
				Target: models.FieldDefinitionTargetContact, Type: models.FieldTypeText,
				Projection: "internal-only", Sensitivity: models.RelationshipSensitivityNormal,
				RetiredAt: optTime(tc.existingRetired),
			}
			require.NoError(t, targetDB.Create(&existing).Error)

			exported, _, err := BuildAccountBundle(ownerDB, owner.ID, "")
			require.NoError(t, err)

			report, _, err := ExecuteSourceImportWithActions(
				t.Context(), targetDB, target.ID, MapAccountBundle(exported), map[string]SourceContactAction{}, nil)
			require.NoError(t, err)

			var imported models.FieldDefinition
			require.NoError(t, targetDB.Where("user_id = ? AND key = ?", target.ID, "conflict_zodiac").First(&imported).Error)
			assert.Equal(t, existing.ID, imported.ID, "the existing definition is reused, not duplicated")
			assert.Equal(t, tc.existingRetired, imported.RetiredAt != nil, "the account's retirement state wins")

			reported := false
			for _, issue := range report.Issues {
				if issue.Category == ImportIssueCategoryLossy && issue.Field == "field_definition.retired_at" {
					reported = true
					assert.Contains(t, issue.Message, "is "+tc.state, "the report names the state the account kept")
				}
			}
			assert.True(t, reported, "the dropped retirement state is reported: %+v", report.Issues)

			var importedValues []models.FieldValue
			require.NoError(t, targetDB.Where("field_definition_id = ?", existing.ID).Find(&importedValues).Error)
			require.Len(t, importedValues, 1, "values still land on the reused definition")
		})
	}
}
