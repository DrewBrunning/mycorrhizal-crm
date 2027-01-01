package models

import (
	"bytes"
	"encoding/json"
	"strings"

	"gorm.io/gorm"

	"mycorrhizal/contactmodel"
)

// SuppressPreferenceAndFieldProjectionEcho is echo suppression for the two
// other read-time projections onto a card (GHSA-vc54-fx27-hrjw), the sibling of
// SuppressRelationshipProjectionEcho:
//
//   - projectPreferences adds each hobby-category Preference as a
//     Card.PersonalInfo{Kind:"hobby"} entry;
//   - projectCustomFields adds each value of a "vcard:X-NAME" field definition
//     as a Passthrough.VCard property.
//
// A full-overwrite client that PUTs the card back would otherwise store those
// copies, where they outlive the source row and escape its sensitivity filter
// (still served after the preference or definition is marked private/secret,
// retired, or deleted), and a stored X- copy shadows later value changes
// because the projection is first-wins by property name.
//
// An incoming entry that is an exact copy of a current projection — the same
// hobby value, or the same property name and value — at any sensitivity (and,
// for a field, retired or not) is dropped, unless the contact already stores
// that entry itself. Anything else the client sends, including an edited value,
// is kept. Call it before ApplyRecordToContact on every inbound path that has
// an existing contact; on an error the caller MUST abort the write (failing
// open would store the echo).
func SuppressPreferenceAndFieldProjectionEcho(db *gorm.DB, existing *Contact, rec *contactmodel.Record) error {
	if db == nil || existing == nil || rec == nil || existing.VCardUID == "" {
		return nil
	}
	if len(rec.Card.PersonalInfo) > 0 {
		hobbies, err := ProjectedHobbyValues(db, existing.UserID, existing.VCardUID)
		if err != nil {
			return err
		}
		for _, pi := range existing.Card.PersonalInfo {
			delete(hobbies, pi.Value) // the contact owns this value too
		}
		rec.Card.PersonalInfo, _ = DropProjectedHobbies(rec.Card.PersonalInfo, hobbies, nil)
	}
	if len(rec.Passthrough.VCard) > 0 {
		fields, err := ProjectedCustomFieldKeys(db, existing.UserID, existing.VCardUID)
		if err != nil {
			return err
		}
		for _, prop := range existing.Passthrough.VCard {
			delete(fields, customFieldKey(prop.Name, prop.Value))
		}
		rec.Passthrough.VCard, _ = DropProjectedCustomFields(rec.Passthrough.VCard, fields)
	}
	return nil
}

// SuppressTagProjectionEcho is the same echo suppression for projectTags,
// which appends each of the contact's tag names to Card.Keywords (issue #4586):
// an incoming keyword that exactly equals the name of a tag currently on the
// contact is dropped, unless the contact already stores that keyword itself.
// On an error the caller MUST abort the write.
func SuppressTagProjectionEcho(db *gorm.DB, existing *Contact, rec *contactmodel.Record) error {
	if db == nil || existing == nil || rec == nil || existing.VCardUID == "" || len(rec.Card.Keywords) == 0 {
		return nil
	}
	var names []string
	if err := db.Model(&Tag{}).
		Joins("JOIN contact_tags ON contact_tags.tag_id = tags.id").
		Where("tags.user_id = ? AND contact_tags.user_id = ? AND contact_tags.contact_vcard_uid = ?",
			existing.UserID, existing.UserID, existing.VCardUID).
		Pluck("tags.name", &names).Error; err != nil {
		return err
	}
	projected := make(map[string]bool, len(names))
	for _, name := range names {
		projected[name] = true
	}
	for _, kw := range existing.Card.Keywords {
		delete(projected, kw) // the contact owns this keyword too
	}
	var kept []string
	for _, kw := range rec.Card.Keywords {
		if !projected[kw] {
			kept = append(kept, kw)
		}
	}
	rec.Card.Keywords = kept
	return nil
}

// ProjectedHobbyValues returns the values projectPreferences would emit as
// hobbies on uid's card, ignoring the sensitivity filter.
func ProjectedHobbyValues(db *gorm.DB, userID uint, uid string) (map[string]bool, error) {
	var prefs []Preference
	if err := db.Where("user_id = ? AND entity_id = ? AND category = ?", userID, uid, PreferenceCategoryHobby).
		Find(&prefs).Error; err != nil {
		return nil, err
	}
	out := make(map[string]bool, len(prefs))
	for _, p := range prefs {
		if p.Key == PreferenceKeyDislike || p.Value == "" {
			continue
		}
		out[p.Value] = true
	}
	return out, nil
}

// ProjectedCustomFieldKeys returns the (property name, value) pairs
// projectCustomFields would emit on uid's card, ignoring the sensitivity and
// retirement filters.
func ProjectedCustomFieldKeys(db *gorm.DB, userID uint, uid string) (map[[2]string]bool, error) {
	type row struct {
		Value      json.RawMessage `gorm:"serializer:encryptedjsonpassthrough"`
		Projection string
	}
	var rows []row
	if err := db.Table("field_values").
		Select("field_values.value, field_definitions.projection").
		Joins("JOIN field_definitions ON field_definitions.id = field_values.field_definition_id").
		Where("field_values.user_id = ? AND field_values.entity_id = ? AND field_definitions.user_id = ? AND field_definitions.projection LIKE ?",
			userID, uid, userID, "vcard:%").
		Find(&rows).Error; err != nil {
		return nil, err
	}
	out := make(map[[2]string]bool, len(rows))
	for _, r := range rows {
		if name := strings.TrimPrefix(r.Projection, "vcard:"); name != "" {
			out[customFieldKey(name, r.Value)] = true
		}
	}
	return out, nil
}

// customFieldKey is the identity of one X- property: its name, case-folded,
// and its value as text (a JSON string's contents, otherwise the compact JSON),
// so a number field projected as 42 matches the "42" a vCard round trip returns.
func customFieldKey(name string, raw json.RawMessage) [2]string {
	value := string(raw)
	var s string
	if err := json.Unmarshal(raw, &s); err == nil {
		value = s
	} else {
		var buf bytes.Buffer
		if json.Compact(&buf, raw) == nil {
			value = buf.String()
		}
	}
	return [2]string{strings.ToUpper(strings.TrimSpace(name)), value}
}

// CustomFieldKey is the exported identity of one projected X- property: its
// name, case-folded, and its value as text (a JSON string's contents, otherwise
// compact JSON). Used by the account-bundle import cleanup to match legacy
// projected field values against Passthrough.VCard.
func CustomFieldKey(name string, raw json.RawMessage) [2]string {
	return customFieldKey(name, raw)
}

// DropProjectedHobbies returns entries without the hobby entries whose value is
// in projected, and how many it removed. An entry that has CRM metadata in meta
// (keyed by entry ID) is the contact's own and always kept. entries itself is
// not mutated.
func DropProjectedHobbies(entries []contactmodel.PersonalInfo, projected map[string]bool, meta map[string]contactmodel.PersonalInfoMeta) ([]contactmodel.PersonalInfo, int) {
	if len(projected) == 0 || len(entries) == 0 {
		return entries, 0
	}
	kept := make([]contactmodel.PersonalInfo, 0, len(entries))
	removed := 0
	for _, pi := range entries {
		_, owned := meta[pi.ID]
		if strings.EqualFold(pi.Kind, "hobby") && projected[pi.Value] && (pi.ID == "" || !owned) {
			removed++
			continue
		}
		kept = append(kept, pi)
	}
	return kept, removed
}

// DropProjectedCustomFields returns props without those whose (name, value) is
// in projected, and how many it removed. props itself is not mutated.
func DropProjectedCustomFields(props []contactmodel.JCardProp, projected map[[2]string]bool) ([]contactmodel.JCardProp, int) {
	if len(projected) == 0 || len(props) == 0 {
		return props, 0
	}
	kept := make([]contactmodel.JCardProp, 0, len(props))
	removed := 0
	for _, prop := range props {
		if projected[customFieldKey(prop.Name, prop.Value)] {
			removed++
			continue
		}
		kept = append(kept, prop)
	}
	return kept, removed
}
