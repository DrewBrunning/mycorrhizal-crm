package services

import (
	"fmt"

	"gorm.io/gorm"

	"mycorrhizal/logger"
	"mycorrhizal/models"
)

// Hobby-preference and custom-field projection-echo cleanup, a one-shot
// startup backfill (GHSA-vc54-fx27-hrjw), the sibling of
// StripProjectedRelatedEchoes.
//
// Before the write-path fix (models.SuppressPreferenceAndFieldProjectionEcho),
// CardDAV PUT, the REST/MCP full-overwrite PUT, bulk field update and wedding
// sync stored the read-time projections of hobby preferences
// (Card.PersonalInfo{Kind:"hobby"}) and vcard:X- custom fields
// (Passthrough.VCard) as the contact's own data. A stored copy escapes the
// preference's or definition's sensitivity filter, outlives the source row,
// and (for a field) shadows later value changes.
//
// This job strips every stored entry that is an exact copy of a CURRENT
// projection, at any sensitivity (and, for a field, retired or not): a hobby
// with a current hobby preference's value, an X- property with a current field
// value's name and value. For a normal source it is lossless, because the
// projection re-emits the same value; for a private/secret source it closes the
// leak. Kept: a hobby entry with CRM metadata (Envelope.PersonalInfoMeta) —
// Card.PersonalInfo is the canonical hobby home (issue #1738) and metadata
// marks a real entry, not an echo — and anything no current source projects
// (imported values, stale or edited copies, echoes of deleted rows, which
// cannot be told apart). Soft-deleted contacts are included. Saving a live
// contact bumps its revision, so DAV clients refetch.
//
// Runs once per database through migration 000052's data_backfills ledger;
// re-running after a crash before the ledger write is safe (idempotent).
const (
	// ProjectionEchoBackfillName is the data_backfills.name ledger key.
	ProjectionEchoBackfillName = "contacts.preference_field_projection_echo_strip"
	// ProjectionEchoBackfillVersion bumps if the rules change.
	ProjectionEchoBackfillVersion = 1
)

// ProjectionEchoBackfillStats reports what a run did.
type ProjectionEchoBackfillStats struct {
	ContactsScanned int64 `json:"contacts_scanned"`
	ContactsUpdated int64 `json:"contacts_updated"`
	HobbiesRemoved  int64 `json:"hobbies_removed"`
	FieldsRemoved   int64 `json:"fields_removed"`
	AlreadyDone     bool  `json:"already_done"`
}

// StripProjectedPreferenceAndFieldEchoes performs the one-shot cleanup
// described in the file comment. A nil db is a no-op.
func StripProjectedPreferenceAndFieldEchoes(db *gorm.DB) (*ProjectionEchoBackfillStats, error) {
	stats := &ProjectionEchoBackfillStats{}
	if db == nil {
		return stats, nil
	}

	var n int64
	if err := db.Table("data_backfills").
		Where("name = ? AND version = ?", ProjectionEchoBackfillName, ProjectionEchoBackfillVersion).
		Count(&n).Error; err != nil {
		return stats, fmt.Errorf("projection echo backfill (read ledger): %w", err)
	}
	if n > 0 {
		stats.AlreadyDone = true
		logger.Info().Msg("projection echo backfill: already complete, skipping")
		return stats, nil
	}

	// Only a contact with a hobby preference or an X- field value can hold an
	// echo of one, so those rows drive the scan.
	type owner struct {
		UserID   uint
		EntityID string
	}
	var owners []owner
	if err := db.Raw(`
		SELECT user_id, entity_id FROM preferences
		 WHERE category = ? AND deleted_at IS NULL
		UNION
		SELECT field_values.user_id, field_values.entity_id FROM field_values
		  JOIN field_definitions ON field_definitions.id = field_values.field_definition_id
		 WHERE field_definitions.user_id = field_values.user_id AND field_definitions.projection LIKE ?
		ORDER BY 1, 2`, models.PreferenceCategoryHobby, "vcard:%").Scan(&owners).Error; err != nil {
		return stats, fmt.Errorf("projection echo backfill (load owners): %w", err)
	}

	for _, o := range owners {
		err := db.Transaction(func(tx *gorm.DB) error {
			var contact models.Contact
			res := tx.Unscoped().Where("user_id = ? AND vcard_uid = ?", o.UserID, o.EntityID).Limit(1).Find(&contact)
			if res.Error != nil {
				return fmt.Errorf("projection echo backfill (load contact): %w", res.Error)
			}
			if res.RowsAffected == 0 {
				return nil // a preference/value on a non-contact entity: nothing stored to strip
			}
			stats.ContactsScanned++
			if len(contact.Card.PersonalInfo) == 0 && len(contact.Passthrough.VCard) == 0 {
				return nil
			}
			hobbies, err := models.ProjectedHobbyValues(tx, o.UserID, o.EntityID)
			if err != nil {
				return fmt.Errorf("projection echo backfill (load hobbies): %w", err)
			}
			fields, err := models.ProjectedCustomFieldKeys(tx, o.UserID, o.EntityID)
			if err != nil {
				return fmt.Errorf("projection echo backfill (load fields): %w", err)
			}
			keptPI, hobbiesRemoved := models.DropProjectedHobbies(contact.Card.PersonalInfo, hobbies, contact.CRM.PersonalInfoMeta)
			keptVC, fieldsRemoved := models.DropProjectedCustomFields(contact.Passthrough.VCard, fields)
			if hobbiesRemoved == 0 && fieldsRemoved == 0 {
				return nil
			}
			if contact.DeletedAt.Valid {
				// A trashed contact cannot go through Save (its revision CAS
				// refuses soft-deleted rows, ADR 0018): rewrite the two columns
				// through the model so the at-rest serializer still applies.
				card, pass := contact.Card, contact.Passthrough
				card.PersonalInfo, pass.VCard = keptPI, keptVC
				if err := tx.Unscoped().Model(&models.Contact{}).Where("id = ?", contact.ID).
					Select("card", "passthrough").
					UpdateColumns(&models.Contact{Card: card, Passthrough: pass}).Error; err != nil {
					return fmt.Errorf("projection echo backfill (rewrite trashed contact id=%d): %w", contact.ID, err)
				}
			} else {
				record := models.RecordForContact(&contact, "", nil)
				record.Card.PersonalInfo = keptPI
				record.Passthrough.VCard = keptVC
				models.ApplyRecordToContact(&contact, record, "")
				if err := tx.Save(&contact).Error; err != nil {
					return fmt.Errorf("projection echo backfill (save contact id=%d): %w", contact.ID, err)
				}
			}
			stats.ContactsUpdated++
			stats.HobbiesRemoved += int64(hobbiesRemoved)
			stats.FieldsRemoved += int64(fieldsRemoved)
			return nil
		})
		if err != nil {
			return stats, err
		}
	}

	if err := db.Exec(
		`INSERT INTO data_backfills (name, version, completed_at) VALUES (?, ?, ?)`,
		ProjectionEchoBackfillName, ProjectionEchoBackfillVersion, Now().UTC(),
	).Error; err != nil {
		return stats, fmt.Errorf("projection echo backfill (record completion): %w", err)
	}

	logger.Info().
		Int64("contacts_scanned", stats.ContactsScanned).
		Int64("contacts_updated", stats.ContactsUpdated).
		Int64("hobbies_removed", stats.HobbiesRemoved).
		Int64("fields_removed", stats.FieldsRemoved).
		Msg("projection echo backfill complete")
	return stats, nil
}
