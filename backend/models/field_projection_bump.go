package models

import (
	"encoding/json"
	"reflect"
	"sort"
	"strings"

	"mycorrhizal/contactmodel"

	"gorm.io/gorm"
)

// Custom-field definition projection -> contact revision (issue #3733).
//
// A FieldDefinition with a "vcard:X-<NAME>" projection adds an X-<NAME>
// property to every contact that has a value for it. Retiring, restoring,
// deleting, or changing the projection/sensitivity of that definition changes
// the card a CardDAV client downloads without touching any contact row, so
// every writer brackets the definition change with a snapshot:
//
//	snap, err := models.SnapshotFieldDefinitionProjection(tx, userID, defID) // before
//	... the definition write ...
//	_, err = snap.BumpChanged(tx)                                            // after
//
// Detection is by value, like EntityProjectionSnapshot (issue #2565): a digest
// of what the definition's values would add to each affected contact's card is
// taken on both the owner's full view and the normal-sensitivity sync view,
// and only a contact whose digest moved is bumped. Editing a label/constraint,
// or changing a definition whose property is shadowed by the contact's own
// stored X- property, bumps nothing.

// FieldDefinitionProjectionSnapshot is the "before" half of a field-definition
// projection change check.
type FieldDefinitionProjectionSnapshot struct {
	userID uint
	before map[string]string // vCard UID -> digest ("" = adds nothing)
}

// SnapshotFieldDefinitionProjection records what each contact carrying a value
// for definitionID currently projects on its card. Contacts without a value for
// the definition cannot be affected by a definition-only change and are not
// snapshotted.
func SnapshotFieldDefinitionProjection(db *gorm.DB, userID uint, definitionID string) (*FieldDefinitionProjectionSnapshot, error) {
	var uids []string
	if err := db.Model(&FieldValue{}).
		Where("user_id = ? AND field_definition_id = ?", userID, definitionID).
		Distinct().Pluck("entity_id", &uids).Error; err != nil {
		return nil, err
	}
	digests, err := customFieldProjectionDigests(db, userID, uids)
	if err != nil {
		return nil, err
	}
	return &FieldDefinitionProjectionSnapshot{userID: userID, before: digests}, nil
}

// SnapshotContactFieldProjection records what each of uids currently projects
// on its card from custom fields. Unlike SnapshotFieldDefinitionProjection it
// takes the contacts explicitly, whether or not they already carry a value, so
// a value-write path can detect a contact's first value too.
func SnapshotContactFieldProjection(db *gorm.DB, userID uint, uids []string) (*FieldDefinitionProjectionSnapshot, error) {
	digests, err := customFieldProjectionDigests(db, userID, uids)
	if err != nil {
		return nil, err
	}
	return &FieldDefinitionProjectionSnapshot{userID: userID, before: digests}, nil
}

// BumpChanged re-reads the custom-field projection of every snapshotted
// contact and bumps (revision, ETag, updated_at) those whose projection
// differs. It returns the number bumped. Soft-deleted contacts are skipped
// (their tombstone stamp is the feed's record of them).
func (s *FieldDefinitionProjectionSnapshot) BumpChanged(tx *gorm.DB) (int, error) {
	if len(s.before) == 0 {
		return 0, nil
	}
	uids := make([]string, 0, len(s.before))
	for uid := range s.before {
		uids = append(uids, uid)
	}
	sort.Strings(uids)
	after, err := customFieldProjectionDigests(tx, s.userID, uids)
	if err != nil {
		return 0, err
	}
	var changed []string
	for _, uid := range uids {
		if s.before[uid] != after[uid] {
			changed = append(changed, uid)
		}
	}
	return len(changed), bumpContactRevisions(tx, s.userID, changed)
}

// projectedFieldForBump is one stored value joined with the projection
// settings that decide whether it is emitted.
type projectedFieldForBump struct {
	FieldValue
	Projection  string
	Sensitivity string
}

// customFieldProjectionDigests returns, for each uid, the canonical JSON of the
// custom-field properties projectCustomFields would add to that card on the
// owner's full view and on the normal-sensitivity sync view. A contact whose
// own stored passthrough already carries a property name is not given a
// projected duplicate for that name, matching the production precedence rule;
// "" means the definition adds nothing on either view.
func customFieldProjectionDigests(db *gorm.DB, userID uint, uids []string) (map[string]string, error) {
	out := make(map[string]string, len(uids))
	for _, uid := range uids {
		out[uid] = ""
	}
	for start := 0; start < len(uids); start += entityProjectionLookupChunk {
		chunk := uids[start:min(start+entityProjectionLookupChunk, len(uids))]
		own, err := loadOwnPassthroughs(db, userID, chunk)
		if err != nil {
			return nil, err
		}
		rows, err := loadProjectedFieldsForBump(db, userID, chunk)
		if err != nil {
			return nil, err
		}
		byUID := make(map[string][]projectedFieldForBump, len(rows))
		for _, r := range rows {
			byUID[r.EntityID] = append(byUID[r.EntityID], r)
		}
		for _, uid := range chunk {
			full := projectedCustomFieldAdditions(own[uid], byUID[uid], true)
			normal := projectedCustomFieldAdditions(own[uid], byUID[uid], false)
			if full == nil && normal == nil {
				continue
			}
			raw, err := json.Marshal([2]any{full, normal})
			if err != nil { // # pragma: no cover — the entries are plain structs of strings and JSON values
				return nil, err
			}
			out[uid] = string(raw)
		}
	}
	return out, nil
}

// loadOwnPassthroughs loads each contact's own stored vCard passthrough entries
// the way recordForContact derives them (the stored Passthrough when the
// contact has a Card, else the legacy vcard_extra mapping).
func loadOwnPassthroughs(db *gorm.DB, userID uint, uids []string) (map[string][]contactmodel.JCardProp, error) {
	out := make(map[string][]contactmodel.JCardProp, len(uids))
	var contacts []Contact
	if err := db.Where("user_id = ? AND vcard_uid IN ?", userID, uids).Find(&contacts).Error; err != nil {
		return nil, err
	}
	for i := range contacts {
		c := &contacts[i]
		if reflect.DeepEqual(c.Card, contactmodel.Card{}) {
			out[c.VCardUID] = buildPassthrough(c).VCard
		} else {
			out[c.VCardUID] = c.Passthrough.VCard
		}
	}
	return out, nil
}

// loadProjectedFieldsForBump loads the active vcard-projected values for uids,
// including sensitivity so both views can be derived from one query.
func loadProjectedFieldsForBump(db *gorm.DB, userID uint, uids []string) ([]projectedFieldForBump, error) {
	var rows []projectedFieldForBump
	err := db.Table("field_values").
		Select("field_values.*, field_definitions.projection, field_definitions.sensitivity").
		Joins("JOIN field_definitions ON field_definitions.id = field_values.field_definition_id").
		Where("field_values.user_id = ? AND field_values.entity_id IN ? AND field_definitions.user_id = ? AND field_definitions.projection LIKE ? AND field_definitions.retired_at IS NULL",
			userID, uids, userID, "vcard:%").
		Order("field_values.id").
		Find(&rows).Error
	return rows, err
}

// projectedCustomFieldAdditions mirrors projectCustomFields for one contact:
// it returns the X- properties the projection adds to existing, or nil when it
// adds none on the requested view.
func projectedCustomFieldAdditions(existing []contactmodel.JCardProp, rows []projectedFieldForBump, includeSensitive bool) any {
	if len(rows) == 0 {
		return nil
	}
	seen := make(map[string]bool, len(existing))
	for _, p := range existing {
		seen[p.Name] = true
	}
	var added []contactmodel.JCardProp
	for _, r := range rows {
		if !includeSensitive && r.Sensitivity != RelationshipSensitivityNormal {
			continue
		}
		name := strings.TrimPrefix(r.Projection, "vcard:")
		if name == "" || seen[name] {
			continue
		}
		seen[name] = true
		added = append(added, contactmodel.JCardProp{Name: name, Type: "text", Value: r.Value})
	}
	if len(added) == 0 {
		return nil
	}
	return added
}
