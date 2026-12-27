package models

import (
	"strings"

	"mycorrhizal/contactmodel"
	"mycorrhizal/logger"

	"gorm.io/gorm"
)

// Record projections are read-time synthesis: RecordForContact runs up to five
// queries (relationship edges, tags, hobby preferences, primary entities,
// custom fields) for every contact it builds. That is fine for one contact and
// quadratic-ish for an address-book listing, where CardDAV builds every card
// (monicahq/monica#8091 fixed the same class of N+1 in its DAV listing).
//
// RecordProjectionIndex loads those five inputs once per user for a batch of
// contacts; recordForContact reads from it instead of querying per contact.
// The apply* helpers are shared with the single-contact path, so the batched
// and per-contact records are byte-identical (pinned by the equivalence test).

// RecordProjectionIndex is the batch-loaded form of the five read-time
// projections. A nil *RecordProjectionIndex means "load per contact", which is
// the single-record path.
type RecordProjectionIndex struct {
	relationships map[string][]RelationshipEdge
	tagNames      map[string][]string
	preferences   map[string][]Preference
	customFields  map[string][]projectedField
	entities      map[string][]projectedEntity
}

// RecordsForContactsForSync is RecordForContactForSync for a whole address
// book. It loads the projection inputs once and returns one record per input
// contact, in the same order. The caller must pass contacts owned by one user
// (the CardDAV listing is user-scoped).
func RecordsForContactsForSync(contacts []Contact, photoDir string, db *gorm.DB) []*contactmodel.Record {
	if len(contacts) == 0 {
		return nil
	}
	uids := make([]string, 0, len(contacts))
	for i := range contacts {
		if contacts[i].VCardUID != "" {
			uids = append(uids, contacts[i].VCardUID)
		}
	}
	idx := loadRecordProjectionIndex(db, contacts[0].UserID, uids)
	out := make([]*contactmodel.Record, len(contacts))
	for i := range contacts {
		// The index is owner-scoped. A caller that mixes users (not the
		// CardDAV listing, which is one principal) gets the safe per-contact
		// path rather than another user's projections.
		if contacts[i].UserID != contacts[0].UserID {
			out[i] = recordForContact(&contacts[i], photoDir, db, FieldSelectionAll(), true, nil)
			continue
		}
		out[i] = recordForContact(&contacts[i], photoDir, db, FieldSelectionAll(), true, idx)
	}
	return out
}

// loadRecordProjectionIndex is best-effort like the sibling projections: a
// failed lookup logs and leaves that projection empty for the batch rather
// than failing the listing.
func loadRecordProjectionIndex(db *gorm.DB, userID uint, uids []string) *RecordProjectionIndex {
	idx := &RecordProjectionIndex{
		relationships: loadRelationshipEdgesFor(db, userID, uids, false),
		tagNames:      loadTagNamesFor(db, userID, uids),
		preferences:   loadPreferencesFor(db, userID, uids, false),
		customFields:  loadCustomFieldsFor(db, userID, uids, false),
	}
	if db == nil || len(uids) == 0 {
		idx.entities = map[string][]projectedEntity{}
		return idx
	}
	entities, err := loadEntityProjectionsFor(db, userID, uids, false)
	if err != nil {
		logger.Warn().Err(err).Msg("RecordsForContactsForSync: failed to load primary entity links")
		entities = map[string][]projectedEntity{}
	}
	idx.entities = entities
	return idx
}

// projectionChunk bounds one IN-list, matching entityProjectionLookupChunk and
// staying under SQLite's bound-variable limit.
const projectionChunk = entityProjectionLookupChunk

func forEachProjectionChunk(uids []string, fn func(chunk []string)) {
	for start := 0; start < len(uids); start += projectionChunk {
		fn(uids[start:min(start+projectionChunk, len(uids))])
	}
}

// loadRelationshipEdgesFor loads the confirmed, sensitivity-eligible edges
// touching any uid, keyed by both endpoints (each edge is one stored
// direction and projects onto both cards). Row order is the query's, so the
// grouped per-contact slice keeps it.
func loadRelationshipEdgesFor(db *gorm.DB, userID uint, uids []string, includeSensitive bool) map[string][]RelationshipEdge {
	out := map[string][]RelationshipEdge{}
	if db == nil || len(uids) == 0 {
		return out
	}
	forEachProjectionChunk(uids, func(chunk []string) {
		query := db.Where(
			"user_id = ? AND (source_id IN ? OR target_id IN ?) AND status = ?",
			userID, chunk, chunk, RelationshipStatusConfirmed,
		)
		if !includeSensitive {
			query = query.Where("sensitivity = ?", RelationshipSensitivityNormal)
		}
		var edges []RelationshipEdge
		if err := query.Find(&edges).Error; err != nil {
			logger.Warn().Err(err).Msg("loadRelationshipEdgesFor: failed to load confirmed edges")
			return
		}
		for _, edge := range edges {
			out[edge.SourceID] = append(out[edge.SourceID], edge)
			if edge.TargetID != edge.SourceID {
				out[edge.TargetID] = append(out[edge.TargetID], edge)
			}
		}
	})
	return out
}

// applyRelationshipEdges synthesizes Relation entries for the contact at
// vcardUID from the graph-derived edges and appends them to a copy of existing,
// de-duplicating by (target, tag). This is read-time synthesis: the result is
// never written back to Card.RelatedTo's stored form.
func applyRelationshipEdges(existing []contactmodel.Relation, edges []RelationshipEdge, vcardUID string) []contactmodel.Relation {
	if len(edges) == 0 {
		return existing
	}
	seen := make(map[[2]string]bool, len(existing))
	for _, rel := range existing {
		for _, tag := range rel.Relations {
			seen[[2]string{rel.Target, tag}] = true
		}
	}
	result := append([]contactmodel.Relation(nil), existing...)
	appendIfNew := func(targetUID, tag string) {
		if tag == "" {
			return
		}
		target := "urn:uuid:" + targetUID
		key := [2]string{target, tag}
		if seen[key] {
			return
		}
		seen[key] = true
		result = append(result, contactmodel.Relation{Target: target, Relations: []string{tag}})
	}
	for _, edge := range edges {
		if edge.SourceID == vcardUID {
			appendIfNew(edge.TargetID, RelationVCardTypeTag(InverseRelationType(edge.Type)))
		}
		if edge.TargetID == vcardUID {
			appendIfNew(edge.SourceID, RelationVCardTypeTag(edge.Type))
		}
	}
	return result
}

// loadTagNamesFor loads CATEGORIES/keyword names per contact. The second query
// is ordered by the tag rows' own order, matching the per-contact path's
// "taggings then tags" sequence.
func loadTagNamesFor(db *gorm.DB, userID uint, uids []string) map[string][]string {
	out := map[string][]string{}
	if db == nil || len(uids) == 0 {
		return out
	}
	forEachProjectionChunk(uids, func(chunk []string) {
		var taggings []ContactTag
		if err := db.Where("user_id = ? AND contact_vcard_uid IN ?", userID, chunk).Find(&taggings).Error; err != nil {
			logger.Warn().Err(err).Msg("loadTagNamesFor: failed to load taggings")
			return
		}
		if len(taggings) == 0 {
			return
		}
		tagIDs := make([]string, 0, len(taggings))
		seenID := make(map[string]bool, len(taggings))
		contactsByTag := make(map[string][]string, len(taggings))
		for _, tagging := range taggings {
			if !seenID[tagging.TagID] {
				seenID[tagging.TagID] = true
				tagIDs = append(tagIDs, tagging.TagID)
			}
			contactsByTag[tagging.TagID] = append(contactsByTag[tagging.TagID], tagging.ContactVCardUID)
		}
		var tags []Tag
		if err := db.Where("id IN ? AND user_id = ?", tagIDs, userID).Find(&tags).Error; err != nil {
			logger.Warn().Err(err).Msg("loadTagNamesFor: failed to load tags")
			return
		}
		for _, tag := range tags {
			if tag.Name == "" {
				continue
			}
			for _, uid := range contactsByTag[tag.ID] {
				out[uid] = append(out[uid], tag.Name)
			}
		}
	})
	return out
}

// applyTagNames appends the contact's tag names to a copy of existing,
// dropping blanks and duplicates.
func applyTagNames(existing []string, names []string) []string {
	if len(names) == 0 {
		return existing
	}
	seen := make(map[string]bool, len(existing))
	result := append([]string(nil), existing...)
	for _, kw := range existing {
		seen[kw] = true
	}
	for _, name := range names {
		if name == "" || seen[name] {
			continue
		}
		seen[name] = true
		result = append(result, name)
	}
	return result
}

// loadPreferencesFor loads the hobby preferences that project, keyed by the
// subject contact's vCard UID.
func loadPreferencesFor(db *gorm.DB, userID uint, uids []string, includeSensitive bool) map[string][]Preference {
	out := map[string][]Preference{}
	if db == nil || len(uids) == 0 {
		return out
	}
	forEachProjectionChunk(uids, func(chunk []string) {
		query := db.Where("user_id = ? AND entity_id IN ? AND category = ?", userID, chunk, PreferenceCategoryHobby)
		if !includeSensitive {
			query = query.Where("sensitivity = ?", RelationshipSensitivityNormal)
		}
		var prefs []Preference
		if err := query.Find(&prefs).Error; err != nil {
			logger.Warn().Err(err).Msg("loadPreferencesFor: failed to load hobby preferences")
			return
		}
		for _, pref := range prefs {
			out[pref.EntityID] = append(out[pref.EntityID], pref)
		}
	})
	return out
}

// applyPreferenceProjections turns hobby preferences into PersonalInfo entries
// on a copy of existing; a dislike stays internal (issue #1738) and values are
// de-duplicated.
func applyPreferenceProjections(existing []contactmodel.PersonalInfo, prefs []Preference) []contactmodel.PersonalInfo {
	if len(prefs) == 0 {
		return existing
	}
	seen := make(map[string]bool, len(existing))
	result := append([]contactmodel.PersonalInfo(nil), existing...)
	for _, p := range existing {
		if p.Value != "" {
			seen[p.Value] = true
		}
	}
	for _, pref := range prefs {
		if pref.Key == PreferenceKeyDislike {
			continue
		}
		value := pref.Value
		if value == "" || seen[value] {
			continue
		}
		seen[value] = true
		var level string
		if pref.Level != nil {
			level = *pref.Level
		}
		result = append(result, contactmodel.PersonalInfo{Kind: "hobby", Value: value, Level: level})
	}
	return result
}

// projectedField is one projected custom-field value: the stored value plus
// the definition's vCard property name.
type projectedField struct {
	FieldValue
	Projection string
}

// loadCustomFieldsFor loads the vcard-projected custom fields per contact.
func loadCustomFieldsFor(db *gorm.DB, userID uint, uids []string, includeSensitive bool) map[string][]projectedField {
	out := map[string][]projectedField{}
	if db == nil || len(uids) == 0 {
		return out
	}
	forEachProjectionChunk(uids, func(chunk []string) {
		var fields []projectedField
		query := db.Table("field_values").
			Select("field_values.*, field_definitions.projection").
			Joins("JOIN field_definitions ON field_definitions.id = field_values.field_definition_id").
			Where("field_values.user_id = ? AND field_values.entity_id IN ? AND field_definitions.user_id = ? AND field_definitions.projection LIKE ? AND field_definitions.retired_at IS NULL",
				userID, chunk, userID, "vcard:%")
		if !includeSensitive {
			query = query.Where("field_definitions.sensitivity = ?", RelationshipSensitivityNormal)
		}
		if err := query.Find(&fields).Error; err != nil {
			logger.Warn().Err(err).Msg("loadCustomFieldsFor: failed to load field values")
			return
		}
		for _, f := range fields {
			out[f.EntityID] = append(out[f.EntityID], f)
		}
	})
	return out
}

// applyCustomFieldProjections appends vcard-projected custom fields to a copy
// of existing, one per property name (first definition wins).
func applyCustomFieldProjections(existing []contactmodel.JCardProp, fields []projectedField) []contactmodel.JCardProp {
	if len(fields) == 0 {
		return existing
	}
	seen := make(map[string]bool, len(existing))
	for _, p := range existing {
		seen[p.Name] = true
	}
	result := append([]contactmodel.JCardProp(nil), existing...)
	for _, f := range fields {
		name := strings.TrimPrefix(f.Projection, "vcard:")
		if name == "" || seen[name] {
			continue
		}
		seen[name] = true
		result = append(result, contactmodel.JCardProp{Name: name, Type: "text", Value: f.Value})
	}
	return result
}
