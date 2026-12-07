package controllers

import (
	"bytes"
	"encoding/json"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"
	"net/http"
	"net/http/httptest"
	"strconv"
	"testing"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// TestCustomFieldsRealMigratedSchema is the real-DB check for T6
// (T6): the ticket's own trap
// is that AutoMigrate-based tests cannot see a schema mismatch between the
// Go struct tags and the hand-written migration SQL (the recurring bug class
// behind ContactSyncLink.ETag). This test runs the FieldDefinition/FieldValue
// handlers against a database.InitDB-migrated real file database, round-
// tripping a definition + a typed value through the HTTP surface, and
// pinning the FK cascade that AutoMigrate does not replicate.
func TestCustomFieldsRealMigratedSchema(t *testing.T) {
	db := dbtest.New(t)

	user := models.User{Username: "realdbtester", Password: "password123!A", Email: "realdb@example.com"}
	require.NoError(t, db.Create(&user).Error)

	contact := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&contact).Error)

	gin.SetMode(gin.ReleaseMode)
	router := gin.Default()
	router.Use(func(c *gin.Context) {
		c.Set("db", db)
		c.Set("userID", user.ID)
		c.Next()
	})
	router.POST("/field-definitions", withValidated(func() any { return &models.FieldDefinitionInput{} }), CreateFieldDefinition)
	router.GET("/contacts/:id/field-values", ListContactFieldValues)
	router.PUT("/contacts/:id/field-values", withValidated(func() any { return &models.ContactFieldValuesInput{} }), ReplaceContactFieldValues)
	router.DELETE("/field-definitions/:id/purge", PurgeFieldDefinition)
	router.DELETE("/field-definitions/:id", DeleteFieldDefinition)

	doJSON := func(method, path string, body any) *httptest.ResponseRecorder {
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

	// Create a Multi enum definition through the real HTTP surface.
	createResp := doJSON("POST", "/field-definitions", models.FieldDefinitionInput{
		Label:      "Pronouns",
		Key:        "pronouns",
		Type:       models.FieldTypeEnum,
		Projection: "vcard:X-PRONOUNS",
		Constraints: models.FieldConstraints{
			Values: []string{"she/her", "he/him", "they/them"},
			Multi:  true,
		},
	})
	require.Equal(t, http.StatusCreated, createResp.Code, createResp.Body.String())
	var created struct {
		FieldDefinition models.FieldDefinition `json:"field_definition"`
	}
	require.NoError(t, json.Unmarshal(createResp.Body.Bytes(), &created))
	defID := created.FieldDefinition.ID
	require.NotEmpty(t, defID)

	// Set a Multi value; the column-name derivation (field_definitions.* /
	// field_values.*) is what this real-DB test exists to catch.
	putResp := doJSON("PUT", "/contacts/"+strconv.Itoa(int(contact.ID))+"/field-values", models.ContactFieldValuesInput{
		FieldValues: []models.FieldValueInput{
			{FieldDefinitionID: defID, Value: json.RawMessage(`["she/her","they/them"]`)},
		},
	})
	require.Equal(t, http.StatusOK, putResp.Code, putResp.Body.String())

	// Read it back.
	getResp := doJSON("GET", "/contacts/"+strconv.Itoa(int(contact.ID))+"/field-values", nil)
	require.Equal(t, http.StatusOK, getResp.Code)
	var list struct {
		FieldValues []models.FieldValue `json:"field_values"`
	}
	require.NoError(t, json.Unmarshal(getResp.Body.Bytes(), &list))
	require.Len(t, list.FieldValues, 1)
	assert.Equal(t, defID, list.FieldValues[0].FieldDefinitionID)
	assert.JSONEq(t, `["she/her","they/them"]`, string(list.FieldValues[0].Value))

	// A secret-sensitivity definition round-trips through the internal API
	// (owner's own data) but its value is kept out of the vCard projection
	// (projectCustomFields filters sensitivity='normal' in the query) — both
	// halves of the ticket's "respect sensitivity" requirement.
	secretResp := doJSON("POST", "/field-definitions", models.FieldDefinitionInput{
		Label:       "HIV Status",
		Key:         "hiv_status",
		Type:        models.FieldTypeString,
		Projection:  "vcard:X-HIV-STATUS",
		Sensitivity: models.RelationshipSensitivitySecret,
	})
	require.Equal(t, http.StatusCreated, secretResp.Code, secretResp.Body.String())
	var secretCreated struct {
		FieldDefinition models.FieldDefinition `json:"field_definition"`
	}
	require.NoError(t, json.Unmarshal(secretResp.Body.Bytes(), &secretCreated))

	putSecret := doJSON("PUT", "/contacts/"+strconv.Itoa(int(contact.ID))+"/field-values", models.ContactFieldValuesInput{
		FieldValues: []models.FieldValueInput{
			{FieldDefinitionID: secretCreated.FieldDefinition.ID, Value: json.RawMessage(`"positive"`)},
		},
	})
	require.Equal(t, http.StatusOK, putSecret.Code, putSecret.Body.String())

	var storedSecret models.FieldValue
	require.NoError(t, db.Where("field_definition_id = ?", secretCreated.FieldDefinition.ID).First(&storedSecret).Error)
	assert.Equal(t, `"positive"`, string(storedSecret.Value), "the internal API stores and returns the secret value")

	record := models.RecordForContact(&contact, "", db)
	for _, prop := range record.Passthrough.VCard {
		assert.NotEqual(t, "X-HIV-STATUS", prop.Name, "a secret-sensitivity field must not project to vCard")
	}

	// ADR 0046: DELETE retires, preserving values. Purge is the only path that
	// fires the real ON DELETE CASCADE from the hand-written migration (which
	// AutoMigrate does not replicate) and removes the values too.
	// Re-plant a value for this definition: the secret PUT above replaced the
	// full value set.
	require.NoError(t, db.Create(&models.FieldValue{
		FieldDefinitionID: defID, UserID: user.ID, EntityID: contact.VCardUID,
		Value: json.RawMessage(`["she/her"]`),
	}).Error)
	delResp := doJSON("DELETE", "/field-definitions/"+defID, nil)
	require.Equal(t, http.StatusOK, delResp.Code, delResp.Body.String())
	var retained int64
	require.NoError(t, db.Model(&models.FieldValue{}).Where("field_definition_id = ?", defID).Count(&retained).Error)
	assert.EqualValues(t, 1, retained, "retire keeps the field values")

	purgeResp := doJSON("DELETE", "/field-definitions/"+defID+"/purge?confirm=pronouns", nil)
	require.Equal(t, http.StatusOK, purgeResp.Code, purgeResp.Body.String())
	var orphanCount int64
	require.NoError(t, db.Model(&models.FieldValue{}).Where("field_definition_id = ?", defID).Count(&orphanCount).Error)
	assert.Zero(t, orphanCount, "FieldValues cascade-delete with their definition on the real schema")
}
