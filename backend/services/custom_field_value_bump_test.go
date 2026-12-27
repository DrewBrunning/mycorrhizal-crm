package services

// Issue #4083: writing a contact's custom-field values through the shared
// full-replace writer changes what the contact's card serves, so it must bump
// revision, ETag and updated_at exactly like the definition-level writers do.

import (
	"context"
	"net/http"
	"testing"
	"time"

	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

func newReplaceProjectionFixture(t *testing.T, projection string) (*gorm.DB, models.User, models.Contact, models.FieldDefinition) {
	t.Helper()
	db := dbtest.New(t)
	user := bundleTestUser(t, db, "replace-proj")
	contact := models.Contact{UserID: user.ID, Firstname: "Ada"}
	require.NoError(t, db.Create(&contact).Error)
	old := time.Now().Add(-48 * time.Hour)
	require.NoError(t, db.Table("contacts").Where("id = ?", contact.ID).UpdateColumn("updated_at", old).Error)
	def := models.FieldDefinition{
		UserID: user.ID, Label: "Club", Key: "club", Target: models.FieldDefinitionTargetContact,
		Type: models.FieldTypeString, Projection: projection, Sensitivity: models.RelationshipSensitivityNormal,
	}
	require.NoError(t, db.Create(&def).Error)
	return db, user, contact, def
}

func seedReplaceFieldValue(t *testing.T, db *gorm.DB, userID uint, entityID, defID, value string) {
	t.Helper()
	require.NoError(t, db.Create(&models.FieldValue{
		FieldDefinitionID: defID, UserID: userID, EntityID: entityID, Value: raw(t, value),
	}).Error)
}

func TestReviewReplaceFieldValuesBumpsContact(t *testing.T) {
	cases := []struct {
		name       string
		initial    string
		hasInitial bool
		newValue   *string
	}{
		{name: "adding the contact's first value", newValue: bumpStrPtr("Chess")},
		{name: "changing the value", initial: "Chess", hasInitial: true, newValue: bumpStrPtr("Go")},
		{name: "omitting the field", initial: "Chess", hasInitial: true},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			db, user, contact, def := newReplaceProjectionFixture(t, "vcard:X-CLUB")
			if tc.hasInitial {
				seedReplaceFieldValue(t, db, user.ID, contact.VCardUID, def.ID, tc.initial)
			}
			before := stampOf(t, db, contact)
			var input []models.FieldValueInput
			if tc.newValue != nil {
				input = append(input, models.FieldValueInput{FieldDefinitionID: def.ID, Value: raw(t, *tc.newValue)})
			}
			_, appErr := NewCustomFieldService(db).ReplaceFieldValues(
				context.Background(), user.ID, contact.VCardUID, models.FieldDefinitionTargetContact, input)
			require.Nil(t, appErr)
			assertBumped(t, db, contact, before, "replacing a projected field's value")
		})
	}
}

func TestReviewReplaceFieldValuesDoesNotBumpWhenCardUnchanged(t *testing.T) {
	cases := []struct {
		name       string
		projection string
		initial    string
		hasInitial bool
		newValue   *string
	}{
		{name: "same value", projection: "vcard:X-CLUB", initial: "Chess", hasInitial: true, newValue: bumpStrPtr("Chess")},
		{name: "unprojected field", projection: "internal-only", initial: "Chess", hasInitial: true, newValue: bumpStrPtr("Go")},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			db, user, contact, def := newReplaceProjectionFixture(t, tc.projection)
			if tc.hasInitial {
				seedReplaceFieldValue(t, db, user.ID, contact.VCardUID, def.ID, tc.initial)
			}
			before := stampOf(t, db, contact)
			_, appErr := NewCustomFieldService(db).ReplaceFieldValues(
				context.Background(), user.ID, contact.VCardUID, models.FieldDefinitionTargetContact,
				[]models.FieldValueInput{{FieldDefinitionID: def.ID, Value: raw(t, *tc.newValue)}})
			require.Nil(t, appErr)
			assertUntouched(t, db, contact, before, "a replace that leaves the card unchanged")
		})
	}
}

func TestPurgeProjectedFieldDefinitionDoesNotBumpContacts(t *testing.T) {
	db, user, contact, def := newReplaceProjectionFixture(t, "vcard:X-CLUB")
	seedReplaceFieldValue(t, db, user.ID, contact.VCardUID, def.ID, "Chess")

	svc := NewCustomFieldService(db)
	_, appErr := svc.Retire(context.Background(), user.ID, def.ID)
	require.Nil(t, appErr)

	before := stampOf(t, db, contact)
	count, appErr := svc.Purge(context.Background(), user.ID, def.ID, def.Key)
	require.Nil(t, appErr)
	assert.EqualValues(t, 1, count)
	assertUntouched(t, db, contact, before, "purging a retired projected definition changes no card")
}

func TestReplaceEntityFieldValuesDoesNotBumpContacts(t *testing.T) {
	db := dbtest.New(t)
	user := bundleTestUser(t, db, "replace-entity")
	contact := models.Contact{UserID: user.ID, Firstname: "Ada"}
	require.NoError(t, db.Create(&contact).Error)
	old := time.Now().Add(-48 * time.Hour)
	require.NoError(t, db.Table("contacts").Where("id = ?", contact.ID).UpdateColumn("updated_at", old).Error)
	entity := models.Entity{UserID: user.ID, Kind: models.EntityKindOrganisation, Name: "Acme"}
	require.NoError(t, db.Create(&entity).Error)
	def := models.FieldDefinition{
		UserID: user.ID, Label: "Sector", Key: "sector", Target: models.FieldDefinitionTargetOrganisation,
		Type: models.FieldTypeString, Projection: "internal-only", Sensitivity: models.RelationshipSensitivityNormal,
	}
	require.NoError(t, db.Create(&def).Error)

	before := stampOf(t, db, contact)
	_, appErr := NewCustomFieldService(db).ReplaceFieldValues(
		context.Background(), user.ID, entity.ID, models.FieldDefinitionTargetOrganisation,
		[]models.FieldValueInput{{FieldDefinitionID: def.ID, Value: raw(t, "Finance")}})
	require.Nil(t, appErr)
	assertUntouched(t, db, contact, before, "an entity-target replace must not bump a contact")

	var values []models.FieldValue
	require.NoError(t, db.Where("entity_id = ?", entity.ID).Find(&values).Error)
	assert.Len(t, values, 1)
}

func TestReplaceFieldValuesProjectionSnapshotFailureFailsClosed(t *testing.T) {
	db, user, contact, def := newReplaceProjectionFixture(t, "vcard:X-CLUB")
	seedReplaceFieldValue(t, db, user.ID, contact.VCardUID, def.ID, "Chess")
	dbtest.HideTable(t, db, "contacts")

	_, appErr := NewCustomFieldService(db).ReplaceFieldValues(
		context.Background(), user.ID, contact.VCardUID, models.FieldDefinitionTargetContact,
		[]models.FieldValueInput{{FieldDefinitionID: def.ID, Value: raw(t, "Go")}})
	require.NotNil(t, appErr)
	assert.Equal(t, http.StatusInternalServerError, appErr.HTTPStatus)

	var value models.FieldValue
	require.NoError(t, db.Where("entity_id = ? AND field_definition_id = ?", contact.VCardUID, def.ID).First(&value).Error)
	assert.JSONEq(t, `"Chess"`, string(value.Value), "a failed projection snapshot must not write")
}

func TestReplaceFieldValuesProjectionBumpFailureRollsBack(t *testing.T) {
	db, user, contact, def := newReplaceProjectionFixture(t, "vcard:X-CLUB")
	require.NoError(t, db.Exec(
		`CREATE TRIGGER fail_replace_bump BEFORE UPDATE ON contacts BEGIN SELECT RAISE(ABORT,'forced'); END`).Error)

	_, appErr := NewCustomFieldService(db).ReplaceFieldValues(
		context.Background(), user.ID, contact.VCardUID, models.FieldDefinitionTargetContact,
		[]models.FieldValueInput{{FieldDefinitionID: def.ID, Value: raw(t, "Chess")}})
	require.NotNil(t, appErr)
	assert.Equal(t, http.StatusInternalServerError, appErr.HTTPStatus)

	var count int64
	require.NoError(t, db.Model(&models.FieldValue{}).
		Where("entity_id = ? AND field_definition_id = ?", contact.VCardUID, def.ID).Count(&count).Error)
	assert.Zero(t, count, "a failed contact bump must roll the value write back")
}

func bumpStrPtr(s string) *string { return &s }
