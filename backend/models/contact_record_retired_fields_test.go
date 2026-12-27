package models

import (
	"encoding/json"
	"testing"
	"time"

	"mycorrhizal/contactmodel"
	"mycorrhizal/internal/dbtest"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// ADR 0046 decision 6: a retired definition is not projected into the neutral
// Card, which is the shared source for vCard, JSContact, CardDAV and shares.
func TestProjectCustomFieldsExcludesRetiredDefinitions(t *testing.T) {
	db := dbtest.New(t)
	user := User{Username: "retired-projection", Password: "password123!A", Email: "retired-projection@example.com"}
	require.NoError(t, db.Create(&user).Error)
	contact := Contact{UserID: user.ID, Firstname: "Ada"}
	require.NoError(t, db.Create(&contact).Error)

	active := FieldDefinition{
		UserID: user.ID, Label: "Active", Key: "active", Target: FieldDefinitionTargetContact,
		Type: FieldTypeText, Projection: "vcard:X-ACTIVE-FIELD", Sensitivity: RelationshipSensitivityNormal,
	}
	retired := FieldDefinition{
		UserID: user.ID, Label: "Retired", Key: "retired", Target: FieldDefinitionTargetContact,
		Type: FieldTypeText, Projection: "vcard:X-RETIRED-FIELD", Sensitivity: RelationshipSensitivityNormal,
	}
	require.NoError(t, db.Create(&active).Error)
	require.NoError(t, db.Create(&retired).Error)
	retiredAt := time.Now().UTC()
	require.NoError(t, db.Model(&FieldDefinition{}).Where("id = ?", retired.ID).Update("retired_at", retiredAt).Error)
	for _, def := range []FieldDefinition{active, retired} {
		require.NoError(t, db.Create(&FieldValue{
			FieldDefinitionID: def.ID, UserID: user.ID, EntityID: contact.VCardUID,
			Value: json.RawMessage(`"visible"`),
		}).Error)
	}

	record := RecordForContact(&contact, "", db)
	assert.Contains(t, vcardPropNames(record), "X-ACTIVE-FIELD")
	assert.NotContains(t, vcardPropNames(record), "X-RETIRED-FIELD", "a retired definition must not project")

	// The sync/outward view uses the same projection path.
	syncRecord := RecordForContactForSync(&contact, "", db)
	assert.NotContains(t, vcardPropNames(syncRecord), "X-RETIRED-FIELD")

	// Restoring the definition brings the value back into projection.
	require.NoError(t, db.Model(&FieldDefinition{}).Where("id = ?", retired.ID).Update("retired_at", nil).Error)
	record = RecordForContact(&contact, "", db)
	assert.Contains(t, vcardPropNames(record), "X-RETIRED-FIELD")
}

// Issue #4093: the batch projection loader used by CardDAV listings must
// exclude retired definitions exactly like the single-contact loader.
func TestRecordsForContactsForSync_MatchesSingleWithRetiredDefinition(t *testing.T) {
	db := dbtest.New(t)
	user := User{Username: "retired-batch", Password: "password123!A", Email: "retired-batch@example.com"}
	require.NoError(t, db.Create(&user).Error)
	contact := Contact{UserID: user.ID, Firstname: "Ada"}
	require.NoError(t, db.Create(&contact).Error)

	active := FieldDefinition{
		UserID: user.ID, Label: "Active", Key: "active", Target: FieldDefinitionTargetContact,
		Type: FieldTypeText, Projection: "vcard:X-ACTIVE-FIELD", Sensitivity: RelationshipSensitivityNormal,
	}
	retired := FieldDefinition{
		UserID: user.ID, Label: "Retired", Key: "retired", Target: FieldDefinitionTargetContact,
		Type: FieldTypeText, Projection: "vcard:X-RETIRED-FIELD", Sensitivity: RelationshipSensitivityNormal,
	}
	require.NoError(t, db.Create(&active).Error)
	require.NoError(t, db.Create(&retired).Error)
	require.NoError(t, db.Model(&FieldDefinition{}).Where("id = ?", retired.ID).
		Update("retired_at", time.Now().UTC()).Error)
	for _, def := range []FieldDefinition{active, retired} {
		require.NoError(t, db.Create(&FieldValue{
			FieldDefinitionID: def.ID, UserID: user.ID, EntityID: contact.VCardUID,
			Value: json.RawMessage(`"visible"`),
		}).Error)
	}

	single := RecordForContactForSync(&contact, "", db)
	batched := RecordsForContactsForSync([]Contact{contact}, "", db)
	require.Len(t, batched, 1)
	assert.Equal(t, single, batched[0], "batch and single projections must agree")
	assert.Contains(t, vcardPropNames(batched[0]), "X-ACTIVE-FIELD")
	assert.NotContains(t, vcardPropNames(batched[0]), "X-RETIRED-FIELD", "a retired definition must not project in a batch listing")
}

func vcardPropNames(record *contactmodel.Record) []string {
	names := make([]string, 0, len(record.Passthrough.VCard))
	for _, prop := range record.Passthrough.VCard {
		names = append(names, prop.Name)
	}
	return names
}
