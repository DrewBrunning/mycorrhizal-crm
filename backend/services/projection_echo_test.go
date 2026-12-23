package services

// GHSA-vc54-fx27-hrjw: hobby-preference and vcard:X- custom-field projections
// must not be stored by the server-side read-modify-write paths either (the
// REST/MCP full-overwrite PUT and wedding sync), and the startup backfill strips
// copies already stored.

import (
	"context"
	"encoding/json"
	"strings"
	"testing"

	"mycorrhizal/config"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

func seedProjectionEcho(t *testing.T, db *gorm.DB) (models.User, models.Contact, models.Preference, models.FieldDefinition) {
	t.Helper()
	u := models.User{Username: "proj", Password: "password123", Email: "proj@example.com"}
	require.NoError(t, db.Create(&u).Error)
	c := models.Contact{UserID: u.ID, Firstname: "Ada"}
	require.NoError(t, db.Create(&c).Error)
	pref := models.Preference{
		UserID: u.ID, EntityID: c.VCardUID, Category: models.PreferenceCategoryHobby,
		Value: "Bouldering", Sensitivity: models.RelationshipSensitivityNormal,
	}
	require.NoError(t, db.Create(&pref).Error)
	def := models.FieldDefinition{
		UserID: u.ID, Label: "Shoe size", Key: "shoe_size", Target: "contact", Type: "number",
		Projection: "vcard:X-SHOE-SIZE", Sensitivity: models.RelationshipSensitivityNormal,
	}
	require.NoError(t, db.Create(&def).Error)
	require.NoError(t, db.Create(&models.FieldValue{
		FieldDefinitionID: def.ID, UserID: u.ID, EntityID: c.VCardUID, Value: json.RawMessage(`42`),
	}).Error)
	return u, c, pref, def
}

func storedProjectionCopies(t *testing.T, db *gorm.DB, id uint) (hobbies, props []string) {
	t.Helper()
	var c models.Contact
	require.NoError(t, db.Unscoped().First(&c, id).Error)
	for _, pi := range c.Card.PersonalInfo {
		hobbies = append(hobbies, pi.Value)
	}
	for _, p := range c.Passthrough.VCard {
		props = append(props, strings.ToUpper(p.Name))
	}
	return hobbies, props
}

func TestUpdateContactFromRecord_EchoedPreferenceAndFieldAreNotStored(t *testing.T) {
	db := dbtest.New(t)
	u, c, _, _ := seedProjectionEcho(t, db)
	read := models.RecordForContact(&c, "", db)
	require.NotEmpty(t, read.Card.PersonalInfo, "precondition: the owner read carries the hobby projection")
	require.NotEmpty(t, read.Passthrough.VCard, "precondition: the owner read carries the field projection")
	// A number field projects as 42; a vCard round trip returns the text "42".
	read.Passthrough.VCard[0].Value = json.RawMessage(`"42"`)

	_, appErr := UpdateContactFromRecord(context.Background(), db, config.Config{}, u.ID, c.ID, "",
		models.ContactRecordInput{Card: read.Card, CRM: read.Envelope, Passthrough: read.Passthrough}, ContactUpdateOptions{})
	require.Nil(t, appErr)
	hobbies, props := storedProjectionCopies(t, db, c.ID)
	assert.NotContains(t, hobbies, "Bouldering")
	assert.NotContains(t, props, "X-SHOE-SIZE")
}

func TestSyncWeddingFromLifeEvent_DoesNotStoreProjectedPreferenceOrField(t *testing.T) {
	db := dbtest.New(t)
	u, c, _, _ := seedProjectionEcho(t, db)
	require.NoError(t, SyncWeddingFromLifeEvent(db, u.ID, c.VCardUID, partialDate(2009, 8, 16)))
	hobbies, props := storedProjectionCopies(t, db, c.ID)
	assert.NotContains(t, hobbies, "Bouldering")
	assert.NotContains(t, props, "X-SHOE-SIZE")
}
