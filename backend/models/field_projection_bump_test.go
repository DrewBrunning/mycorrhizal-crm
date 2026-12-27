package models

import (
	"encoding/json"
	"testing"
	"time"

	"mycorrhizal/contactmodel"
	"mycorrhizal/internal/dbtest"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

func seedFieldProjectionFixture(t *testing.T, db *gorm.DB, projection string) (User, Contact, FieldDefinition, FieldValue) {
	t.Helper()
	user := User{Username: "fp-" + t.Name(), Password: "x", Email: "fp@example.com"}
	require.NoError(t, db.Create(&user).Error)
	contact := Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&contact).Error)
	def := FieldDefinition{
		UserID: user.ID, Label: "Club", Key: "club", Target: FieldDefinitionTargetContact,
		Type: FieldTypeString, Projection: projection, Sensitivity: RelationshipSensitivityNormal,
	}
	require.NoError(t, db.Create(&def).Error)
	value := FieldValue{
		FieldDefinitionID: def.ID, UserID: user.ID, EntityID: contact.VCardUID,
		Value: json.RawMessage(`"Chess"`),
	}
	require.NoError(t, db.Create(&value).Error)
	return user, contact, def, value
}

func TestFieldDefinitionProjectionSnapshot_OwnPassthroughShadowsProjection(t *testing.T) {
	t.Parallel()
	db := dbtest.New(t)
	user, _, _, _ := seedFieldProjectionFixture(t, db, "vcard:X-CLUB")
	contact := Contact{UserID: user.ID, Firstname: "Shadow"}
	record := RecordForContact(&contact, "", nil)
	record.Passthrough.VCard = []contactmodel.JCardProp{
		{Name: "X-CLUB", Type: "text", Value: json.RawMessage(`"Own"`)},
	}
	ApplyRecordToContact(&contact, record, "")
	require.NoError(t, db.Create(&contact).Error)
	def := FieldDefinition{
		UserID: user.ID, Label: "Club Shadow", Key: "club_shadow", Target: FieldDefinitionTargetContact,
		Type: FieldTypeString, Projection: "vcard:X-CLUB", Sensitivity: RelationshipSensitivityNormal,
	}
	require.NoError(t, db.Create(&def).Error)
	require.NoError(t, db.Create(&FieldValue{
		FieldDefinitionID: def.ID, UserID: user.ID, EntityID: contact.VCardUID, Value: json.RawMessage(`"Chess"`),
	}).Error)

	snap, err := SnapshotFieldDefinitionProjection(db, user.ID, def.ID)
	require.NoError(t, err)
	retiredAt := time.Now().UTC()
	require.NoError(t, db.Model(&FieldDefinition{}).Where("id = ?", def.ID).Update("retired_at", retiredAt).Error)
	n, err := snap.BumpChanged(db)
	require.NoError(t, err)
	assert.Zero(t, n, "a property shadowed by the contact's own passthrough does not change the card")
}

func TestFieldDefinitionProjectionSnapshot_Errors(t *testing.T) {
	t.Parallel()

	t.Run("candidate lookup", func(t *testing.T) {
		t.Parallel()
		db := dbtest.New(t)
		user, _, def, _ := seedFieldProjectionFixture(t, db, "vcard:X-CLUB")
		dbtest.HideTable(t, db, "field_values")
		_, err := SnapshotFieldDefinitionProjection(db, user.ID, def.ID)
		require.Error(t, err)
	})

	t.Run("own passthrough lookup", func(t *testing.T) {
		t.Parallel()
		db := dbtest.New(t)
		user, _, def, _ := seedFieldProjectionFixture(t, db, "vcard:X-CLUB")
		dbtest.HideTable(t, db, "contacts")
		_, err := SnapshotFieldDefinitionProjection(db, user.ID, def.ID)
		require.Error(t, err)
	})

	t.Run("projected field lookup", func(t *testing.T) {
		t.Parallel()
		db := dbtest.New(t)
		user, _, def, _ := seedFieldProjectionFixture(t, db, "vcard:X-CLUB")
		dbtest.HideTable(t, db, "field_definitions")
		_, err := SnapshotFieldDefinitionProjection(db, user.ID, def.ID)
		require.Error(t, err)
	})
}

func TestSnapshotContactFieldProjection_DetectsFirstValue(t *testing.T) {
	t.Parallel()
	db := dbtest.New(t)
	user, _, def, _ := seedFieldProjectionFixture(t, db, "vcard:X-CLUB")
	// A second contact with no value still gets snapshotted, so adding its
	// first value is detected.
	fresh := Contact{UserID: user.ID, Firstname: "Fresh"}
	require.NoError(t, db.Create(&fresh).Error)
	snap, err := SnapshotContactFieldProjection(db, user.ID, []string{fresh.VCardUID})
	require.NoError(t, err)
	require.NoError(t, db.Create(&FieldValue{
		FieldDefinitionID: def.ID, UserID: user.ID, EntityID: fresh.VCardUID, Value: json.RawMessage(`"Chess"`),
	}).Error)
	n, err := snap.BumpChanged(db)
	require.NoError(t, err)
	assert.Equal(t, 1, n)
}

func TestSnapshotContactFieldProjection_Errors(t *testing.T) {
	t.Parallel()
	subtests := []struct {
		name  string
		table string
	}{
		{name: "contact lookup", table: "contacts"},
		{name: "definition lookup", table: "field_definitions"},
	}
	for _, tc := range subtests {
		t.Run(tc.name, func(t *testing.T) {
			t.Parallel()
			db := dbtest.New(t)
			user, contact, _, _ := seedFieldProjectionFixture(t, db, "vcard:X-CLUB")
			dbtest.HideTable(t, db, tc.table)
			_, err := SnapshotContactFieldProjection(db, user.ID, []string{contact.VCardUID})
			require.Error(t, err)
		})
	}
}

func TestProjectedCustomFieldAdditions_EmptyInputs(t *testing.T) {
	t.Parallel()
	assert.Nil(t, projectedCustomFieldAdditions(nil, nil, true))
	assert.Nil(t, projectedCustomFieldAdditions(nil, []projectedFieldForBump{
		{FieldValue: FieldValue{Value: json.RawMessage(`"Chess"`)}, Projection: "vcard:", Sensitivity: RelationshipSensitivityNormal},
	}, true))
}
