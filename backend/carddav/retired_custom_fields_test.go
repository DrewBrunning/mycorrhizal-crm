package carddav

// Issue #4093: CardDAV batch listing and querying must hide retired
// vcard-projected custom fields, matching single-card GET.

import (
	"context"
	"encoding/json"
	"testing"
	"time"

	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	webdavcarddav "github.com/emersion/go-webdav/carddav"
	"github.com/stretchr/testify/require"
)

func TestCardDAV_RetiredProjectedCustomFieldsHiddenInListAndGet(t *testing.T) {
	db := dbtest.New(t)
	user := models.User{Username: "dav-retired", Password: "password123!A", Email: "dav-retired@example.com"}
	require.NoError(t, db.Create(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Ada"}
	require.NoError(t, db.Create(&contact).Error)

	active := models.FieldDefinition{
		UserID: user.ID, Label: "Active", Key: "active", Target: models.FieldDefinitionTargetContact,
		Type: models.FieldTypeText, Projection: "vcard:X-ACTIVE-FIELD", Sensitivity: models.RelationshipSensitivityNormal,
	}
	retired := models.FieldDefinition{
		UserID: user.ID, Label: "Retired", Key: "retired", Target: models.FieldDefinitionTargetContact,
		Type: models.FieldTypeText, Projection: "vcard:X-RETIRED-FIELD", Sensitivity: models.RelationshipSensitivityNormal,
	}
	require.NoError(t, db.Create(&active).Error)
	require.NoError(t, db.Create(&retired).Error)
	require.NoError(t, db.Model(&models.FieldDefinition{}).Where("id = ?", retired.ID).
		Update("retired_at", time.Now().UTC()).Error)
	for _, def := range []models.FieldDefinition{active, retired} {
		require.NoError(t, db.Create(&models.FieldValue{
			FieldDefinitionID: def.ID, UserID: user.ID, EntityID: contact.VCardUID,
			Value: json.RawMessage(`"visible"`),
		}).Error)
	}

	photoDir := t.TempDir()
	backend := NewBackend(db, photoDir)
	ctx := ContextWithUser(context.Background(), user.ID, user.Username, db, photoDir, "")
	addressBook := "/carddav/addressbooks/" + user.Username + "/contacts/"

	obj, err := backend.GetAddressObject(ctx, addressBook+contact.VCardUID+".vcf", nil)
	require.NoError(t, err)
	assertCardProp(t, obj.Card, "X-ACTIVE-FIELD", "single-card GET keeps the active projected field")
	assertNoCardProp(t, obj.Card, "X-RETIRED-FIELD", "single-card GET hides the retired projected field")

	list, err := backend.ListAddressObjects(ctx, addressBook, &webdavcarddav.AddressDataRequest{AllProp: true})
	require.NoError(t, err)
	require.Len(t, list, 1)
	assertCardProp(t, list[0].Card, "X-ACTIVE-FIELD", "batch listing keeps the active projected field")
	assertNoCardProp(t, list[0].Card, "X-RETIRED-FIELD", "batch listing must hide the retired projected field")

	query, err := backend.QueryAddressObjects(ctx, addressBook, &webdavcarddav.AddressBookQuery{
		DataRequest: webdavcarddav.AddressDataRequest{AllProp: true},
	})
	require.NoError(t, err)
	require.Len(t, query, 1)
	assertCardProp(t, query[0].Card, "X-ACTIVE-FIELD", "REPORT query keeps the active projected field")
	assertNoCardProp(t, query[0].Card, "X-RETIRED-FIELD", "REPORT query must hide the retired projected field")
}
