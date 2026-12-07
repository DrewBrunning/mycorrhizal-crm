package controllers

import (
	"encoding/json"
	"fmt"
	"net/http"
	"testing"
	"time"

	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// ADR 0046 decision 5: every full-replace writer deletes only active
// definitions absent from the payload. A planted retired value must survive
// and reappear after restore.

func TestContactFullReplacePreservesRetiredValue(t *testing.T) {
	db, router, user := setupLifecycleRoutes(t)
	contact := models.Contact{UserID: user.ID, Firstname: "Ada"}
	require.NoError(t, db.Create(&contact).Error)
	active := createLifecycleDefinition(t, db, user.ID, "active_color")
	retired := createLifecycleDefinition(t, db, user.ID, "retired_color")
	retireDefinition(t, db, &retired)
	for _, def := range []models.FieldDefinition{active, retired} {
		require.NoError(t, db.Create(&models.FieldValue{
			FieldDefinitionID: def.ID, UserID: user.ID, EntityID: contact.VCardUID,
			Value: json.RawMessage(fmt.Sprintf("%q", def.Key)),
		}).Error)
	}

	w := doLifecycle(t, router, http.MethodPut, fmt.Sprintf("/contacts/%d/field-values", contact.ID), models.ContactFieldValuesInput{
		FieldValues: []models.FieldValueInput{{FieldDefinitionID: active.ID, Value: json.RawMessage(`"blue"`)}},
	})
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())

	var retiredValue models.FieldValue
	require.NoError(t, db.Where("entity_id = ? AND field_definition_id = ?", contact.VCardUID, retired.ID).First(&retiredValue).Error)
	assert.JSONEq(t, `"retired_color"`, string(retiredValue.Value), "the retired value must survive the full replace")

	var activeValue models.FieldValue
	require.NoError(t, db.Where("entity_id = ? AND field_definition_id = ?", contact.VCardUID, active.ID).First(&activeValue).Error)
	assert.JSONEq(t, `"blue"`, string(activeValue.Value))

	// Restore makes the preserved value part of the normal read again.
	w = doLifecycle(t, router, http.MethodPost, "/field-definitions/"+retired.ID+"/restore", nil)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	var list struct {
		FieldValues []models.FieldValue `json:"field_values"`
	}
	w = doLifecycle(t, router, http.MethodGet, fmt.Sprintf("/contacts/%d/field-values", contact.ID), nil)
	require.Equal(t, http.StatusOK, w.Code)
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &list))
	assert.Len(t, list.FieldValues, 2)
}

func TestFullReplaceRejectsWritingRetiredDefinition(t *testing.T) {
	db, router, user := setupLifecycleRoutes(t)
	contact := models.Contact{UserID: user.ID, Firstname: "Ada"}
	require.NoError(t, db.Create(&contact).Error)
	retired := createLifecycleDefinition(t, db, user.ID, "retired_color")
	retireDefinition(t, db, &retired)
	require.NoError(t, db.Create(&models.FieldValue{
		FieldDefinitionID: retired.ID, UserID: user.ID, EntityID: contact.VCardUID,
		Value: json.RawMessage(`"kept"`),
	}).Error)

	w := doLifecycle(t, router, http.MethodPut, fmt.Sprintf("/contacts/%d/field-values", contact.ID), models.ContactFieldValuesInput{
		FieldValues: []models.FieldValueInput{{FieldDefinitionID: retired.ID, Value: json.RawMessage(`"changed"`)}},
	})
	assert.Equal(t, http.StatusBadRequest, w.Code, w.Body.String())
	assert.Contains(t, w.Body.String(), "contact_field_definition_retired")

	var value models.FieldValue
	require.NoError(t, db.Where("entity_id = ? AND field_definition_id = ?", contact.VCardUID, retired.ID).First(&value).Error)
	assert.JSONEq(t, `"kept"`, string(value.Value))
}

func TestEntityFullReplacePreservesRetiredValue(t *testing.T) {
	e := newEntityEnv(t)
	org := e.create(t, map[string]any{"kind": "organisation", "name": "Acme"})
	active := models.FieldDefinition{UserID: e.userID, Label: "Sector", Key: "sector", Target: models.FieldDefinitionTargetOrganisation, Type: models.FieldTypeString, Projection: "internal-only", Sensitivity: "normal"}
	retired := models.FieldDefinition{UserID: e.userID, Label: "Legacy", Key: "legacy", Target: models.FieldDefinitionTargetOrganisation, Type: models.FieldTypeString, Projection: "internal-only", Sensitivity: "normal"}
	require.NoError(t, e.db.Create(&active).Error)
	require.NoError(t, e.db.Create(&retired).Error)
	retiredAt := time.Now().UTC()
	require.NoError(t, e.db.Model(&models.FieldDefinition{}).Where("id = ?", retired.ID).Update("retired_at", retiredAt).Error)
	for _, def := range []models.FieldDefinition{active, retired} {
		require.NoError(t, e.db.Create(&models.FieldValue{
			FieldDefinitionID: def.ID, UserID: e.userID, EntityID: org.ID,
			Value: json.RawMessage(fmt.Sprintf("%q", def.Key)),
		}).Error)
	}

	w := e.do(http.MethodPut, "/entities/"+org.ID+"/field-values", map[string]any{
		"field_values": []map[string]any{{"field_definition_id": active.ID, "value": "finance"}},
	})
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())

	var retiredValue models.FieldValue
	require.NoError(t, e.db.Where("entity_id = ? AND field_definition_id = ?", org.ID, retired.ID).First(&retiredValue).Error)
	assert.JSONEq(t, `"legacy"`, string(retiredValue.Value), "the retired entity value must survive")
}

func TestBulkUpdatePreservesRetiredValueAndRefusesToClearIt(t *testing.T) {
	db, router := bulkTestRouter(t)
	user := createBulkTestUser(t, db)
	alice := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&alice).Error)
	retired := createLifecycleDefinition(t, db, user.ID, "retired_color")
	retireDefinition(t, db, &retired)
	require.NoError(t, db.Create(&models.FieldValue{
		FieldDefinitionID: retired.ID, UserID: user.ID, EntityID: alice.VCardUID,
		Value: json.RawMessage(`"kept"`),
	}).Error)

	code, result := doBulk(t, router, models.BulkContactOperationInput{
		Action:    "update_fields",
		VCardUIDs: []string{alice.VCardUID},
		Set:       map[string]string{"job_title": "Engineer"},
	})
	require.Equal(t, http.StatusOK, code)
	require.Equal(t, 1, result.Succeeded)
	var value models.FieldValue
	require.NoError(t, db.Where("entity_id = ? AND field_definition_id = ?", alice.VCardUID, retired.ID).First(&value).Error)
	assert.JSONEq(t, `"kept"`, string(value.Value))

	// A retired definition is not in the editable set, so an explicit clear
	// is refused rather than deleting preserved data.
	code, _ = doBulk(t, router, models.BulkContactOperationInput{
		Action:      "update_fields",
		VCardUIDs:   []string{alice.VCardUID},
		CustomClear: []string{retired.ID},
	})
	assert.Equal(t, http.StatusBadRequest, code)
	require.NoError(t, db.Where("entity_id = ? AND field_definition_id = ?", alice.VCardUID, retired.ID).First(&value).Error)
	assert.JSONEq(t, `"kept"`, string(value.Value))
}
