package services

import (
	"context"
	"encoding/json"
	"strings"
	"testing"

	"mycorrhizal/atrest"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// Issue #3728: secret custom-field values are encrypted at rest; the
// sensitivity transition paths, merge raw UPDATE, exports and search readers
// must respect the mixed plaintext/ciphertext column.

func armServiceAtRest(t *testing.T, db *gorm.DB) {
	t.Helper()
	kek := make([]byte, 32)
	for i := range kek {
		kek[i] = byte(0x61 + i)
	}
	require.NoError(t, atrest.Initialize(db, kek))
	t.Cleanup(atrest.ResetForTest)
}

func serviceRawFieldValue(t *testing.T, db *gorm.DB, id uint) string {
	t.Helper()
	var raw string
	require.NoError(t, db.Raw("SELECT value FROM field_values WHERE id = ?", id).Scan(&raw).Error)
	return raw
}

func fieldValueUpdateInput(def models.FieldDefinition, sensitivity string) models.FieldDefinitionInput {
	return models.FieldDefinitionInput{
		Label:       def.Label,
		Key:         def.Key,
		Target:      def.Target,
		Type:        def.Type,
		Constraints: def.Constraints,
		Projection:  def.Projection,
		Sensitivity: sensitivity,
	}
}

func TestCustomFieldService_SensitivityTransitionsEncryptDecryptAndReindex(t *testing.T) {
	db := dbtest.New(t)
	armServiceAtRest(t, db)
	u := cfUser(t, db, "cf-atrest-transition")
	a := cfContact(t, db, u.ID, "Alice")
	def := cfDef(t, db, u.ID, "contact", "school", "string", "normal", models.FieldConstraints{})
	value := cfVal(t, db, def, a.VCardUID, `"narwhalton"`)
	svc := NewCustomFieldService(db)
	ctx := context.Background()

	searchable := func(sensitive bool, term string) []SearchContactHit {
		res, err := SearchPageScoped(db, u.ID, term, 0, 0, nil, sensitive)
		require.NoError(t, err)
		return res.Contacts
	}

	// Normal: plaintext on disk, searchable with an excerpt.
	require.Equal(t, `"narwhalton"`, serviceRawFieldValue(t, db, value.ID))
	require.Len(t, searchable(false, "narwhalton"), 1)

	// normal -> secret: update definition, then re-encrypt values; index gone.
	_, appErr := svc.Update(ctx, u.ID, def.ID, fieldValueUpdateInput(def, models.RelationshipSensitivitySecret))
	require.Nil(t, appErr)
	raw := serviceRawFieldValue(t, db, value.ID)
	assert.True(t, strings.HasPrefix(raw, "encv1:"), "normal -> secret must seal the value, got %q", raw)
	assert.Empty(t, searchable(false, "narwhalton"))
	assert.Empty(t, searchable(true, "narwhalton"))
	var ftsRows int64
	require.NoError(t, db.Raw("SELECT COUNT(*) FROM field_values_fts WHERE rowid = ?", value.ID).Scan(&ftsRows).Error)
	assert.Zero(t, ftsRows, "a secret value must leave field_values_fts")

	// secret -> private: decrypt BEFORE definition update so the
	// field_definitions_fts_au trigger indexes the now-plaintext value.
	def.Sensitivity = models.RelationshipSensitivitySecret
	_, appErr = svc.Update(ctx, u.ID, def.ID, fieldValueUpdateInput(def, models.RelationshipSensitivityPrivate))
	require.Nil(t, appErr)
	raw = serviceRawFieldValue(t, db, value.ID)
	assert.Equal(t, `"narwhalton"`, raw, "secret -> private must decrypt to plaintext JSON")
	require.NoError(t, db.Raw("SELECT COUNT(*) FROM field_values_fts WHERE rowid = ?", value.ID).Scan(&ftsRows).Error)
	assert.EqualValues(t, 1, ftsRows, "the decrypted private value must be indexed")
	require.Len(t, searchable(true, "narwhalton"), 1, "secret -> private must become searchable on sensitive surfaces")
	assert.Empty(t, searchable(true, "narwhalton")[0].Excerpt, "private remains label-only")
	assert.Empty(t, searchable(false, "narwhalton"), "a non-sensitive surface must not see private")

	// private -> secret again, then secret -> normal: plaintext and excerpt return.
	def.Sensitivity = models.RelationshipSensitivityPrivate
	_, appErr = svc.Update(ctx, u.ID, def.ID, fieldValueUpdateInput(def, models.RelationshipSensitivitySecret))
	require.Nil(t, appErr)
	assert.True(t, strings.HasPrefix(serviceRawFieldValue(t, db, value.ID), "encv1:"))
	assert.Empty(t, searchable(true, "narwhalton"))

	def.Sensitivity = models.RelationshipSensitivitySecret
	_, appErr = svc.Update(ctx, u.ID, def.ID, fieldValueUpdateInput(def, models.RelationshipSensitivityNormal))
	require.Nil(t, appErr)
	assert.Equal(t, `"narwhalton"`, serviceRawFieldValue(t, db, value.ID))
	hits := searchable(false, "narwhalton")
	require.Len(t, hits, 1)
	assert.Contains(t, hits[0].Excerpt, "narwhalton")
}

func TestCustomFieldService_ReplaceFieldValues_SecretStoredEncryptedAndRoundTrips(t *testing.T) {
	db := dbtest.New(t)
	armServiceAtRest(t, db)
	u := cfUser(t, db, "cf-atrest-write")
	a := cfContact(t, db, u.ID, "Alice")
	def := cfDef(t, db, u.ID, "contact", "pin", "string", "secret", models.FieldConstraints{})

	values, appErr := NewCustomFieldService(db).ReplaceFieldValues(context.Background(), u.ID, a.VCardUID, models.FieldDefinitionTargetContact,
		[]models.FieldValueInput{{FieldDefinitionID: def.ID, Value: json.RawMessage(`"1234"`)}})
	require.Nil(t, appErr)
	require.Len(t, values, 1)
	assert.JSONEq(t, `"1234"`, string(values[0].Value), "the API response carries the decrypted value")
	assert.True(t, strings.HasPrefix(serviceRawFieldValue(t, db, values[0].ID), "encv1:"), "the row is ciphertext on disk")
}

func TestSearchCustomFields_ViewRejectsCiphertextAndRawReaderOnlySeesPlaintext(t *testing.T) {
	db := newSearchDB(t)
	armServiceAtRest(t, db)
	u := cfUser(t, db, "cf-atrest-search")
	a := cfContact(t, db, u.ID, "Alice")
	secretDef := cfDef(t, db, u.ID, "contact", "pin", "text", "secret", models.FieldConstraints{})
	normalDef := cfDef(t, db, u.ID, "contact", "school", "text", "normal", models.FieldConstraints{})
	privateDef := cfDef(t, db, u.ID, "contact", "diet", "text", "private", models.FieldConstraints{})
	secretVal := cfVal(t, db, secretDef, a.VCardUID, `"zebracodeword"`)
	normalVal := cfVal(t, db, normalDef, a.VCardUID, `"narwhalton"`)
	privateVal := cfVal(t, db, privateDef, a.VCardUID, `"quokkacodeword"`)

	// Secret is ciphertext on disk; normal/private stay plaintext.
	secretRaw := serviceRawFieldValue(t, db, secretVal.ID)
	assert.True(t, strings.HasPrefix(secretRaw, "encv1:"), "secret value must be ciphertext, got %q", secretRaw)
	assert.Equal(t, `"narwhalton"`, serviceRawFieldValue(t, db, normalVal.ID))
	assert.Equal(t, `"quokkacodeword"`, serviceRawFieldValue(t, db, privateVal.ID))

	// json_valid rejects ciphertext and the view excludes secret rows.
	var valid int
	require.NoError(t, db.Raw("SELECT json_valid(value) FROM field_values WHERE id = ?", secretVal.ID).Scan(&valid).Error)
	assert.Zero(t, valid, "SQLite json_valid must reject the ciphertext")
	var viewRows int64
	require.NoError(t, db.Raw("SELECT COUNT(*) FROM field_values_search_source WHERE field_value_id = ?", secretVal.ID).Scan(&viewRows).Error)
	assert.Zero(t, viewRows, "the search view must not include secret values")
	require.NoError(t, db.Raw("SELECT COUNT(*) FROM field_values_search_source WHERE field_value_id IN (?, ?)", normalVal.ID, privateVal.ID).Scan(&viewRows).Error)
	assert.EqualValues(t, 2, viewRows, "normal and private plaintext values remain in the view")

	// Even if a non-secret definition somehow held ciphertext, the view's
	// json_valid guard keeps it out of the index and the raw SQL reader.
	ct, err := atrest.Encrypt(`"cipherword"`)
	require.NoError(t, err)
	require.NoError(t, db.Exec(
		"INSERT INTO field_values (field_definition_id, user_id, entity_id, value) VALUES (?, ?, ?, ?)",
		normalDef.ID, u.ID, "22222222-2222-4222-8222-222222222222", ct,
	).Error)
	require.NoError(t, db.Raw("SELECT COUNT(*) FROM field_values_search_source WHERE field_definition_id = ?", normalDef.ID).Scan(&viewRows).Error)
	assert.EqualValues(t, 1, viewRows, "only the plaintext row for the definition is in the view; ciphertext is rejected by json_valid")

	// Search still finds normal (with excerpt) and private (label only), and
	// never secret/ciphertext.
	res, err := SearchPageScoped(db, u.ID, "narwhalton", 0, 0, nil, false)
	require.NoError(t, err)
	require.Len(t, res.Contacts, 1)
	assert.Contains(t, res.Contacts[0].Excerpt, "narwhalton")
	res, err = SearchPageScoped(db, u.ID, "quokkacodeword", 0, 0, nil, true)
	require.NoError(t, err)
	require.Len(t, res.Contacts, 1)
	assert.Empty(t, res.Contacts[0].Excerpt)
	for _, term := range []string{"zebracodeword", "cipherword"} {
		for _, sensitive := range []bool{false, true} {
			res, err = SearchPageScoped(db, u.ID, term, 0, 0, nil, sensitive)
			require.NoError(t, err)
			assert.Empty(t, res.Contacts, "term %q sensitive=%v must not match", term, sensitive)
		}
	}
}

func TestRepointContactAssociations_SealsSecretFieldValueRawUpdate(t *testing.T) {
	db, userID := newMergeDB(t)
	armServiceAtRest(t, db)
	keeper := makeMergeContact(t, db, userID, "Keeper")
	loser := makeMergeContact(t, db, userID, "Loser")
	secretDef := models.FieldDefinition{UserID: userID, Key: "pin", Label: "PIN", Target: "contact", Type: "string", Projection: "internal-only", Sensitivity: models.RelationshipSensitivitySecret}
	require.NoError(t, db.Create(&secretDef).Error)
	normalDef := models.FieldDefinition{UserID: userID, Key: "shoe", Label: "Shoe", Target: "contact", Type: "string", Projection: "internal-only", Sensitivity: models.RelationshipSensitivityNormal}
	require.NoError(t, db.Create(&normalDef).Error)

	require.NoError(t, db.Create(&models.FieldValue{FieldDefinitionID: secretDef.ID, UserID: userID, EntityID: keeper.VCardUID, Value: json.RawMessage(`"1111"`)}).Error)
	require.NoError(t, db.Create(&models.FieldValue{FieldDefinitionID: secretDef.ID, UserID: userID, EntityID: loser.VCardUID, Value: json.RawMessage(`"2222"`)}).Error)
	require.NoError(t, db.Create(&models.FieldValue{FieldDefinitionID: normalDef.ID, UserID: userID, EntityID: keeper.VCardUID, Value: json.RawMessage(`"42"`)}).Error)
	require.NoError(t, db.Create(&models.FieldValue{FieldDefinitionID: normalDef.ID, UserID: userID, EntityID: loser.VCardUID, Value: json.RawMessage(`"43"`)}).Error)

	conflicts, err := ComputeFieldValueConflicts(db, userID, keeper.VCardUID, loser.VCardUID)
	require.NoError(t, err)
	require.Len(t, conflicts, 2)
	byField := map[string]models.ContactMergeFieldConflict{}
	for _, c := range conflicts {
		byField[c.Field] = c
	}
	assert.Equal(t, `"1111"`, byField[secretDef.ID].KeeperValue, "the preview reads the decrypted secret value")
	assert.Equal(t, `"2222"`, byField[secretDef.ID].LoserValue)

	chosenSecret := `"9999"`
	chosenNormal := `"44"`
	_, err = RepointContactAssociations(db, userID, keeper, loser, conflicts, map[string]string{
		secretDef.ID: chosenSecret,
		normalDef.ID: chosenNormal,
	})
	require.NoError(t, err)

	var savedSecret, savedNormal models.FieldValue
	require.NoError(t, db.Where("entity_id = ? AND user_id = ? AND field_definition_id = ?", keeper.VCardUID, userID, secretDef.ID).First(&savedSecret).Error)
	require.NoError(t, db.Where("entity_id = ? AND user_id = ? AND field_definition_id = ?", keeper.VCardUID, userID, normalDef.ID).First(&savedNormal).Error)
	assert.JSONEq(t, chosenSecret, string(savedSecret.Value), "the merge resolution round-trips decrypted")
	assert.Equal(t, chosenNormal, serviceRawFieldValue(t, db, savedNormal.ID), "a normal merge value stays plaintext")
	rawSecret := serviceRawFieldValue(t, db, savedSecret.ID)
	assert.True(t, strings.HasPrefix(rawSecret, "encv1:"), "the merge raw UPDATE must seal a secret value, got %q", rawSecret)
	assert.NotContains(t, rawSecret, "9999")
}

func TestCustomFieldService_SensitivityTransitionFailuresRollBack(t *testing.T) {
	for _, tc := range []struct {
		name     string
		from, to string
	}{
		{"leaving secret decrypt failure", models.RelationshipSensitivitySecret, models.RelationshipSensitivityPrivate},
		{"entering secret encrypt failure", models.RelationshipSensitivityNormal, models.RelationshipSensitivitySecret},
	} {
		t.Run(tc.name, func(t *testing.T) {
			db := dbtest.New(t)
			armServiceAtRest(t, db)
			u := cfUser(t, db, "cf-atrest-fail-"+tc.from)
			a := cfContact(t, db, u.ID, "Alice")
			def := cfDef(t, db, u.ID, "contact", "school", "string", tc.from, models.FieldConstraints{})
			cfVal(t, db, def, a.VCardUID, `"narwhalton"`)
			require.NoError(t, db.Exec(`CREATE TRIGGER fv_block_update BEFORE UPDATE ON field_values BEGIN SELECT RAISE(ABORT,'blocked'); END`).Error)

			_, appErr := NewCustomFieldService(db).Update(context.Background(), u.ID, def.ID, fieldValueUpdateInput(def, tc.to))
			require.NotNil(t, appErr, "a failed value transform must surface as an error, not fail open")
			assert.Equal(t, 500, appErr.HTTPStatus)

			var reloaded models.FieldDefinition
			require.NoError(t, db.First(&reloaded, "id = ?", def.ID).Error)
			assert.Equal(t, tc.from, reloaded.Sensitivity, "the definition update must roll back with the failed value transform")
		})
	}
}

func TestRepointContactAssociations_SealFailurePropagates(t *testing.T) {
	db, userID := newMergeDB(t)
	keeper := makeMergeContact(t, db, userID, "Keeper")
	loser := makeMergeContact(t, db, userID, "Loser")

	_, err := RepointContactAssociations(db, userID, keeper, loser,
		[]models.ContactMergeFieldConflict{{Field: "missing-definition", Label: "Missing"}},
		map[string]string{"missing-definition": `"value"`},
	)
	require.Error(t, err)
	assert.Contains(t, err.Error(), "sealing field value")
}

func TestAccountBundle_SecretCustomFieldValuesExportedPlaintextWhenEncryptedAtRest(t *testing.T) {
	db := dbtest.New(t)
	armServiceAtRest(t, db)
	owner := bundleTestUser(t, db, "bundle-atrest-owner")
	contact := models.Contact{UserID: owner.ID, Firstname: "Ada"}
	require.NoError(t, db.Create(&contact).Error)

	contactDef := models.FieldDefinition{
		UserID: owner.ID, Label: "PIN", Key: "pin", Target: models.FieldDefinitionTargetContact,
		Type: models.FieldTypeString, Projection: "internal-only", Sensitivity: models.RelationshipSensitivitySecret,
	}
	require.NoError(t, db.Create(&contactDef).Error)
	contactVal := models.FieldValue{FieldDefinitionID: contactDef.ID, UserID: owner.ID, EntityID: contact.VCardUID, Value: json.RawMessage(`"bundle-secret-contact"`)}
	require.NoError(t, db.Create(&contactVal).Error)
	assert.True(t, strings.HasPrefix(serviceRawFieldValue(t, db, contactVal.ID), "encv1:"))

	org := models.Entity{UserID: owner.ID, Kind: models.EntityKindOrganisation, Name: "Acme"}
	require.NoError(t, db.Create(&org).Error)
	entityDef := models.FieldDefinition{
		UserID: owner.ID, Label: "Tax id", Key: "tax_id", Target: models.FieldDefinitionTargetOrganisation,
		Type: models.FieldTypeString, Projection: "internal-only", Sensitivity: models.RelationshipSensitivitySecret,
	}
	require.NoError(t, db.Create(&entityDef).Error)
	entityVal := models.FieldValue{FieldDefinitionID: entityDef.ID, UserID: owner.ID, EntityID: org.ID, Value: json.RawMessage(`"bundle-secret-entity"`)}
	require.NoError(t, db.Create(&entityVal).Error)
	assert.True(t, strings.HasPrefix(serviceRawFieldValue(t, db, entityVal.ID), "encv1:"))

	bundle, _, err := BuildAccountBundle(db, owner.ID, "")
	require.NoError(t, err)
	require.Len(t, bundle.Plan.CustomFieldValues, 1)
	assert.JSONEq(t, `"bundle-secret-contact"`, string(bundle.Plan.CustomFieldValues[0].Value), "the account bundle is a full-fidelity plaintext export")
	require.Len(t, bundle.Plan.EntityFieldValues, 1)
	assert.JSONEq(t, `"bundle-secret-entity"`, string(bundle.Plan.EntityFieldValues[0].Value))

	encoded, err := json.Marshal(bundle)
	require.NoError(t, err)
	assert.Contains(t, string(encoded), "bundle-secret-contact")
	assert.Contains(t, string(encoded), "bundle-secret-entity")
	assert.NotContains(t, string(encoded), "encv1:")
}
