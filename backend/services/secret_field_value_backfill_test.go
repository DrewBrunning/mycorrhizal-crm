package services

import (
	"strings"
	"testing"

	"mycorrhizal/atrest"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// Issue #3728: the one-shot startup backfill encrypts pre-existing plaintext
// values of secret custom-field definitions only, is idempotent, and records
// completion in the data_backfills ledger.

func TestEncryptSecretFieldValuesAtRest_EncryptsOnlySecretValuesOnce(t *testing.T) {
	db := dbtest.New(t)
	armServiceAtRest(t, db)
	u := cfUser(t, db, "fv-backfill")
	secretDef := models.FieldDefinition{UserID: u.ID, Label: "PIN", Key: "pin", Target: "contact", Type: "string", Projection: "internal-only", Sensitivity: models.RelationshipSensitivitySecret}
	normalDef := models.FieldDefinition{UserID: u.ID, Label: "School", Key: "school", Target: "contact", Type: "string", Projection: "internal-only", Sensitivity: models.RelationshipSensitivityNormal}
	privateDef := models.FieldDefinition{UserID: u.ID, Label: "Diet", Key: "diet", Target: "contact", Type: "string", Projection: "internal-only", Sensitivity: models.RelationshipSensitivityPrivate}
	require.NoError(t, db.Create(&secretDef).Error)
	require.NoError(t, db.Create(&normalDef).Error)
	require.NoError(t, db.Create(&privateDef).Error)

	insertRaw := func(defID, entityID, value string) uint {
		t.Helper()
		require.NoError(t, db.Exec(
			"INSERT INTO field_values (created_at, updated_at, field_definition_id, user_id, entity_id, value) VALUES (datetime('now'), datetime('now'), ?, ?, ?, ?)",
			defID, u.ID, entityID, value,
		).Error)
		var id uint
		require.NoError(t, db.Raw("SELECT id FROM field_values WHERE field_definition_id = ? AND entity_id = ?", defID, entityID).Scan(&id).Error)
		return id
	}
	secretID := insertRaw(secretDef.ID, "11111111-1111-4111-8111-111111111111", `"secret-backfill-word"`)
	normalID := insertRaw(normalDef.ID, "11111111-1111-4111-8111-111111111111", `"normal-backfill-word"`)
	privateID := insertRaw(privateDef.ID, "11111111-1111-4111-8111-111111111111", `"private-backfill-word"`)

	// Pre-existing rows are plaintext before the backfill.
	require.Equal(t, `"secret-backfill-word"`, serviceRawFieldValue(t, db, secretID))

	stats, err := EncryptSecretFieldValuesAtRest(db)
	require.NoError(t, err)
	assert.False(t, stats.AlreadyDone)
	assert.EqualValues(t, 1, stats.ValuesScanned)
	assert.EqualValues(t, 1, stats.ValuesEncrypted)

	rawSecret := serviceRawFieldValue(t, db, secretID)
	assert.True(t, strings.HasPrefix(rawSecret, atrest.CiphertextPrefix), "pre-existing secret value must be encrypted, got %q", rawSecret)
	assert.NotContains(t, rawSecret, "secret-backfill-word")
	assert.Equal(t, `"normal-backfill-word"`, serviceRawFieldValue(t, db, normalID), "normal values stay plaintext")
	assert.Equal(t, `"private-backfill-word"`, serviceRawFieldValue(t, db, privateID), "private values stay plaintext")

	var loaded models.FieldValue
	require.NoError(t, db.First(&loaded, secretID).Error)
	assert.JSONEq(t, `"secret-backfill-word"`, string(loaded.Value), "the encrypted row round-trips through GORM")

	var ledgerCount int64
	require.NoError(t, db.Table("data_backfills").
		Where("name = ? AND version = ?", SecretFieldValueBackfillName, SecretFieldValueBackfillVersion).
		Count(&ledgerCount).Error)
	assert.EqualValues(t, 1, ledgerCount, "the backfill records completion in the data_backfills ledger")

	// Second run is short-circuited by the ledger and changes nothing.
	again, err := EncryptSecretFieldValuesAtRest(db)
	require.NoError(t, err)
	assert.True(t, again.AlreadyDone)
	assert.Zero(t, again.ValuesEncrypted)
	assert.Equal(t, rawSecret, serviceRawFieldValue(t, db, secretID))

	// Crash-before-ledger rerun: deleting the ledger row and running again is
	// idempotent — already-prefixed ciphertext is not re-encrypted.
	require.NoError(t, db.Exec("DELETE FROM data_backfills WHERE name = ?", SecretFieldValueBackfillName).Error)
	rerun, err := EncryptSecretFieldValuesAtRest(db)
	require.NoError(t, err)
	assert.False(t, rerun.AlreadyDone)
	assert.Zero(t, rerun.ValuesScanned, "already-sealed rows are skipped")
	assert.Zero(t, rerun.ValuesEncrypted)
	assert.Equal(t, rawSecret, serviceRawFieldValue(t, db, secretID), "ciphertext is byte-identical across a rerun")
	require.NoError(t, db.Table("data_backfills").
		Where("name = ? AND version = ?", SecretFieldValueBackfillName, SecretFieldValueBackfillVersion).
		Count(&ledgerCount).Error)
	assert.EqualValues(t, 1, ledgerCount)
}

func TestEncryptSecretFieldValuesAtRest_ErrorPaths(t *testing.T) {
	t.Run("ledger read failure", func(t *testing.T) {
		db := dbtest.New(t)
		dbtest.HideTable(t, db, "data_backfills")
		_, err := EncryptSecretFieldValuesAtRest(db)
		require.Error(t, err)
	})

	t.Run("row load failure", func(t *testing.T) {
		db := dbtest.New(t)
		armServiceAtRest(t, db)
		dbtest.HideTable(t, db, "field_values")
		_, err := EncryptSecretFieldValuesAtRest(db)
		require.Error(t, err)
	})

	t.Run("row update failure", func(t *testing.T) {
		db := dbtest.New(t)
		armServiceAtRest(t, db)
		u := cfUser(t, db, "fv-backfill-upd-err")
		def := models.FieldDefinition{UserID: u.ID, Label: "PIN", Key: "pin", Target: "contact", Type: "string", Projection: "internal-only", Sensitivity: models.RelationshipSensitivitySecret}
		require.NoError(t, db.Create(&def).Error)
		require.NoError(t, db.Exec(
			"INSERT INTO field_values (created_at, updated_at, field_definition_id, user_id, entity_id, value) VALUES (datetime('now'), datetime('now'), ?, ?, ?, ?)",
			def.ID, u.ID, "11111111-1111-4111-8111-111111111111", `"plain"`,
		).Error)
		require.NoError(t, db.Exec(`CREATE TRIGGER fv_block_update BEFORE UPDATE ON field_values BEGIN SELECT RAISE(ABORT,'blocked'); END`).Error)
		_, err := EncryptSecretFieldValuesAtRest(db)
		require.Error(t, err)
	})

	t.Run("ledger insert failure rolls back row updates", func(t *testing.T) {
		db := dbtest.New(t)
		armServiceAtRest(t, db)
		u := cfUser(t, db, "fv-backfill-ledger-err")
		def := models.FieldDefinition{UserID: u.ID, Label: "PIN", Key: "pin", Target: "contact", Type: "string", Projection: "internal-only", Sensitivity: models.RelationshipSensitivitySecret}
		require.NoError(t, db.Create(&def).Error)
		require.NoError(t, db.Exec(
			"INSERT INTO field_values (created_at, updated_at, field_definition_id, user_id, entity_id, value) VALUES (datetime('now'), datetime('now'), ?, ?, ?, ?)",
			def.ID, u.ID, "11111111-1111-4111-8111-111111111111", `"plain"`,
		).Error)
		var id uint
		require.NoError(t, db.Raw("SELECT id FROM field_values WHERE field_definition_id = ?", def.ID).Scan(&id).Error)
		require.NoError(t, db.Exec(`CREATE TRIGGER block_ledger_insert BEFORE INSERT ON data_backfills BEGIN SELECT RAISE(ABORT,'blocked'); END`).Error)
		_, err := EncryptSecretFieldValuesAtRest(db)
		require.Error(t, err)
		assert.Equal(t, `"plain"`, serviceRawFieldValue(t, db, id), "a failed ledger write rolls the row update back")
	})
}

func TestEncryptSecretFieldValuesAtRest_NilDBAndUnarmed(t *testing.T) {
	stats, err := EncryptSecretFieldValuesAtRest(nil)
	require.NoError(t, err)
	assert.False(t, stats.AlreadyDone)

	atrest.ResetForTest()
	db := dbtest.New(t)
	u := cfUser(t, db, "fv-backfill-unarmed")
	def := models.FieldDefinition{UserID: u.ID, Label: "PIN", Key: "pin", Target: "contact", Type: "string", Projection: "internal-only", Sensitivity: models.RelationshipSensitivitySecret}
	require.NoError(t, db.Create(&def).Error)
	require.NoError(t, db.Exec(
		"INSERT INTO field_values (created_at, updated_at, field_definition_id, user_id, entity_id, value) VALUES (datetime('now'), datetime('now'), ?, ?, ?, ?)",
		def.ID, u.ID, "11111111-1111-4111-8111-111111111111", `"plain"`,
	).Error)
	var id uint
	require.NoError(t, db.Raw("SELECT id FROM field_values WHERE field_definition_id = ?", def.ID).Scan(&id).Error)

	stats, err = EncryptSecretFieldValuesAtRest(db)
	require.NoError(t, err)
	assert.False(t, stats.AlreadyDone)
	assert.Zero(t, stats.ValuesEncrypted)
	assert.Equal(t, `"plain"`, serviceRawFieldValue(t, db, id), "unarmed engine leaves rows unchanged")

	var ledgerCount int64
	require.NoError(t, db.Table("data_backfills").
		Where("name = ? AND version = ?", SecretFieldValueBackfillName, SecretFieldValueBackfillVersion).
		Count(&ledgerCount).Error)
	assert.Zero(t, ledgerCount, "an unarmed no-op must not record completion")
}
