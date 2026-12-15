package controllers

import (
	"bytes"
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"testing"
	"time"

	"mycorrhizal/models"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// setupLifecycleRoutes wires every custom-field lifecycle endpoint on a real
// migrated schema (ADR 0046).
func setupLifecycleRoutes(t *testing.T) (*gorm.DB, *gin.Engine, models.User) {
	t.Helper()
	db, router := setupRouter(t)
	router.POST("/field-definitions", withValidated(func() any { return &models.FieldDefinitionInput{} }), CreateFieldDefinition)
	router.GET("/field-definitions", ListFieldDefinitions)
	router.GET("/field-definitions/:id", GetFieldDefinition)
	router.PUT("/field-definitions/reorder", withValidated(func() any { return &models.FieldDefinitionReorderInput{} }), ReorderFieldDefinitions)
	router.PUT("/field-definitions/:id", withValidated(func() any { return &models.FieldDefinitionInput{} }), UpdateFieldDefinition)
	router.POST("/field-definitions/:id/restore", RestoreFieldDefinition)
	router.DELETE("/field-definitions/:id/purge", PurgeFieldDefinition)
	router.DELETE("/field-definitions/:id", DeleteFieldDefinition)
	router.GET("/contacts/:id/field-values", ListContactFieldValues)
	router.PUT("/contacts/:id/field-values", withValidated(func() any { return &models.ContactFieldValuesInput{} }), ReplaceContactFieldValues)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	return db, router, user
}

func doLifecycle(t *testing.T, router *gin.Engine, method, path string, body any) *httptest.ResponseRecorder {
	t.Helper()
	var buf bytes.Buffer
	if body != nil {
		require.NoError(t, json.NewEncoder(&buf).Encode(body))
	}
	req, _ := http.NewRequest(method, path, &buf)
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	return w
}

func retireDefinition(t *testing.T, db *gorm.DB, def *models.FieldDefinition) {
	t.Helper()
	retiredAt := time.Now().UTC()
	require.NoError(t, db.Model(&models.FieldDefinition{}).Where("id = ?", def.ID).Update("retired_at", retiredAt).Error)
	def.RetiredAt = &retiredAt
}

func createLifecycleDefinition(t *testing.T, db *gorm.DB, userID uint, key string) models.FieldDefinition {
	t.Helper()
	def := createTestDefinition(t, db, userID, key)
	require.NoError(t, db.Create(&def).Error)
	return def
}

// DELETE now retires: the row and its values survive, normal lists hide it,
// GET by id and ?include_retired=true still return it.
func TestDeleteFieldDefinitionRetiresAndKeepsValues(t *testing.T) {
	db, router, user := setupLifecycleRoutes(t)
	models.NewAuditRecorder(db, models.WithSync())
	def := createLifecycleDefinition(t, db, user.ID, "nickname")
	require.NoError(t, db.Create(&models.FieldValue{
		FieldDefinitionID: def.ID, UserID: user.ID, EntityID: "11111111-1111-4111-8111-111111111111",
		Value: json.RawMessage(`"Ada"`),
	}).Error)

	w := doLifecycle(t, router, http.MethodDelete, "/field-definitions/"+def.ID, nil)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())

	var reloaded models.FieldDefinition
	require.NoError(t, db.First(&reloaded, "id = ?", def.ID).Error)
	require.NotNil(t, reloaded.RetiredAt)

	var valueCount int64
	require.NoError(t, db.Model(&models.FieldValue{}).Where("field_definition_id = ?", def.ID).Count(&valueCount).Error)
	assert.EqualValues(t, 1, valueCount, "retire must not cascade to values")

	// Normal list excludes it.
	var list struct {
		FieldDefinitions []models.FieldDefinition `json:"field_definitions"`
		Total            int64                    `json:"total"`
	}
	w = doLifecycle(t, router, http.MethodGet, "/field-definitions", nil)
	require.Equal(t, http.StatusOK, w.Code)
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &list))
	assert.Empty(t, list.FieldDefinitions)
	assert.Zero(t, list.Total)

	// include_retired returns it; GET by id always does.
	w = doLifecycle(t, router, http.MethodGet, "/field-definitions?include_retired=true", nil)
	require.Equal(t, http.StatusOK, w.Code)
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &list))
	require.Len(t, list.FieldDefinitions, 1)
	assert.Equal(t, def.ID, list.FieldDefinitions[0].ID)

	w = doLifecycle(t, router, http.MethodGet, "/field-definitions/"+def.ID, nil)
	require.Equal(t, http.StatusOK, w.Code)

	var event models.AuditEvent
	require.NoError(t, db.Where("entity_type = ? AND operation = ?", models.AuditEntityFieldDefinition, models.AuditOpRetire).First(&event).Error)
	assert.Equal(t, def.ID, event.EntityID)
}

func TestRestoreFieldDefinitionAppendsToActiveOrder(t *testing.T) {
	db, router, user := setupLifecycleRoutes(t)
	models.NewAuditRecorder(db, models.WithSync())
	active := createLifecycleDefinition(t, db, user.ID, "active")
	active.Position = 0
	require.NoError(t, db.Save(&active).Error)
	retired := createLifecycleDefinition(t, db, user.ID, "retired")
	retired.Position = 7
	require.NoError(t, db.Save(&retired).Error)
	retireDefinition(t, db, &retired)

	w := doLifecycle(t, router, http.MethodPost, "/field-definitions/"+retired.ID+"/restore", nil)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())

	var restored models.FieldDefinition
	require.NoError(t, db.First(&restored, "id = ?", retired.ID).Error)
	assert.Nil(t, restored.RetiredAt)
	assert.Equal(t, active.Position+1, restored.Position, "restore appends after the active rows")

	var event models.AuditEvent
	require.NoError(t, db.Where("entity_type = ? AND operation = ?", models.AuditEntityFieldDefinition, models.AuditOpRestore).First(&event).Error)
}

func TestPurgeFieldDefinitionRequiresRetiredAndConfirm(t *testing.T) {
	db, router, user := setupLifecycleRoutes(t)
	models.NewAuditRecorder(db, models.WithSync())
	def := createLifecycleDefinition(t, db, user.ID, "nickname")
	require.NoError(t, db.Create(&models.FieldValue{
		FieldDefinitionID: def.ID, UserID: user.ID, EntityID: "11111111-1111-4111-8111-111111111111",
		Value: json.RawMessage(`"Ada"`),
	}).Error)

	// Purge on an active definition is a checked conflict.
	w := doLifecycle(t, router, http.MethodDelete, "/field-definitions/"+def.ID+"/purge?confirm=nickname", nil)
	assert.Equal(t, http.StatusConflict, w.Code, w.Body.String())
	assert.Contains(t, w.Body.String(), "contact_field_definition_not_retired")

	require.NoError(t, db.Model(&models.FieldDefinition{}).Where("id = ?", def.ID).
		Update("retired_at", time.Now().UTC()).Error)

	// Missing and mismatched confirm are 400 and write nothing.
	for _, query := range []string{"", "?confirm=wrong"} {
		w = doLifecycle(t, router, http.MethodDelete, "/field-definitions/"+def.ID+"/purge"+query, nil)
		assert.Equal(t, http.StatusBadRequest, w.Code, w.Body.String())
		assert.Contains(t, w.Body.String(), "contact_field_definition_confirm_mismatch")
		var count int64
		require.NoError(t, db.Model(&models.FieldDefinition{}).Where("id = ?", def.ID).Count(&count).Error)
		assert.EqualValues(t, 1, count)
	}

	w = doLifecycle(t, router, http.MethodDelete, "/field-definitions/"+def.ID+"/purge?confirm=nickname", nil)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	var body struct {
		ValuesDeleted int64 `json:"values_deleted"`
	}
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &body))
	assert.EqualValues(t, 1, body.ValuesDeleted)

	var defCount, valueCount int64
	require.NoError(t, db.Model(&models.FieldDefinition{}).Where("id = ?", def.ID).Count(&defCount).Error)
	require.NoError(t, db.Model(&models.FieldValue{}).Where("field_definition_id = ?", def.ID).Count(&valueCount).Error)
	assert.Zero(t, defCount)
	assert.Zero(t, valueCount)

	var event models.AuditEvent
	require.NoError(t, db.Where("entity_type = ? AND operation = ? AND entity_id = ?",
		models.AuditEntityFieldDefinition, models.AuditOpPurge, def.ID).First(&event).Error)
	assert.Contains(t, event.BeforeSnapshot, `"value_count":1`)
}

func TestUpdateFieldDefinitionRefusesTypeChangeWithValues(t *testing.T) {
	db, router, user := setupLifecycleRoutes(t)
	def := createLifecycleDefinition(t, db, user.ID, "nickname")
	require.NoError(t, db.Create(&models.FieldValue{
		FieldDefinitionID: def.ID, UserID: user.ID, EntityID: "11111111-1111-4111-8111-111111111111",
		Value: json.RawMessage(`"Ada"`),
	}).Error)

	w := doLifecycle(t, router, http.MethodPut, "/field-definitions/"+def.ID, models.FieldDefinitionInput{
		Label: "Preferred name", Key: "nickname", Type: models.FieldTypeEnum,
		Constraints: models.FieldConstraints{Values: []string{"Ada", "Sam"}},
	})
	assert.Equal(t, http.StatusBadRequest, w.Code, w.Body.String())
	assert.Contains(t, w.Body.String(), "contact_field_definition_shape_immutable")

	var reloaded models.FieldDefinition
	require.NoError(t, db.First(&reloaded, "id = ?", def.ID).Error)
	assert.Equal(t, models.FieldTypeString, reloaded.Type)
}

func TestUpdateFieldDefinitionConstraintWideningAndNarrowing(t *testing.T) {
	db, router, user := setupLifecycleRoutes(t)
	def := createLifecycleDefinition(t, db, user.ID, "nickname")
	five := 5
	def.Constraints = models.FieldConstraints{MaxLength: &five}
	require.NoError(t, db.Save(&def).Error)
	require.NoError(t, db.Create(&models.FieldValue{
		FieldDefinitionID: def.ID, UserID: user.ID, EntityID: "11111111-1111-4111-8111-111111111111",
		Value: json.RawMessage(`"abcdef"`),
	}).Error)

	// Narrowing invalidates the planted value: refused with count, id sample,
	// and never the value itself.
	three := 3
	w := doLifecycle(t, router, http.MethodPut, "/field-definitions/"+def.ID, models.FieldDefinitionInput{
		Label: "Nickname", Key: "nickname", Type: models.FieldTypeString,
		Constraints: models.FieldConstraints{MaxLength: &three},
	})
	assert.Equal(t, http.StatusBadRequest, w.Code, w.Body.String())
	assert.Contains(t, w.Body.String(), "contact_field_definition_constraints_incompatible")
	assert.Contains(t, w.Body.String(), `"incompatible_count":1`)
	assert.Contains(t, w.Body.String(), "11111111-1111-4111-8111-111111111111")
	assert.NotContains(t, w.Body.String(), "abcdef", "the refusal must not echo stored values")

	// Widening is allowed and keeps the value.
	ten := 10
	w = doLifecycle(t, router, http.MethodPut, "/field-definitions/"+def.ID, models.FieldDefinitionInput{
		Label: "Nickname", Key: "nickname", Type: models.FieldTypeString,
		Constraints: models.FieldConstraints{MaxLength: &ten},
	})
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	var valueCount int64
	require.NoError(t, db.Model(&models.FieldValue{}).Where("field_definition_id = ?", def.ID).Count(&valueCount).Error)
	assert.EqualValues(t, 1, valueCount)
}

// Issue #3733: retiring, restoring or re-projecting a vcard:X-... custom-field
// definition changes the card CardDAV serves for every contact with a value
// for it, so the contact revision/ETag must advance through the HTTP lifecycle.
func TestFieldDefinitionProjectionLifecycleBumpsContactETag(t *testing.T) {
	db, router, user := setupLifecycleRoutes(t)
	models.NewAuditRecorder(db, models.WithSync())
	def := createTestDefinition(t, db, user.ID, "club")
	def.Projection = "vcard:X-CLUB"
	require.NoError(t, db.Create(&def).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Ada"}
	require.NoError(t, db.Create(&contact).Error)
	require.NoError(t, db.Create(&models.FieldValue{
		FieldDefinitionID: def.ID, UserID: user.ID, EntityID: contact.VCardUID,
		Value: json.RawMessage(`"Chess"`),
	}).Error)

	readStamp := func() (int64, string) {
		var s struct {
			Revision int64
			ETag     string `gorm:"column:etag"`
		}
		require.NoError(t, db.Table("contacts").Select("revision", "etag").Where("id = ?", contact.ID).Scan(&s).Error)
		return s.Revision, s.ETag
	}
	rev, etag := readStamp()
	assert.Equal(t, fmt.Sprintf("e-%d-%d", contact.ID, rev), etag)

	w := doLifecycle(t, router, http.MethodDelete, "/field-definitions/"+def.ID, nil)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	afterRev, afterETag := readStamp()
	assert.Equal(t, rev+1, afterRev, "retiring must bump the contact revision")
	assert.Equal(t, fmt.Sprintf("e-%d-%d", contact.ID, afterRev), afterETag)

	rev = afterRev
	w = doLifecycle(t, router, http.MethodPost, "/field-definitions/"+def.ID+"/restore", nil)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	afterRev, afterETag = readStamp()
	assert.Equal(t, rev+1, afterRev, "restoring must bump the contact revision")
	assert.Equal(t, fmt.Sprintf("e-%d-%d", contact.ID, afterRev), afterETag)

	rev = afterRev
	w = doLifecycle(t, router, http.MethodPut, "/field-definitions/"+def.ID, models.FieldDefinitionInput{
		Label: def.Label, Key: def.Key, Type: def.Type, Projection: "vcard:X-CLUB-2", Sensitivity: models.RelationshipSensitivityNormal,
	})
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	afterRev, afterETag = readStamp()
	assert.Equal(t, rev+1, afterRev, "changing the projection must bump the contact revision")
	assert.Equal(t, fmt.Sprintf("e-%d-%d", contact.ID, afterRev), afterETag)

	rev = afterRev
	w = doLifecycle(t, router, http.MethodPut, "/field-definitions/"+def.ID, models.FieldDefinitionInput{
		Label: def.Label, Key: def.Key, Type: def.Type, Projection: "vcard:X-CLUB-2", Sensitivity: models.RelationshipSensitivityPrivate,
	})
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	afterRev, _ = readStamp()
	assert.Equal(t, rev+1, afterRev, "a sensitivity change that removes the sync property must bump the contact revision")
}

func TestUpdateRetiredFieldDefinitionRefused(t *testing.T) {
	db, router, user := setupLifecycleRoutes(t)
	def := createLifecycleDefinition(t, db, user.ID, "nickname")
	retireDefinition(t, db, &def)

	w := doLifecycle(t, router, http.MethodPut, "/field-definitions/"+def.ID, models.FieldDefinitionInput{
		Label: "Changed", Key: "nickname", Type: models.FieldTypeString,
	})
	assert.Equal(t, http.StatusConflict, w.Code, w.Body.String())
	assert.Contains(t, w.Body.String(), "contact_field_definition_retired")

	var reloaded models.FieldDefinition
	require.NoError(t, db.First(&reloaded, "id = ?", def.ID).Error)
	assert.Equal(t, def.Label, reloaded.Label)
}

func TestCreateWithRetiredKeyNamesRetiredDefinition(t *testing.T) {
	db, router, user := setupLifecycleRoutes(t)
	def := createLifecycleDefinition(t, db, user.ID, "nickname")
	retireDefinition(t, db, &def)

	w := doLifecycle(t, router, http.MethodPost, "/field-definitions", models.FieldDefinitionInput{
		Label: "Nickname again", Key: "nickname", Type: models.FieldTypeString,
	})
	assert.Equal(t, http.StatusConflict, w.Code, w.Body.String())
	assert.Contains(t, w.Body.String(), `"retired":true`)
	assert.Contains(t, w.Body.String(), def.ID)
}

func TestReorderFieldDefinitionsActiveOnly(t *testing.T) {
	db, router, user := setupLifecycleRoutes(t)
	a := createLifecycleDefinition(t, db, user.ID, "a")
	b := createLifecycleDefinition(t, db, user.ID, "b")
	c := createLifecycleDefinition(t, db, user.ID, "c")
	retireDefinition(t, db, &c)

	w := doLifecycle(t, router, http.MethodPut, "/field-definitions/reorder", models.FieldDefinitionReorderInput{Order: []string{b.ID, a.ID}})
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())

	// Including the retired row in the active set is a 400.
	w = doLifecycle(t, router, http.MethodPut, "/field-definitions/reorder", models.FieldDefinitionReorderInput{Order: []string{a.ID, b.ID, c.ID}})
	assert.Equal(t, http.StatusBadRequest, w.Code, w.Body.String())
}

func TestFieldValuesIncludeRetired(t *testing.T) {
	db, router, user := setupLifecycleRoutes(t)
	contact := models.Contact{UserID: user.ID, Firstname: "Ada"}
	require.NoError(t, db.Create(&contact).Error)
	active := createLifecycleDefinition(t, db, user.ID, "active")
	retired := createLifecycleDefinition(t, db, user.ID, "retired")
	retireDefinition(t, db, &retired)
	for _, def := range []models.FieldDefinition{active, retired} {
		require.NoError(t, db.Create(&models.FieldValue{
			FieldDefinitionID: def.ID, UserID: user.ID, EntityID: contact.VCardUID,
			Value: json.RawMessage(`"kept"`),
		}).Error)
	}

	var list struct {
		FieldValues []models.FieldValue `json:"field_values"`
	}
	w := doLifecycle(t, router, http.MethodGet, fmt.Sprintf("/contacts/%d/field-values", contact.ID), nil)
	require.Equal(t, http.StatusOK, w.Code)
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &list))
	require.Len(t, list.FieldValues, 1)
	assert.Equal(t, active.ID, list.FieldValues[0].FieldDefinitionID)

	w = doLifecycle(t, router, http.MethodGet, fmt.Sprintf("/contacts/%d/field-values?include_retired=true", contact.ID), nil)
	require.Equal(t, http.StatusOK, w.Code)
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &list))
	assert.Len(t, list.FieldValues, 2)
}

func TestLifecycleCrossAccountIsAlways404(t *testing.T) {
	db, router, _ := setupLifecycleRoutes(t)
	other := models.User{Username: "lifecycle-other", Password: "password123", Email: "lifecycle-other@example.com"}
	require.NoError(t, db.Create(&other).Error)
	def := createLifecycleDefinition(t, db, other.ID, "not_yours")
	retireDefinition(t, db, &def)

	for _, tc := range []struct{ method, path string }{
		{http.MethodDelete, "/field-definitions/" + def.ID},
		{http.MethodPost, "/field-definitions/" + def.ID + "/restore"},
		{http.MethodDelete, "/field-definitions/" + def.ID + "/purge?confirm=not_yours"},
	} {
		w := doLifecycle(t, router, tc.method, tc.path, nil)
		assert.Equal(t, http.StatusNotFound, w.Code, "%s %s", tc.method, tc.path)
	}
}
