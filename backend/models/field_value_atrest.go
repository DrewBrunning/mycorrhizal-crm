package models

import (
	"database/sql"
	"encoding/json"
	"fmt"

	"mycorrhizal/atrest"

	"gorm.io/gorm"
)

// Issue #3728: field_values.value is a mixed plaintext/ciphertext column.
// Only values whose FieldDefinition sensitivity is "secret" are sealed at
// rest; normal and private values stay plaintext because the
// field_values_search_source view and the FTS triggers from migration 000100
// read them directly in SQL (SQL cannot decrypt). The read side is the
// encryptedjsonpassthrough serializer on FieldValue.Value; this file is the
// write side: the BeforeSave hook, plus helpers used by the raw-SQL merge
// write and the sensitivity-transition paths.

// FieldDefinitionSensitivity loads the sensitivity of a definition scoped by
// its owning user. A missing definition is an error (never fail open).
func FieldDefinitionSensitivity(db *gorm.DB, userID uint, definitionID string) (string, error) {
	if db == nil {
		return "", fmt.Errorf("field definition sensitivity: db handle required")
	}
	var row struct {
		Sensitivity string `gorm:"column:sensitivity"`
	}
	res := db.Table("field_definitions").
		Select("sensitivity").
		Where("id = ? AND user_id = ?", definitionID, userID).
		Limit(1).
		Scan(&row)
	if res.Error != nil {
		return "", fmt.Errorf("field definition sensitivity lookup: %w", res.Error)
	}
	if row.Sensitivity == "" {
		return "", fmt.Errorf("field definition %q not found for user %d: %w", definitionID, userID, gorm.ErrRecordNotFound)
	}
	return row.Sensitivity, nil
}

// SealFieldValueForDefinition normalizes a plaintext JSON or legacy ciphertext
// string for storage under definitionID: plaintext for normal/private, sealed
// with atrest.Encrypt for secret. It is the raw-SQL write path helper (the
// contact-merge conflict resolution UPDATE).
func SealFieldValueForDefinition(tx *gorm.DB, userID uint, definitionID, raw string) (string, error) {
	plain, err := atrest.Decrypt(raw)
	if err != nil {
		return "", fmt.Errorf("field value at-rest decrypt: %w", err)
	}
	sensitivity, err := FieldDefinitionSensitivity(tx, userID, definitionID)
	if err != nil {
		return "", err
	}
	if sensitivity == RelationshipSensitivitySecret {
		sealed, err := atrest.Encrypt(plain)
		if err != nil { // # pragma: no cover — AES-GCM seal fails only on an impossible key/rand error; keys are validated at boot
			return "", fmt.Errorf("field value at-rest encrypt: %w", err)
		}
		return sealed, nil
	}
	return plain, nil
}

// BeforeSave enforces the at-rest representation for a FieldValue write. It
// decrypts any prefixed value already in the field (so a re-save never
// double-encrypts), loads the definition's sensitivity scoped by UserID, and
// seals with atrest.Encrypt exactly when the definition is secret. Any lookup
// or crypto error aborts the write; it never falls back to plaintext.
func (fv *FieldValue) BeforeSave(tx *gorm.DB) error {
	// A bulk map update (Model(&FieldValue{}).Where(...).Update("value", ...))
	// hands the hook GORM's zero-value model; production writes use Create/Save
	// or the explicit merge raw-SQL path, both of which carry the identity.
	if fv.FieldDefinitionID == "" || fv.UserID == 0 {
		return nil
	}
	if tx == nil {
		return fmt.Errorf("field value at-rest encryption: db handle required")
	}
	plain, err := atrest.Decrypt(string(fv.Value))
	if err != nil {
		return fmt.Errorf("field value at-rest decrypt: %w", err)
	}
	sensitivity, err := FieldDefinitionSensitivity(tx, fv.UserID, fv.FieldDefinitionID)
	if err != nil {
		return fmt.Errorf("field value at-rest sensitivity lookup: %w", err)
	}
	if len(fv.Value) == 0 && plain == "" {
		return nil
	}
	if sensitivity == RelationshipSensitivitySecret {
		sealed, err := atrest.Encrypt(plain)
		if err != nil { // # pragma: no cover — AES-GCM seal fails only on an impossible key/rand error; keys are validated at boot
			return fmt.Errorf("field value at-rest encrypt: %w", err)
		}
		fv.Value = json.RawMessage(sealed)
		return nil
	}
	fv.Value = json.RawMessage(plain)
	return nil
}

// transformFieldValuesForDefinition rewrites every value of definitionID for
// userID in place: seal=true decrypts any current representation then encrypts
// it for a secret definition; seal=false decrypts it to plaintext. It uses raw
// UPDATEs (firing field_values_fts_au) so callers control trigger ordering
// around the field_definitions update. Returns the number of rows rewritten.
func transformFieldValuesForDefinition(tx *gorm.DB, userID uint, definitionID string, seal bool) (int64, error) {
	type row struct {
		ID    uint           `gorm:"column:id"`
		Value sql.NullString `gorm:"column:value"`
	}
	var rows []row
	if err := tx.Table("field_values").
		Select("id, value").
		Where("user_id = ? AND field_definition_id = ?", userID, definitionID).
		Order("id").
		Scan(&rows).Error; err != nil {
		return 0, err
	}
	var changed int64
	for _, r := range rows {
		if !r.Value.Valid {
			continue
		}
		plain, err := atrest.Decrypt(r.Value.String)
		if err != nil {
			return 0, fmt.Errorf("field value id=%d at-rest decrypt: %w", r.ID, err)
		}
		out := plain
		if seal {
			out, err = atrest.Encrypt(plain)
			if err != nil { // # pragma: no cover — AES-GCM seal fails only on an impossible key/rand error; keys are validated at boot
				return 0, fmt.Errorf("field value id=%d at-rest encrypt: %w", r.ID, err)
			}
		}
		if err := tx.Exec(
			"UPDATE field_values SET value = ? WHERE id = ? AND user_id = ? AND field_definition_id = ?",
			out, r.ID, userID, definitionID,
		).Error; err != nil {
			return 0, err
		}
		changed++
	}
	return changed, nil
}

// SealFieldValuesForDefinition encrypts every value of a definition that has
// just transitioned into secret (called in the same transaction after the
// definition update).
func SealFieldValuesForDefinition(tx *gorm.DB, userID uint, definitionID string) (int64, error) {
	return transformFieldValuesForDefinition(tx, userID, definitionID, true)
}

// DecryptFieldValuesForDefinition decrypts every value of a definition that is
// leaving secret. Called BEFORE the definition update so the
// field_definitions_fts_au trigger indexes plaintext values when the
// definition becomes normal/private.
func DecryptFieldValuesForDefinition(tx *gorm.DB, userID uint, definitionID string) (int64, error) {
	return transformFieldValuesForDefinition(tx, userID, definitionID, false)
}
