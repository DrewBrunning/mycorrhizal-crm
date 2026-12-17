package services

import (
	"fmt"

	"gorm.io/gorm"

	"mycorrhizal/logger"
	"mycorrhizal/models"
)

// RELATED projection-echo cleanup, a one-shot startup backfill
// (GHSA-vc54-fx27-hrjw).
//
// Before the write-path fix (models.SuppressRelationshipProjectionEcho), a
// client or server path that read a contact's record and saved it back —
// CardDAV PUT, the REST/MCP full-overwrite PUT, bulk field update, wedding
// sync — stored the read-time RELATED projection of the contact's confirmed
// relationship edges as Card.RelatedTo passthrough. A stored copy escapes the
// edge's sensitivity filter (it kept serving after the edge was marked
// private/secret) and outlives the edge.
//
// This job strips every stored RELATED (target, type) pair that a CURRENT
// confirmed edge projects onto that contact, at any sensitivity:
//
//   - for a normal edge it is lossless: the projection still emits the same
//     value on every read;
//   - for a private/secret edge it is the leak fix: the edge's sensitivity
//     governs again, and include_sensitive surfaces still project it.
//
// A pair no current edge projects is kept: an imported RELATED and an echo of
// a since-deleted edge cannot be told apart, so the cleanup cannot remove
// ghosts of deleted edges without risking real imported data (a recorded
// maintainer decision). Soft-deleted contacts are included, so an undo does
// not bring an echo back. Saving bumps the contact revision, so DAV clients
// refetch the corrected card.
//
// Runs once per database through migration 000052's data_backfills ledger.
// Re-running after a crash before the ledger write is safe: the strip is
// idempotent.
const (
	// RelatedEchoBackfillName is the data_backfills.name ledger key.
	RelatedEchoBackfillName = "contacts.related_projection_echo_strip"
	// RelatedEchoBackfillVersion bumps if the rules change and processed data
	// must be revisited.
	RelatedEchoBackfillVersion = 1
)

// RelatedEchoBackfillStats reports what a run did.
type RelatedEchoBackfillStats struct {
	ContactsScanned  int64 `json:"contacts_scanned"`
	ContactsUpdated  int64 `json:"contacts_updated"`
	RelationsRemoved int64 `json:"relations_removed"`
	AlreadyDone      bool  `json:"already_done"`
}

// StripProjectedRelatedEchoes performs the one-shot cleanup described in the
// file comment. A nil db is a no-op.
func StripProjectedRelatedEchoes(db *gorm.DB) (*RelatedEchoBackfillStats, error) {
	stats := &RelatedEchoBackfillStats{}
	if db == nil {
		return stats, nil
	}

	var n int64
	if err := db.Table("data_backfills").
		Where("name = ? AND version = ?", RelatedEchoBackfillName, RelatedEchoBackfillVersion).
		Count(&n).Error; err != nil {
		return stats, fmt.Errorf("RELATED echo backfill (read ledger): %w", err)
	}
	if n > 0 {
		stats.AlreadyDone = true
		logger.Info().Msg("RELATED echo backfill: already complete, skipping")
		return stats, nil
	}

	// Only a contact that is an endpoint of a confirmed edge can hold an echo
	// of one, so the edges drive the scan.
	var edges []models.RelationshipEdge
	if err := db.Where("status = ?", models.RelationshipStatusConfirmed).
		Order("user_id ASC, id ASC").Find(&edges).Error; err != nil {
		return stats, fmt.Errorf("RELATED echo backfill (load edges): %w", err)
	}
	type endpoint struct {
		userID uint
		uid    string
	}
	byContact := map[endpoint][]models.RelationshipEdge{}
	var order []endpoint
	add := func(k endpoint, e models.RelationshipEdge) {
		if _, seen := byContact[k]; !seen {
			order = append(order, k)
		}
		byContact[k] = append(byContact[k], e)
	}
	for _, e := range edges {
		add(endpoint{e.UserID, e.SourceID}, e)
		if e.TargetID != e.SourceID {
			add(endpoint{e.UserID, e.TargetID}, e)
		}
	}

	for _, k := range order {
		err := db.Transaction(func(tx *gorm.DB) error {
			var contact models.Contact
			res := tx.Unscoped().Where("user_id = ? AND vcard_uid = ?", k.userID, k.uid).Limit(1).Find(&contact)
			if res.Error != nil {
				return fmt.Errorf("RELATED echo backfill (load contact): %w", res.Error)
			}
			if res.RowsAffected == 0 {
				return nil // a dangling edge endpoint: nothing stored to strip
			}
			stats.ContactsScanned++
			if len(contact.Card.RelatedTo) == 0 {
				return nil
			}
			kept, removed := models.DropProjectedRelations(contact.Card.RelatedTo,
				models.ProjectedRelationKeys(byContact[k], k.uid))
			if removed == 0 {
				return nil
			}
			if contact.DeletedAt.Valid {
				// A trashed contact cannot go through Save: its revision CAS
				// refuses soft-deleted rows by design (ADR 0018). Rewrite just
				// the card column through the model, so the at-rest
				// serializer still applies; RELATED has no flat column, and a
				// restore bumps the revision anyway.
				card := contact.Card
				card.RelatedTo = kept
				if err := tx.Unscoped().Model(&models.Contact{}).Where("id = ?", contact.ID).
					Select("card").UpdateColumns(&models.Contact{Card: card}).Error; err != nil {
					return fmt.Errorf("RELATED echo backfill (rewrite trashed contact id=%d): %w", contact.ID, err)
				}
			} else {
				record := models.RecordForContact(&contact, "", nil)
				record.Card.RelatedTo = kept
				models.ApplyRecordToContact(&contact, record, "")
				if err := tx.Save(&contact).Error; err != nil {
					return fmt.Errorf("RELATED echo backfill (save contact id=%d): %w", contact.ID, err)
				}
			}
			stats.ContactsUpdated++
			stats.RelationsRemoved += int64(removed)
			return nil
		})
		if err != nil {
			return stats, err
		}
	}

	if err := db.Exec(
		`INSERT INTO data_backfills (name, version, completed_at) VALUES (?, ?, ?)`,
		RelatedEchoBackfillName, RelatedEchoBackfillVersion, Now().UTC(),
	).Error; err != nil {
		return stats, fmt.Errorf("RELATED echo backfill (record completion): %w", err)
	}

	logger.Info().
		Int64("contacts_scanned", stats.ContactsScanned).
		Int64("contacts_updated", stats.ContactsUpdated).
		Int64("relations_removed", stats.RelationsRemoved).
		Msg("RELATED echo backfill complete")
	return stats, nil
}
