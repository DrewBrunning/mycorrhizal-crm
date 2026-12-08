package controllers

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"testing"
	"time"

	"mycorrhizal/contactmodel"
	"mycorrhizal/models"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// ADR 0046 decision 6: retired definitions are absent from contact/entity CSV,
// vCard and JSContact; restoring them brings the value back.
func TestExportSurfacesExcludeRetiredCustomFields(t *testing.T) {
	db, router := setupRouter(t)
	router.GET("/export", ExportData)
	router.GET("/export/vcf", func(c *gin.Context) { ExportContactsAsVCF(c, t.TempDir()) })
	router.GET("/export/jscontact", ExportContactsAsJSContact)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Ada", Lastname: "Lovelace"}
	require.NoError(t, db.Create(&contact).Error)

	active := models.FieldDefinition{
		UserID: user.ID, Label: "Active Label", Key: "active_field", Target: models.FieldDefinitionTargetContact,
		Type: models.FieldTypeText, Projection: "vcard:X-ACTIVE-FIELD", Sensitivity: "normal",
	}
	retired := models.FieldDefinition{
		UserID: user.ID, Label: "Retired Label", Key: "retired_field", Target: models.FieldDefinitionTargetContact,
		Type: models.FieldTypeText, Projection: "vcard:X-RETIRED-FIELD", Sensitivity: "normal",
	}
	require.NoError(t, db.Create(&active).Error)
	require.NoError(t, db.Create(&retired).Error)
	require.NoError(t, db.Model(&models.FieldDefinition{}).Where("id = ?", retired.ID).
		Update("retired_at", time.Now().UTC()).Error)
	for _, def := range []models.FieldDefinition{active, retired} {
		require.NoError(t, db.Create(&models.FieldValue{
			FieldDefinitionID: def.ID, UserID: user.ID, EntityID: contact.VCardUID,
			Value: json.RawMessage(`"` + def.Key + `-value"`),
		}).Error)
	}

	org := models.Entity{UserID: user.ID, Kind: models.EntityKindOrganisation, Name: "Acme", Sensitivity: "normal"}
	require.NoError(t, org.SetCore(&models.OrganisationCore{Organization: contactmodel.Organization{Name: "Acme"}}))
	require.NoError(t, db.Create(&org).Error)
	retiredEntityDef := models.FieldDefinition{
		UserID: user.ID, Label: "Retired Entity", Key: "retired_entity_field", Target: models.FieldDefinitionTargetOrganisation,
		Type: models.FieldTypeText, Projection: "internal-only", Sensitivity: "normal",
	}
	require.NoError(t, db.Create(&retiredEntityDef).Error)
	require.NoError(t, db.Model(&models.FieldDefinition{}).Where("id = ?", retiredEntityDef.ID).
		Update("retired_at", time.Now().UTC()).Error)
	require.NoError(t, db.Create(&models.FieldValue{
		FieldDefinitionID: retiredEntityDef.ID, UserID: user.ID, EntityID: org.ID,
		Value: json.RawMessage(`"retired-entity-value"`),
	}).Error)

	get := func(path string) string {
		req, _ := http.NewRequest(http.MethodGet, path, nil)
		w := httptest.NewRecorder()
		router.ServeHTTP(w, req)
		require.Equal(t, http.StatusOK, w.Code, path)
		return w.Body.String()
	}

	csv := get("/export")
	assert.Contains(t, csv, "Active Label")
	assert.Contains(t, csv, "active_field-value")
	assert.NotContains(t, csv, "Retired Label")
	assert.NotContains(t, csv, "retired_field-value")
	assert.NotContains(t, csv, "retired_entity_field")
	assert.NotContains(t, csv, "retired-entity-value")

	vcf := get("/export/vcf")
	assert.Contains(t, vcf, "X-ACTIVE-FIELD")
	assert.NotContains(t, vcf, "X-RETIRED-FIELD")

	jscontact := get("/export/jscontact")
	assert.NotContains(t, jscontact, "X-RETIRED-FIELD")

	// Restore re-admits the value to every projection.
	require.NoError(t, db.Model(&models.FieldDefinition{}).Where("id = ?", retired.ID).Update("retired_at", nil).Error)
	vcf = get("/export/vcf")
	assert.Contains(t, vcf, "X-RETIRED-FIELD")
	jscontact = get("/export/jscontact")
	assert.Contains(t, jscontact, "X-RETIRED-FIELD")
}
