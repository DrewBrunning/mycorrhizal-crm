package controllers

// Issue #4083: the bulk update_fields path changes projected custom-field
// values without saving the contact row; custom-only requests must still bump
// revision/ETag/updated_at, while core+custom requests bump exactly once.

import (
	"context"
	"encoding/json"
	"fmt"
	"testing"
	"time"

	"mycorrhizal/config"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

type bulkProjectionStamp struct {
	Revision  int64
	ETag      string `gorm:"column:etag"`
	UpdatedAt time.Time
}

func bulkStampOf(t *testing.T, db *gorm.DB, contactID uint) bulkProjectionStamp {
	t.Helper()
	var s bulkProjectionStamp
	require.NoError(t, db.Unscoped().Table("contacts").
		Select("revision", "etag", "updated_at").Where("id = ?", contactID).Scan(&s).Error)
	return s
}

func assertBulkBumped(t *testing.T, db *gorm.DB, contact models.Contact, before bulkProjectionStamp, msg string) {
	t.Helper()
	got := bulkStampOf(t, db, contact.ID)
	assert.Equal(t, before.Revision+1, got.Revision, "%s: revision advances exactly once", msg)
	assert.Equal(t, fmt.Sprintf("e-%d-%d", contact.ID, got.Revision), got.ETag, "%s: ETag follows the revision", msg)
	assert.True(t, got.UpdatedAt.After(before.UpdatedAt), "%s: updated_at advances", msg)
}

func assertBulkUntouched(t *testing.T, db *gorm.DB, contact models.Contact, before bulkProjectionStamp, msg string) {
	t.Helper()
	assert.Equal(t, before, bulkStampOf(t, db, contact.ID), "%s: contact must not be touched", msg)
}

func newBulkProjectionFixture(t *testing.T, projection string) (*gorm.DB, *gin.Engine, models.User, models.Contact, models.FieldDefinition) {
	t.Helper()
	db, router := bulkTestRouter(t)
	user := createBulkTestUser(t, db)
	contact := createBulkContact(t, db, user.ID, "Alice")
	old := time.Now().Add(-48 * time.Hour)
	require.NoError(t, db.Table("contacts").Where("id = ?", contact.ID).UpdateColumn("updated_at", old).Error)
	def := models.FieldDefinition{
		UserID: user.ID, Label: "Club", Key: "club", Target: models.FieldDefinitionTargetContact,
		Type: models.FieldTypeString, Projection: projection, Sensitivity: models.RelationshipSensitivityNormal,
	}
	require.NoError(t, db.Create(&def).Error)
	return db, router, user, contact, def
}

func seedBulkFieldValue(t *testing.T, db *gorm.DB, userID uint, entityID, defID, value string) {
	t.Helper()
	raw, err := json.Marshal(value)
	require.NoError(t, err)
	require.NoError(t, db.Create(&models.FieldValue{
		FieldDefinitionID: defID, UserID: userID, EntityID: entityID, Value: raw,
	}).Error)
}

func jsonString(t *testing.T, s string) json.RawMessage {
	t.Helper()
	raw, err := json.Marshal(s)
	require.NoError(t, err)
	return raw
}

func TestBulkUpdateFieldsProjectedCustomFieldsBumpContact(t *testing.T) {
	cases := []struct {
		name       string
		initial    string
		hasInitial bool
		setValue   string
		clear      bool
	}{
		{name: "custom_set adding first value", setValue: "Chess"},
		{name: "custom_set changing value", initial: "Chess", hasInitial: true, setValue: "Go"},
		{name: "custom_clear", initial: "Chess", hasInitial: true, clear: true},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			db, router, user, contact, def := newBulkProjectionFixture(t, "vcard:X-CLUB")
			if tc.hasInitial {
				seedBulkFieldValue(t, db, user.ID, contact.VCardUID, def.ID, tc.initial)
			}
			before := bulkStampOf(t, db, contact.ID)
			op := models.BulkContactOperationInput{
				Action: "update_fields", VCardUIDs: []string{contact.VCardUID},
			}
			if tc.clear {
				op.CustomClear = []string{def.ID}
			} else {
				op.CustomSet = []models.FieldValueInput{{FieldDefinitionID: def.ID, Value: jsonString(t, tc.setValue)}}
			}
			code, result := doBulk(t, router, op)
			require.Equal(t, 200, code)
			require.Equal(t, 1, result.Succeeded)
			require.Zero(t, result.Failed, "failures: %+v", result.Failures)
			assertBulkBumped(t, db, contact, before, "bulk custom-field write")
		})
	}
}

func TestBulkUpdateFieldsCoreAndCustomFieldsBumpOnce(t *testing.T) {
	db, router, _, contact, def := newBulkProjectionFixture(t, "vcard:X-CLUB")
	before := bulkStampOf(t, db, contact.ID)
	code, result := doBulk(t, router, models.BulkContactOperationInput{
		Action: "update_fields", VCardUIDs: []string{contact.VCardUID},
		Set:       map[string]string{"organization": "Acme"},
		CustomSet: []models.FieldValueInput{{FieldDefinitionID: def.ID, Value: jsonString(t, "Chess")}},
	})
	require.Equal(t, 200, code)
	require.Equal(t, 1, result.Succeeded)
	require.Zero(t, result.Failed, "failures: %+v", result.Failures)
	assertBulkBumped(t, db, contact, before, "bulk core and custom fields together must bump once")
}

func TestBulkUpdateFieldsDoesNotBumpWhenCardUnchanged(t *testing.T) {
	cases := []struct {
		name       string
		projection string
		initial    string
		hasInitial bool
		setValue   string
		clear      bool
	}{
		{name: "same value", projection: "vcard:X-CLUB", initial: "Chess", hasInitial: true, setValue: "Chess"},
		{name: "unprojected field", projection: "internal-only", initial: "Chess", hasInitial: true, setValue: "Go"},
		{name: "unprojected clear", projection: "internal-only", initial: "Chess", hasInitial: true, clear: true},
		{name: "clear when no value exists", projection: "vcard:X-CLUB", clear: true},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			db, router, user, contact, def := newBulkProjectionFixture(t, tc.projection)
			if tc.hasInitial {
				seedBulkFieldValue(t, db, user.ID, contact.VCardUID, def.ID, tc.initial)
			}
			before := bulkStampOf(t, db, contact.ID)
			op := models.BulkContactOperationInput{
				Action: "update_fields", VCardUIDs: []string{contact.VCardUID},
			}
			if tc.clear {
				op.CustomClear = []string{def.ID}
			} else {
				op.CustomSet = []models.FieldValueInput{{FieldDefinitionID: def.ID, Value: jsonString(t, tc.setValue)}}
			}
			code, result := doBulk(t, router, op)
			require.Equal(t, 200, code)
			require.Equal(t, 1, result.Succeeded)
			assertBulkUntouched(t, db, contact, before, "a bulk write that leaves the card unchanged")
		})
	}
}

func newBulkApplyFixture(t *testing.T) (*gorm.DB, models.User, models.Contact, models.FieldDefinition, *bulkFieldUpdate) {
	t.Helper()
	db := dbtest.New(t)
	user := models.User{Username: "bulk-apply", Password: "password123!A", Email: "bulk-apply@example.com"}
	require.NoError(t, db.Create(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&contact).Error)
	def := models.FieldDefinition{
		UserID: user.ID, Label: "Club", Key: "club", Target: models.FieldDefinitionTargetContact,
		Type: models.FieldTypeString, Projection: "vcard:X-CLUB", Sensitivity: models.RelationshipSensitivityNormal,
	}
	require.NoError(t, db.Create(&def).Error)
	u := &bulkFieldUpdate{customSet: []models.FieldValueInput{
		{FieldDefinitionID: def.ID, Value: jsonString(t, "Chess")},
	}}
	return db, user, contact, def, u
}

func TestBulkUpdateFieldsProjectionFailuresRollBack(t *testing.T) {
	t.Run("snapshot failure", func(t *testing.T) {
		db, user, contact, def, u := newBulkApplyFixture(t)
		dbtest.HideTable(t, db, "field_definitions")
		err := u.apply(context.Background(), db, config.Config{}, user.ID, contact)
		require.Error(t, err)
		var count int64
		require.NoError(t, db.Model(&models.FieldValue{}).Where("entity_id = ? AND field_definition_id = ?", contact.VCardUID, def.ID).Count(&count).Error)
		assert.Zero(t, count)
	})

	t.Run("bump failure", func(t *testing.T) {
		db, user, contact, def, u := newBulkApplyFixture(t)
		require.NoError(t, db.Exec(
			`CREATE TRIGGER fail_bulk_bump BEFORE UPDATE ON contacts BEGIN SELECT RAISE(ABORT,'forced'); END`).Error)
		err := u.apply(context.Background(), db, config.Config{}, user.ID, contact)
		require.Error(t, err)
		var count int64
		require.NoError(t, db.Model(&models.FieldValue{}).Where("entity_id = ? AND field_definition_id = ?", contact.VCardUID, def.ID).Count(&count).Error)
		assert.Zero(t, count, "a failed contact bump must roll the custom-field write back")
	})

	t.Run("reload failure", func(t *testing.T) {
		db, user, contact, def, u := newBulkApplyFixture(t)
		unaddressable := contact
		unaddressable.ID = 0
		err := u.apply(context.Background(), db, config.Config{}, user.ID, unaddressable)
		require.Error(t, err)
		var count int64
		require.NoError(t, db.Model(&models.FieldValue{}).Where("entity_id = ? AND field_definition_id = ?", contact.VCardUID, def.ID).Count(&count).Error)
		assert.Zero(t, count, "a failed contact reload must roll the whole transaction back")
	})
}

func TestBulkUpdateFieldsCustomOnlyWebhookCarriesReloadedContact(t *testing.T) {
	db, router, user, contact, def := newBulkProjectionFixture(t, "vcard:X-CLUB")
	old := time.Now().Add(-48 * time.Hour).UTC()
	events := bulkWebhookCapture(t, db, user.ID, "contact.updated")

	code, result := doBulk(t, router, models.BulkContactOperationInput{
		Action: "update_fields", VCardUIDs: []string{contact.VCardUID},
		CustomSet: []models.FieldValueInput{{FieldDefinitionID: def.ID, Value: jsonString(t, "Chess")}},
	})
	require.Equal(t, 200, code)
	require.Equal(t, 1, result.Succeeded)

	got := events()
	require.Len(t, got, 1)
	rawUpdatedAt, ok := got[0].data["UpdatedAt"].(string)
	require.True(t, ok, "webhook payload must carry the contact's UpdatedAt")
	updatedAt, err := time.Parse(time.RFC3339Nano, rawUpdatedAt)
	require.NoError(t, err)
	assert.True(t, updatedAt.After(old), "webhook must carry the reloaded contact with the bumped updated_at")
}
