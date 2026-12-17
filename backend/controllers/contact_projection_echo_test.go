package controllers

// GHSA-vc54-fx27-hrjw: the full-overwrite PUT /contacts/:id must not store the
// read-time RELATED, hobby and vcard:X- projections a client echoes back, and
// must fail closed when a projection lookup fails.

import (
	"encoding/json"
	"net/http"
	"strconv"
	"strings"
	"testing"

	"mycorrhizal/contactmodel"
	"mycorrhizal/internal/logtest"
	"mycorrhizal/models"

	"github.com/google/uuid"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

func seedEchoContact(t *testing.T, db *gorm.DB, userID uint) models.Contact {
	t.Helper()
	a := models.Contact{UserID: userID, Firstname: "Ada"}
	b := models.Contact{UserID: userID, Firstname: "Byron"}
	require.NoError(t, db.Create(&a).Error)
	require.NoError(t, db.Create(&b).Error)
	require.NoError(t, db.Create(&models.RelationshipEdge{
		ID: uuid.NewString(), UserID: userID, SourceID: a.VCardUID, TargetID: b.VCardUID,
		Type: "parent_of", Directional: true,
		Status: models.RelationshipStatusConfirmed, Sensitivity: models.RelationshipSensitivityNormal,
	}).Error)
	require.NoError(t, db.Create(&models.Preference{
		UserID: userID, EntityID: a.VCardUID, Category: models.PreferenceCategoryHobby,
		Value: "Bouldering", Sensitivity: models.RelationshipSensitivityNormal,
	}).Error)
	def := models.FieldDefinition{
		UserID: userID, Label: "Shoe size", Key: "shoe_size", Target: "contact", Type: "number",
		Projection: "vcard:X-SHOE-SIZE", Sensitivity: models.RelationshipSensitivityNormal,
	}
	require.NoError(t, db.Create(&def).Error)
	require.NoError(t, db.Create(&models.FieldValue{
		FieldDefinitionID: def.ID, UserID: userID, EntityID: a.VCardUID, Value: json.RawMessage(`42`),
	}).Error)
	return a
}

func TestUpdateContact_EchoedProjectionsAreNotStored(t *testing.T) {
	db, router := setupRouter(t)
	var user models.User
	require.NoError(t, db.First(&user).Error)
	router.PUT("/contacts/:id", withValidated(func() any { return &models.ContactRecordInput{} }), UpdateContact)
	a := seedEchoContact(t, db, user.ID)

	read := models.RecordForContact(&a, "", db)
	require.NotEmpty(t, read.Card.RelatedTo, "precondition: the read carries RELATED")
	require.NotEmpty(t, read.Card.PersonalInfo, "precondition: the read carries the hobby")
	require.NotEmpty(t, read.Passthrough.VCard, "precondition: the read carries the X- field")
	read.Passthrough.VCard[0].Value = json.RawMessage(`"42"`) // vCard round trip returns text

	w := putJSON(t, router, "/contacts/"+strconv.Itoa(int(a.ID)),
		models.ContactRecordInput{Card: read.Card, CRM: read.Envelope, Passthrough: read.Passthrough})
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())

	var stored models.Contact
	require.NoError(t, db.First(&stored, a.ID).Error)
	assert.Empty(t, stored.Card.RelatedTo)
	for _, pi := range stored.Card.PersonalInfo {
		assert.NotEqual(t, "Bouldering", pi.Value)
	}
	for _, p := range stored.Passthrough.VCard {
		assert.NotEqual(t, "X-SHOE-SIZE", strings.ToUpper(p.Name))
	}
}

func TestUpdateContact_AbortsWhenAnEchoLookupFails(t *testing.T) {
	for _, table := range []string{"relationship_edges", "preferences", "field_values"} {
		t.Run(table, func(t *testing.T) {
			db, router := setupRouter(t)
			logtest.AllowWarnings(t, "a failed projection lookup is logged as the request error under test")
			var user models.User
			require.NoError(t, db.First(&user).Error)
			router.PUT("/contacts/:id", withValidated(func() any { return &models.ContactRecordInput{} }), UpdateContact)
			a := models.Contact{UserID: user.ID, Firstname: "Ada"}
			require.NoError(t, db.Create(&a).Error)
			rec := models.RecordForContact(&a, "", nil)
			rec.Card.RelatedTo = []contactmodel.Relation{{Target: "urn:uuid:7a1b2c3d-4e5f-4a6b-8c7d-9e0f1a2b3c4d", Relations: []string{"friend"}}}
			rec.Card.PersonalInfo = []contactmodel.PersonalInfo{{ID: "pi1", Kind: "hobby", Value: "Origami"}}
			rec.Passthrough.VCard = []contactmodel.JCardProp{{Name: "X-IMPORTED", Type: "text", Value: json.RawMessage(`"yes"`)}}
			models.ApplyRecordToContact(&a, rec, "")
			require.NoError(t, db.Save(&a).Error)
			read := models.RecordForContact(&a, "", nil)
			require.NoError(t, db.Exec("DROP TABLE "+table).Error)

			w := putJSON(t, router, "/contacts/"+strconv.Itoa(int(a.ID)),
				models.ContactRecordInput{Card: read.Card, CRM: read.Envelope, Passthrough: read.Passthrough})
			assert.GreaterOrEqual(t, w.Code, 500, "a failed %s lookup must abort the write: %s", table, w.Body.String())
		})
	}
}
