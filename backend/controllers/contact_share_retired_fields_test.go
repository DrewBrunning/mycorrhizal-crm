package controllers

import (
	"encoding/json"
	"net/http"
	"testing"
	"time"

	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// ADR 0046 decision 6: a contact share is an outward projection, so a retired
// custom field must not cross even when the custom-fields section is selected.
func TestContactShareExcludesRetiredCustomField(t *testing.T) {
	db, cfg, sender, recipient, _ := newContactShareFixtures(t)
	contact := models.Contact{UserID: sender.ID, Firstname: "Alice", Lastname: "Anderson"}
	require.NoError(t, db.Create(&contact).Error)
	active := models.FieldDefinition{
		UserID: sender.ID, Label: "Active", Key: "active", Target: models.FieldDefinitionTargetContact,
		Type: models.FieldTypeText, Projection: "vcard:X-ACTIVE-FIELD", Sensitivity: "normal",
	}
	retired := models.FieldDefinition{
		UserID: sender.ID, Label: "Retired", Key: "retired", Target: models.FieldDefinitionTargetContact,
		Type: models.FieldTypeText, Projection: "vcard:X-RETIRED-FIELD", Sensitivity: "normal",
	}
	require.NoError(t, db.Create(&active).Error)
	require.NoError(t, db.Create(&retired).Error)
	require.NoError(t, db.Model(&models.FieldDefinition{}).Where("id = ?", retired.ID).
		Update("retired_at", time.Now().UTC()).Error)
	for _, def := range []models.FieldDefinition{active, retired} {
		require.NoError(t, db.Create(&models.FieldValue{
			FieldDefinitionID: def.ID, UserID: sender.ID, EntityID: contact.VCardUID,
			Value: json.RawMessage(`"visible"`),
		}).Error)
	}

	router := contactShareRouterFor(db, cfg, sender.ID)
	w := doJSON(t, router, http.MethodPost, "/contact-shares", models.ContactShareInput{
		ToUserID: recipient.ID, VCardUID: contact.VCardUID,
		Sections: []string{models.SectionCustomFields},
	})
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	var share models.ContactShare
	require.NoError(t, db.Where("from_user_id = ? AND to_user_id = ?", sender.ID, recipient.ID).First(&share).Error)
	raw, err := json.Marshal(decodeSharePayloadCard(t, share.Payload))
	require.NoError(t, err)
	assert.Contains(t, string(raw), "X-ACTIVE-FIELD")
	assert.NotContains(t, string(raw), "X-RETIRED-FIELD")
}
