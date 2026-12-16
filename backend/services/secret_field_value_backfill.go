package services

import (
	"fmt"

	"mycorrhizal/atrest"
	"mycorrhizal/logger"
	"mycorrhizal/models"

	"gorm.io/gorm"
)

// Secret custom-field value encryption backfill (issue #3728).
//
// Before the write-path fix (FieldValue.BeforeSave + sensitivity-transition
// handling), every field_values.value row was stored as plaintext, including
// values whose definition sensitivity was "secret". This one-shot startup job
// seals those pre-existing secret values with atrest.Encrypt, scoped by the
// value's own user_id matching its definition's user_id. normal and private
// values are deliberately left plaintext (the search view and FTS triggers
// read them in SQL and cannot decrypt).
//
// Runs once per database through migration 000052's data_backfills ledger;
// re-running after a crash before the ledger write is safe because the scan
// skips rows that already carry the ciphertext prefix. When at-rest encryption
// is not armed (no key configured / tests) it is a no-op and does not record
// completion.
const (
	// SecretFieldValueBackfillName is the data_backfills.name ledger key.
	SecretFieldValueBackfillName = "field_values.secret_atrest_encrypt"
	// SecretFieldValueBackfillVersion bumps if the rules change.
	SecretFieldValueBackfillVersion = 1
)

// SecretFieldValueBackfillStats reports what a run did.
type SecretFieldValueBackfillStats struct {
	ValuesScanned   int64 `json:"values_scanned"`
	ValuesEncrypted int64 `json:"values_encrypted"`
	AlreadyDone     bool  `json:"already_done"`
}

// EncryptSecretFieldValuesAtRest performs the one-shot encryption described
// in the file comment. A nil db is a no-op.
func EncryptSecretFieldValuesAtRest(db *gorm.DB) (*SecretFieldValueBackfillStats, error) {
	stats := &SecretFieldValueBackfillStats{}
	if db == nil {
		return stats, nil
	}

	var n int64
	if err := db.Table("data_backfills").
		Where("name = ? AND version = ?", SecretFieldValueBackfillName, SecretFieldValueBackfillVersion).
		Count(&n).Error; err != nil {
		return stats, fmt.Errorf("secret field value backfill (read ledger): %w", err)
	}
	if n > 0 {
		stats.AlreadyDone = true
		logger.Info().Msg("secret field value backfill: already complete, skipping")
		return stats, nil
	}

	if !atrest.Armed() {
		logger.Info().Msg("secret field value backfill: at-rest encryption not armed, skipping")
		return stats, nil
	}

	type row struct {
		ID     uint   `gorm:"column:id"`
		UserID uint   `gorm:"column:user_id"`
		Value  string `gorm:"column:value"`
	}
	var rows []row
	if err := db.Table("field_values").
		Select("field_values.id AS id, field_values.user_id AS user_id, field_values.value AS value").
		Joins("JOIN field_definitions ON field_definitions.id = field_values.field_definition_id AND field_definitions.user_id = field_values.user_id").
		Where("field_definitions.sensitivity = ?", models.RelationshipSensitivitySecret).
		Where("field_values.value IS NOT NULL AND field_values.value <> ''").
		Where("field_values.value NOT LIKE ?", atrest.CiphertextPrefix+"%").
		Order("field_values.id").
		Scan(&rows).Error; err != nil {
		return stats, fmt.Errorf("secret field value backfill (load rows): %w", err)
	}

	txErr := db.Transaction(func(tx *gorm.DB) error {
		for _, r := range rows {
			stats.ValuesScanned++
			sealed, err := atrest.Encrypt(r.Value)
			if err != nil { // # pragma: no cover — AES-GCM seal fails only on an impossible key/rand error; keys are validated at boot
				return fmt.Errorf("field value id=%d encrypt: %w", r.ID, err)
			}
			if err := tx.Exec(
				"UPDATE field_values SET value = ? WHERE id = ? AND user_id = ? AND value = ?",
				sealed, r.ID, r.UserID, r.Value,
			).Error; err != nil {
				return fmt.Errorf("field value id=%d update: %w", r.ID, err)
			}
			stats.ValuesEncrypted++
		}
		if err := tx.Exec(
			`INSERT INTO data_backfills (name, version, completed_at) VALUES (?, ?, ?)`,
			SecretFieldValueBackfillName, SecretFieldValueBackfillVersion, Now().UTC(),
		).Error; err != nil {
			return fmt.Errorf("record completion: %w", err)
		}
		return nil
	})
	if txErr != nil {
		return stats, fmt.Errorf("secret field value backfill: %w", txErr)
	}

	logger.Info().
		Int64("values_scanned", stats.ValuesScanned).
		Int64("values_encrypted", stats.ValuesEncrypted).
		Msg("secret field value backfill complete")
	return stats, nil
}
