package models

import (
	"encoding/json"
	"strings"
	"testing"

	"mycorrhizal/atrest"
	"mycorrhizal/internal/dbtest"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// Issue #3728: only FieldValue rows whose definition sensitivity is secret are
// sealed at rest. normal/private values stay plaintext because the
// field_values_search_source view reads them through SQL triggers.

func armFieldValueAtRest(t *testing.T, db *gorm.DB) {
	t.Helper()
	kek := make([]byte, 32)
	for i := range kek {
		kek[i] = byte(0x51 + i)
	}
	require.NoError(t, atrest.Initialize(db, kek))
	t.Cleanup(atrest.ResetForTest)
}

func rawFieldValue(t *testing.T, db *gorm.DB, id uint) string {
	t.Helper()
	var raw string
	require.NoError(t, db.Raw("SELECT value FROM field_values WHERE id = ?", id).Scan(&raw).Error)
	return raw
}

func secretFieldFixture(t *testing.T, sensitivity string) (*gorm.DB, FieldDefinition, FieldValue) {
	t.Helper()
	db := dbtest.New(t)
	armFieldValueAtRest(t, db)

	user := User{Username: "fv-" + sensitivity, Password: "password123!A", Email: "fv-" + sensitivity + "@example.com"}
	require.NoError(t, db.Create(&user).Error)
	contact := Contact{UserID: user.ID, Firstname: "Ada"}
	require.NoError(t, db.Create(&contact).Error)
	def := FieldDefinition{
		UserID: user.ID, Label: "Field", Key: "field_" + sensitivity,
		Target: FieldDefinitionTargetContact, Type: FieldTypeString,
		Projection: "internal-only", Sensitivity: sensitivity,
	}
	require.NoError(t, db.Create(&def).Error)
	value := FieldValue{
		FieldDefinitionID: def.ID, UserID: user.ID, EntityID: contact.VCardUID,
		Value: json.RawMessage(`"top secret phrase"`),
	}
	require.NoError(t, db.Create(&value).Error)
	return db, def, value
}

func TestFieldValue_SecretStoredAsCiphertextAndRoundTrips(t *testing.T) {
	db, _, value := secretFieldFixture(t, RelationshipSensitivitySecret)

	raw := rawFieldValue(t, db, value.ID)
	assert.True(t, strings.HasPrefix(raw, "encv1:"), "a secret value must carry the at-rest ciphertext prefix, got %q", raw)
	assert.NotContains(t, raw, "top secret phrase", "the plaintext must not be on disk")

	var loaded FieldValue
	require.NoError(t, db.First(&loaded, value.ID).Error)
	assert.JSONEq(t, `"top secret phrase"`, string(loaded.Value), "the serializer decrypts secret ciphertext on read")

	// Saving the just-created struct again must not double-encrypt or corrupt
	// the value.
	require.NoError(t, db.Save(&value).Error)
	var reloaded FieldValue
	require.NoError(t, db.First(&reloaded, value.ID).Error)
	assert.JSONEq(t, `"top secret phrase"`, string(reloaded.Value))
	assert.True(t, strings.HasPrefix(rawFieldValue(t, db, value.ID), "encv1:"))
}

func TestFieldValue_NormalAndPrivateUnchangedOnDisk(t *testing.T) {
	for _, sensitivity := range []string{RelationshipSensitivityNormal, RelationshipSensitivityPrivate} {
		t.Run(sensitivity, func(t *testing.T) {
			db, _, value := secretFieldFixture(t, sensitivity)
			raw := rawFieldValue(t, db, value.ID)
			assert.Equal(t, `"top secret phrase"`, raw, "a %s value must stay plaintext on disk", sensitivity)
			assert.NotContains(t, raw, "encv1:")

			var loaded FieldValue
			require.NoError(t, db.First(&loaded, value.ID).Error)
			assert.JSONEq(t, `"top secret phrase"`, string(loaded.Value))
		})
	}
}

func TestFieldValue_BeforeSaveDefinitionLookupFailureDoesNotWritePlaintext(t *testing.T) {
	db, def, _ := secretFieldFixture(t, RelationshipSensitivitySecret)
	contact := Contact{UserID: def.UserID, Firstname: "Second"}
	require.NoError(t, db.Create(&contact).Error)

	dbtest.HideTable(t, db, "field_definitions")
	err := db.Create(&FieldValue{
		FieldDefinitionID: def.ID,
		UserID:            def.UserID,
		EntityID:          contact.VCardUID,
		Value:             json.RawMessage(`"must not be written"`),
	}).Error
	require.Error(t, err, "a failed definition-sensitivity lookup must not fail open")
}

func TestFieldValue_CiphertextReadFailsClosedWhenEncryptionUnarmed(t *testing.T) {
	db, _, value := secretFieldFixture(t, RelationshipSensitivitySecret)
	raw := rawFieldValue(t, db, value.ID)
	require.True(t, strings.HasPrefix(raw, "encv1:"))

	atrest.ResetForTest()
	var loaded FieldValue
	err := db.First(&loaded, value.ID).Error
	require.Error(t, err, "reading ciphertext without the at-rest key must fail closed")
	assert.ErrorIs(t, err, atrest.ErrNotInitialized)
}

func TestRecordForContact_ProjectsDecryptedSecretValueOnOptIn(t *testing.T) {
	db := dbtest.New(t)
	armFieldValueAtRest(t, db)

	user := User{Username: "fv-record", Password: "password123!A", Email: "fv-record@example.com"}
	require.NoError(t, db.Create(&user).Error)
	contact := Contact{UserID: user.ID, Firstname: "Ada"}
	require.NoError(t, db.Create(&contact).Error)
	def := FieldDefinition{
		UserID: user.ID, Label: "PIN", Key: "pin_record",
		Target: FieldDefinitionTargetContact, Type: FieldTypeString,
		Projection: "vcard:X-PIN", Sensitivity: RelationshipSensitivitySecret,
	}
	require.NoError(t, db.Create(&def).Error)
	value := FieldValue{
		FieldDefinitionID: def.ID, UserID: user.ID, EntityID: contact.VCardUID,
		Value: json.RawMessage(`"4242"`),
	}
	require.NoError(t, db.Create(&value).Error)
	require.True(t, strings.HasPrefix(rawFieldValue(t, db, value.ID), "encv1:"))

	require.NoError(t, db.First(&contact, contact.ID).Error)
	sel := NewFieldSelection()
	sel.Sections[SectionCustomFields] = true
	sel.IncludeSensitive = true
	rec := RecordForContactFiltered(&contact, "", db, sel)
	found := false
	for _, prop := range rec.Passthrough.VCard {
		if prop.Name == "X-PIN" && string(prop.Value) == `"4242"` {
			found = true
		}
	}
	assert.True(t, found, "an include_sensitive owner projection must decrypt the secret value through the embedded FieldValue serializer")
}

func TestFieldValueAtRest_ErrorAndNullPaths(t *testing.T) {
	t.Run("FieldDefinitionSensitivity nil db", func(t *testing.T) {
		_, err := FieldDefinitionSensitivity(nil, 1, "x")
		require.Error(t, err)
	})
	t.Run("FieldDefinitionSensitivity missing definition", func(t *testing.T) {
		db := dbtest.New(t)
		_, err := FieldDefinitionSensitivity(db, 1, "missing")
		require.ErrorIs(t, err, gorm.ErrRecordNotFound)
	})
	t.Run("SealFieldValueForDefinition malformed ciphertext", func(t *testing.T) {
		db, def, _ := secretFieldFixture(t, RelationshipSensitivitySecret)
		_, err := SealFieldValueForDefinition(db, def.UserID, def.ID, "encv1:main:not-base64!!")
		require.Error(t, err)
	})
	t.Run("SealFieldValueForDefinition nil db", func(t *testing.T) {
		_, err := SealFieldValueForDefinition(nil, 1, "d", `"x"`)
		require.Error(t, err)
	})
	t.Run("BeforeSave nil db", func(t *testing.T) {
		fv := FieldValue{FieldDefinitionID: "d", UserID: 1, Value: json.RawMessage(`"x"`)}
		require.Error(t, fv.BeforeSave(nil))
	})
	t.Run("BeforeSave malformed ciphertext", func(t *testing.T) {
		db, def, _ := secretFieldFixture(t, RelationshipSensitivitySecret)
		fv := FieldValue{FieldDefinitionID: def.ID, UserID: def.UserID, EntityID: "33333333-3333-4333-8333-333333333333", Value: json.RawMessage("encv1:main:not-base64!!")}
		require.Error(t, db.Create(&fv).Error)
	})
	t.Run("BeforeSave empty value", func(t *testing.T) {
		db, def, _ := secretFieldFixture(t, RelationshipSensitivityNormal)
		fv := FieldValue{FieldDefinitionID: def.ID, UserID: def.UserID, EntityID: "44444444-4444-4444-8444-444444444444", Value: nil}
		require.NoError(t, db.Create(&fv).Error)
	})
	t.Run("transform scan error", func(t *testing.T) {
		db := dbtest.New(t)
		user := User{Username: "fv-scan-err", Password: "password123!A", Email: "fv-scan-err@example.com"}
		require.NoError(t, db.Create(&user).Error)
		def := FieldDefinition{UserID: user.ID, Label: "F", Key: "f", Target: FieldDefinitionTargetContact, Type: FieldTypeString, Projection: "internal-only", Sensitivity: RelationshipSensitivityNormal}
		require.NoError(t, db.Create(&def).Error)
		dbtest.HideTable(t, db, "field_values")
		_, err := DecryptFieldValuesForDefinition(db, user.ID, def.ID)
		require.Error(t, err)
	})
	t.Run("transform skips NULL value", func(t *testing.T) {
		db := dbtest.New(t)
		user := User{Username: "fv-null", Password: "password123!A", Email: "fv-null@example.com"}
		require.NoError(t, db.Create(&user).Error)
		def := FieldDefinition{UserID: user.ID, Label: "F", Key: "f", Target: FieldDefinitionTargetContact, Type: FieldTypeString, Projection: "internal-only", Sensitivity: RelationshipSensitivityNormal}
		require.NoError(t, db.Create(&def).Error)
		require.NoError(t, db.Exec(
			"INSERT INTO field_values (field_definition_id, user_id, entity_id, value) VALUES (?, ?, ?, NULL)",
			def.ID, user.ID, "55555555-5555-4555-8555-555555555555",
		).Error)
		n, err := DecryptFieldValuesForDefinition(db, user.ID, def.ID)
		require.NoError(t, err)
		assert.Zero(t, n)
	})
	t.Run("transform decrypt error", func(t *testing.T) {
		db := dbtest.New(t)
		user := User{Username: "fv-dec-err", Password: "password123!A", Email: "fv-dec-err@example.com"}
		require.NoError(t, db.Create(&user).Error)
		def := FieldDefinition{UserID: user.ID, Label: "F", Key: "f", Target: FieldDefinitionTargetContact, Type: FieldTypeString, Projection: "internal-only", Sensitivity: RelationshipSensitivityNormal}
		require.NoError(t, db.Create(&def).Error)
		require.NoError(t, db.Exec(
			"INSERT INTO field_values (field_definition_id, user_id, entity_id, value) VALUES (?, ?, ?, ?)",
			def.ID, user.ID, "66666666-6666-4666-8666-666666666666", "encv1:main:not-base64!!",
		).Error)
		_, err := DecryptFieldValuesForDefinition(db, user.ID, def.ID)
		require.Error(t, err)
	})
	t.Run("transform update error", func(t *testing.T) {
		db := dbtest.New(t)
		user := User{Username: "fv-upd-err", Password: "password123!A", Email: "fv-upd-err@example.com"}
		require.NoError(t, db.Create(&user).Error)
		def := FieldDefinition{UserID: user.ID, Label: "F", Key: "f", Target: FieldDefinitionTargetContact, Type: FieldTypeString, Projection: "internal-only", Sensitivity: RelationshipSensitivityNormal}
		require.NoError(t, db.Create(&def).Error)
		require.NoError(t, db.Exec(
			"INSERT INTO field_values (field_definition_id, user_id, entity_id, value) VALUES (?, ?, ?, ?)",
			def.ID, user.ID, "77777777-7777-4777-8777-777777777777", `"x"`,
		).Error)
		require.NoError(t, db.Exec(`CREATE TRIGGER fv_block_update BEFORE UPDATE ON field_values BEGIN SELECT RAISE(ABORT,'blocked'); END`).Error)
		_, err := DecryptFieldValuesForDefinition(db, user.ID, def.ID)
		require.Error(t, err)
	})
}

func TestProjectedCustomFieldKeys_DecryptsSecretCiphertext(t *testing.T) {
	db := dbtest.New(t)
	armFieldValueAtRest(t, db)

	user := User{Username: "fv-proj", Password: "password123!A", Email: "fv-proj@example.com"}
	require.NoError(t, db.Create(&user).Error)
	contact := Contact{UserID: user.ID, Firstname: "Ada"}
	require.NoError(t, db.Create(&contact).Error)
	def := FieldDefinition{
		UserID: user.ID, Label: "Secret X", Key: "secret_x",
		Target: FieldDefinitionTargetContact, Type: FieldTypeString,
		Projection: "vcard:X-SECRET", Sensitivity: RelationshipSensitivitySecret,
	}
	require.NoError(t, db.Create(&def).Error)

	ct, err := atrest.Encrypt(`"hidden-value"`)
	require.NoError(t, err)
	require.True(t, strings.HasPrefix(ct, "encv1:"))
	require.NoError(t, db.Exec(
		"INSERT INTO field_values (field_definition_id, user_id, entity_id, value) VALUES (?, ?, ?, ?)",
		def.ID, user.ID, contact.VCardUID, ct,
	).Error)

	keys, err := ProjectedCustomFieldKeys(db, user.ID, contact.VCardUID)
	require.NoError(t, err, "the raw-row reader must decrypt prefixed ciphertext")
	assert.True(t, keys[[2]string{"X-SECRET", "hidden-value"}], "the projected key/value pair must decrypt to plaintext JSON")
}
