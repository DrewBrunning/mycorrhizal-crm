package models

import (
	"encoding/json"

	"gorm.io/gorm"
)

// Link type -> contact revision (issue #4587). CardDAV fills a contact's
// online-service links from the user's link types when it serves a card, so
// changing a link type changes what a client downloads without touching any
// contact row. Every link type writer brackets its change, in one transaction:
//
//	snap, err := SnapshotLinkTypeProjection(tx, userID) // before
//	... the link type write ...
//	err = snap.BumpChanged(tx)                          // after
//
// Detection is by value, like FieldDefinitionProjectionSnapshot: only a contact
// whose served links actually differ is bumped.

const linkTypeBumpChunk = 500

// LinkTypeProjectionSnapshot is the "before" half of a link type change check.
type LinkTypeProjectionSnapshot struct {
	userID uint
	before map[string]string // vCard UID -> digest of the served links
}

// SnapshotLinkTypeProjection records the served online-service links of every
// live contact of userID that has at least one such row.
func SnapshotLinkTypeProjection(db *gorm.DB, userID uint) (*LinkTypeProjectionSnapshot, error) {
	digests, err := linkTypeDigests(db, userID, db.Where("user_id = ?", userID))
	if err != nil {
		return nil, err
	}
	return &LinkTypeProjectionSnapshot{userID: userID, before: digests}, nil
}

// BumpChanged bumps (revision, ETag, updated_at) the snapshotted contacts whose
// served links differ under the link types as they are now.
func (s *LinkTypeProjectionSnapshot) BumpChanged(tx *gorm.DB) error {
	if len(s.before) == 0 {
		return nil
	}
	after, err := linkTypeDigests(tx, s.userID, tx.Where("user_id = ?", s.userID))
	if err != nil {
		return err
	}
	var changed []string
	for uid, digest := range s.before {
		if after[uid] != digest {
			changed = append(changed, uid)
		}
	}
	return bumpContactRevisions(tx, s.userID, changed)
}

// linkTypeDigests loads the contacts matched by query through the model (cards
// can be encrypted at rest) and digests each one's served links.
func linkTypeDigests(db *gorm.DB, userID uint, query *gorm.DB) (map[string]string, error) {
	types, err := loadLinkFieldTypes(db, userID)
	if err != nil {
		return nil, err
	}
	out := map[string]string{}
	var contacts []Contact
	err = query.FindInBatches(&contacts, linkTypeBumpChunk, func(*gorm.DB, int) error {
		for i := range contacts {
			rec := RecordForContact(&contacts[i], "", nil)
			if len(rec.Card.ImppAddresses) == 0 && len(rec.Card.SocialProfiles) == 0 {
				continue
			}
			ApplyLinkTypesToVCardRecord(rec, types)
			raw, err := json.Marshal([2]any{rec.Card.ImppAddresses, rec.Card.SocialProfiles})
			if err != nil { // # pragma: no cover — the entries are plain structs of strings and slices
				return err
			}
			out[contacts[i].VCardUID] = string(raw)
		}
		return nil
	}).Error
	if err != nil {
		return nil, err
	}
	return out, nil
}
