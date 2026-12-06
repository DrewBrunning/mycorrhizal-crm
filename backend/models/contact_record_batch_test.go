package models

import (
	"encoding/json"
	"fmt"
	"testing"

	"mycorrhizal/contactmodel"
	"mycorrhizal/internal/dbtest"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// TestRecordsForContactsForSync_MatchesPerContactRecord pins the batch
// projection (issue #3309) to the single-contact path field for field. The
// two must stay identical, including sensitivity filtering and the existing
// Card/passthrough de-duplication.
func TestRecordsForContactsForSync_MatchesPerContactRecord(t *testing.T) {
	db := dbtest.New(t)
	photoDir := t.TempDir()

	user := User{Username: "batch-records", Password: "password123!A", Email: "batch-records@example.com"}
	require.NoError(t, db.Create(&user).Error)

	contacts := make([]Contact, 3)
	for i := range contacts {
		contacts[i] = Contact{UserID: user.ID, Firstname: fmt.Sprintf("Person%d", i), Lastname: "Example"}
		require.NoError(t, db.Create(&contacts[i]).Error)
	}

	// Two relationships, one normal and one private: the sync view must include
	// the first and withhold the second.
	makeEdge := func(sensitivity, typ string) {
		require.NoError(t, db.Create(&RelationshipEdge{
			UserID: user.ID, SourceID: contacts[0].VCardUID, TargetID: contacts[1].VCardUID,
			Type: typ, Directional: true, Source: RelationshipSourceUserConfirmed,
			Confidence: 1, Status: RelationshipStatusConfirmed, Sensitivity: sensitivity,
		}).Error)
	}
	makeEdge(RelationshipSensitivityNormal, "parent_of")
	makeEdge(RelationshipSensitivityPrivate, "friend_of")

	tag := Tag{UserID: user.ID, Name: "Book club"}
	require.NoError(t, db.Create(&tag).Error)
	require.NoError(t, db.Create(&ContactTag{UserID: user.ID, TagID: tag.ID, ContactVCardUID: contacts[0].VCardUID}).Error)

	level := "high"
	require.NoError(t, db.Create(&Preference{
		UserID: user.ID, EntityID: contacts[0].VCardUID, Category: PreferenceCategoryHobby,
		Value: "Piano", Level: &level, Sensitivity: RelationshipSensitivityNormal,
	}).Error)
	require.NoError(t, db.Create(&Preference{
		UserID: user.ID, EntityID: contacts[0].VCardUID, Category: PreferenceCategoryHobby,
		Value: "Secret hobby", Sensitivity: RelationshipSensitivityPrivate,
	}).Error)
	require.NoError(t, db.Create(&Preference{
		UserID: user.ID, EntityID: contacts[0].VCardUID, Category: PreferenceCategoryHobby,
		Value: "Piano dislike", Key: PreferenceKeyDislike, Sensitivity: RelationshipSensitivityNormal,
	}).Error)

	def := FieldDefinition{
		UserID: user.ID, Label: "Loyalty number", Key: "loyalty", Target: "contact", Type: FieldTypeString,
		Projection: "vcard:X-LOYALTY", Sensitivity: RelationshipSensitivityNormal,
	}
	require.NoError(t, db.Create(&def).Error)
	require.NoError(t, db.Create(&FieldValue{
		UserID: user.ID, EntityID: contacts[0].VCardUID, FieldDefinitionID: def.ID,
		Value: json.RawMessage(`"A-123"`),
	}).Error)

	org := Entity{UserID: user.ID, Kind: EntityKindOrganisation, Name: "Acme", Sensitivity: RelationshipSensitivityNormal}
	require.NoError(t, org.SetCore(&OrganisationCore{Organization: contactmodel.Organization{Name: "Acme"}}))
	require.NoError(t, db.Create(&org).Error)
	require.NoError(t, db.Create(&ContactEntityLink{
		UserID: user.ID, ContactVCardUID: contacts[0].VCardUID, EntityID: org.ID, Kind: org.Kind,
		Role: "employee", IsPrimary: true, Sensitivity: RelationshipSensitivityNormal,
	}).Error)

	perContact := make([]*contactmodel.Record, len(contacts))
	for i := range contacts {
		perContact[i] = RecordForContactForSync(&contacts[i], photoDir, db)
	}
	batched := RecordsForContactsForSync(contacts, photoDir, db)
	require.Len(t, batched, len(contacts))
	for i := range perContact {
		require.Equal(t, perContact[i], batched[i], "contact %d must match the per-contact record", i)
	}

	// Guard the sensitivity half explicitly: the private edge and hobby never
	// appear in the sync view.
	body, err := json.Marshal(batched[0])
	require.NoError(t, err)
	assert.NotContains(t, string(body), "Secret hobby")
	assert.NotContains(t, string(body), "friend_of")
	assert.Contains(t, string(body), "Book club")
	assert.Contains(t, string(body), "Piano")
	assert.Contains(t, string(body), "Acme")
	assert.Contains(t, string(body), "X-LOYALTY")
}

// TestRecordsForContactsForSync_Empty covers the empty address book fast path.
func TestRecordsForContactsForSync_Empty(t *testing.T) {
	db := dbtest.New(t)
	assert.Nil(t, RecordsForContactsForSync(nil, t.TempDir(), db))
}
