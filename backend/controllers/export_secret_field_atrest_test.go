package controllers

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"

	"mycorrhizal/atrest"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// Issue #3728: the CSV export is a deliberate full-fidelity owner backup, so
// a secret custom-field value stored encrypted at rest must still leave the
// export as plaintext (not ciphertext).
func TestExportCSV_SecretCustomFieldStoredEncryptedButExportedPlaintext(t *testing.T) {
	db, router := setupRouter(t)
	router.GET("/export", ExportData)
	kek := make([]byte, 32)
	for i := range kek {
		kek[i] = byte(0x71 + i)
	}
	require.NoError(t, atrest.Initialize(db, kek))
	t.Cleanup(atrest.ResetForTest)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Ada", Lastname: "Lovelace"}
	require.NoError(t, db.Create(&contact).Error)

	contactDef := models.FieldDefinition{
		UserID: user.ID, Label: "Secret contact field", Key: "secret_contact_field",
		Target: models.FieldDefinitionTargetContact, Type: models.FieldTypeString,
		Projection: "internal-only", Sensitivity: models.RelationshipSensitivitySecret,
	}
	require.NoError(t, db.Create(&contactDef).Error)
	contactVal := models.FieldValue{
		FieldDefinitionID: contactDef.ID, UserID: user.ID, EntityID: contact.VCardUID,
		Value: json.RawMessage(`"csv-secret-contact-value"`),
	}
	require.NoError(t, db.Create(&contactVal).Error)
	var rawContact string
	require.NoError(t, db.Raw("SELECT value FROM field_values WHERE id = ?", contactVal.ID).Scan(&rawContact).Error)
	require.True(t, strings.HasPrefix(rawContact, "encv1:"), "the secret contact value must be ciphertext at rest")

	entity := models.Entity{UserID: user.ID, Kind: models.EntityKindOrganisation, Name: "Acme"}
	require.NoError(t, db.Create(&entity).Error)
	entityDef := models.FieldDefinition{
		UserID: user.ID, Label: "Secret entity field", Key: "secret_entity_field",
		Target: models.FieldDefinitionTargetOrganisation, Type: models.FieldTypeString,
		Projection: "internal-only", Sensitivity: models.RelationshipSensitivitySecret,
	}
	require.NoError(t, db.Create(&entityDef).Error)
	entityVal := models.FieldValue{
		FieldDefinitionID: entityDef.ID, UserID: user.ID, EntityID: entity.ID,
		Value: json.RawMessage(`"csv-secret-entity-value"`),
	}
	require.NoError(t, db.Create(&entityVal).Error)
	var rawEntity string
	require.NoError(t, db.Raw("SELECT value FROM field_values WHERE id = ?", entityVal.ID).Scan(&rawEntity).Error)
	require.True(t, strings.HasPrefix(rawEntity, "encv1:"), "the secret entity value must be ciphertext at rest")

	req, _ := http.NewRequest(http.MethodGet, "/export", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	body := w.Body.String()
	assert.Contains(t, body, "csv-secret-contact-value", "the CSV export must decrypt secret contact values")
	assert.Contains(t, body, "csv-secret-entity-value", "the CSV export must decrypt secret entity values")
	assert.NotContains(t, body, "encv1:")
}
