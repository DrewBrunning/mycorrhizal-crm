package services

import (
	"encoding/json"
	"fmt"
	"strings"

	"mycorrhizal/models"

	"gorm.io/gorm"
)

// Custom-field search (issue #3158; ADR 0046 decision 1). field_values_fts
// (migration 000100) indexes the values of ACTIVE, non-secret definitions; this
// file is the query half. Sensitivity rules, enforced here in the query and not
// only by the index contents:
//
//   - normal  -> the hit names the field (matched_field) and carries a short
//     excerpt of the matching element, read from the live value.
//   - private -> found and labelled (matched_field, matched_field_sensitivity
//     "private") only on a surface that may see private values; the value is
//     never read, so there is no excerpt and no snippet. A surface without that
//     access does not match private values at all: the contact is not returned
//     and nothing reveals that a private value exists.
//   - secret  -> never indexed, so never matched.
//
// The definition's CURRENT sensitivity and retired_at are re-read by every
// query, so a stale index row can never widen what a surface sees.

// SearchMatchCustomField is the matched_on value for a hit explained by a
// custom-field value (an addition to the closed set of issue #2744).
const SearchMatchCustomField = "custom_field"

const searchExcerptMaxRunes = 160

// SearchFieldMatch is the custom-field explanation of one hit.
type SearchFieldMatch struct {
	Field       string // definition label (live)
	Sensitivity string // "normal" or "private"
	Excerpt     string // normal only
}

// customFieldSensitivities is the set of definition sensitivities a surface
// may match: secret is never in it.
func customFieldSensitivities(includeSensitive bool) []string {
	if includeSensitive {
		return []string{models.RelationshipSensitivityNormal, models.RelationshipSensitivityPrivate}
	}
	return []string{models.RelationshipSensitivityNormal}
}

// customFieldMatchSource is the shared FROM/WHERE for "values matching the
// term, visible to this surface". Args: match, userID x3, sensitivities, target.
const customFieldMatchSource = `
	FROM field_values_fts f
	JOIN field_values fv ON fv.id = f.rowid
	JOIN field_definitions d ON d.id = fv.field_definition_id
	WHERE field_values_fts MATCH ?
	  AND f.user_id = ? AND fv.user_id = ? AND d.user_id = ?
	  AND d.retired_at IS NULL
	  AND d.sensitivity IN ?
	  AND d.target IN ?`

var (
	customFieldContactTargets = []string{models.FieldDefinitionTargetContact}
	customFieldEntityTargets  = []string{models.FieldDefinitionTargetOrganisation, models.FieldDefinitionTargetPlace, models.FieldDefinitionTargetPet}
)

// customFieldMatches explains, per entity id (a contact's vcard_uid or an
// entity id), the first matching field by display position.
func customFieldMatches(db *gorm.DB, userID uint, term string, includeSensitive bool, entityIDs []string, targets []string) (map[string]SearchFieldMatch, error) {
	out := map[string]SearchFieldMatch{}
	match := ftsQuery(term)
	if len(entityIDs) == 0 || match == "" {
		return out, nil
	}
	var rows []struct {
		EntityID    string
		Label       string
		Type        string
		Sensitivity string
		Value       string
	}
	err := db.Raw(`SELECT fv.entity_id AS entity_id, d.label AS label, d.type AS type, d.sensitivity AS sensitivity, fv.value AS value`+
		customFieldMatchSource+` AND fv.entity_id IN ?
		ORDER BY d.position, d.label, d.id`,
		match, userID, userID, userID, customFieldSensitivities(includeSensitive), targets, entityIDs).Scan(&rows).Error
	if err != nil {
		return nil, fmt.Errorf("search custom fields: %w", err)
	}
	for _, r := range rows {
		if _, seen := out[r.EntityID]; seen {
			continue
		}
		m := SearchFieldMatch{Field: r.Label, Sensitivity: r.Sensitivity}
		if r.Sensitivity == models.RelationshipSensitivityNormal {
			m.Excerpt = customFieldExcerpt(r.Type, r.Value, term)
		}
		out[r.EntityID] = m
	}
	return out, nil
}

// customFieldOnlyMatchSQL selects (eid, r): each entity id with a matching
// value on this surface and its best rank.
func customFieldOnlyMatchSQL() string {
	return `SELECT fv.entity_id AS eid, MIN(f.rank) AS r ` + customFieldMatchSource + ` GROUP BY fv.entity_id`
}

// customFieldExcerpt renders the element of a (possibly multi-valued) stored
// value that best explains the query, as short display text.
func customFieldExcerpt(fieldType, raw, term string) string {
	var elems []json.RawMessage
	if err := json.Unmarshal([]byte(raw), &elems); err != nil {
		elems = []json.RawMessage{json.RawMessage(raw)}
	}
	tokens := strings.Fields(strings.ToLower(term))
	best := ""
	for i, el := range elems {
		text := customFieldElementText(fieldType, el)
		if text == "" {
			continue
		}
		if i == 0 || best == "" {
			best = text
		}
		lower := strings.ToLower(text)
		all := len(tokens) > 0
		for _, tok := range tokens {
			if !strings.Contains(lower, tok) {
				all = false
				break
			}
		}
		if all {
			best = text
			break
		}
	}
	if r := []rune(best); len(r) > searchExcerptMaxRunes {
		best = string(r[:searchExcerptMaxRunes]) + "…"
	}
	return best
}

func customFieldElementText(fieldType string, el json.RawMessage) string {
	var s string
	if json.Unmarshal(el, &s) == nil {
		return s
	}
	var b bool
	if json.Unmarshal(el, &b) == nil {
		if b {
			return "Yes"
		}
		return "No"
	}
	var n json.Number
	if json.Unmarshal(el, &n) == nil {
		return n.String()
	}
	return ""
}

// fillFromFieldOnlyContacts lists contacts matched only by a custom-field value
// (aSelectSQL, the contacts_fts-side eligibility select of SearchPageScoped,
// excludes the ones already returned as name/email/... hits), best rank first.
func fillFromFieldOnlyContacts(db *gorm.DB, userID uint, term string, includeSensitive bool, householdClause string, householdArgs []interface{}, aSelectSQL string, aArgs []interface{}, limit, offset int) ([]models.Contact, error) {
	match := ftsQuery(term)
	if match == "" || limit < 1 {
		return nil, nil
	}
	args := []interface{}{match, userID, userID, userID, customFieldSensitivities(includeSensitive), customFieldContactTargets}
	args = append(args, aArgs...)
	args = append(args, userID)
	args = append(args, householdArgs...)
	args = append(args, limit, offset)
	var contacts []models.Contact
	err := db.Raw(`
		SELECT c.* FROM contacts c
		JOIN (`+customFieldOnlyMatchSQL()+`) m ON m.eid = c.vcard_uid
		WHERE c.id NOT IN (`+aSelectSQL+`)
		  AND c.user_id = ? AND c.deleted_at IS NULL`+householdClause+`
		ORDER BY m.r, c.id
		LIMIT ? OFFSET ?`, args...).Scan(&contacts).Error
	if err != nil {
		return nil, fmt.Errorf("search contacts by custom field: %w", err)
	}
	return contacts, nil
}

// searchEntityFieldOnlyHits lists entities matched only by a custom-field value
// (not already matched by name), best rank first.
func searchEntityFieldOnlyHits(db *gorm.DB, userID uint, term string, limit, offset int) ([]SearchEntityHit, error) {
	match := ftsQuery(term)
	hits := []SearchEntityHit{}
	if match == "" || limit < 1 {
		return hits, nil
	}
	err := db.Raw(`
		SELECT e.id, e.kind, e.name, e.sensitivity FROM entities e
		JOIN (`+customFieldOnlyMatchSQL()+`) m ON m.eid = e.id
		WHERE e.user_id = ? AND e.deleted_at IS NULL
		  AND e.id NOT IN (SELECT entity_id FROM entities_fts WHERE entities_fts MATCH ? AND user_id = ?)
		ORDER BY m.r, e.name, e.id
		LIMIT ? OFFSET ?`,
		match, userID, userID, userID, customFieldSensitivities(true), customFieldEntityTargets,
		userID, match, userID, limit, offset).Scan(&hits).Error
	if err != nil {
		return nil, fmt.Errorf("search entities by custom field: %w", err)
	}
	return hits, nil
}

// annotateEntityHits names the matching custom field on entity hits (the owner
// view: includeSensitive is true).
func annotateEntityHits(db *gorm.DB, userID uint, term string, hits []SearchEntityHit) error {
	ids := make([]string, 0, len(hits))
	for _, h := range hits {
		ids = append(ids, h.ID)
	}
	matches, err := customFieldMatches(db, userID, term, true, ids, customFieldEntityTargets)
	if err != nil {
		return err
	}
	for i := range hits {
		if m, ok := matches[hits[i].ID]; ok {
			hits[i].MatchedField, hits[i].MatchedFieldSensitivity, hits[i].Excerpt = m.Field, m.Sensitivity, m.Excerpt
			hits[i].MatchedOn = append(hits[i].MatchedOn, SearchMatchCustomField)
		}
	}
	return nil
}

// countSearchHitRows counts the rows of a select, to place a page that starts
// beyond the name-matched hits.
func countSearchHitRows(db *gorm.DB, countSQL string, args []interface{}) (int, error) {
	var n int
	if err := db.Raw(`SELECT COUNT(*) FROM (`+countSQL+`)`, args...).Scan(&n).Error; err != nil {
		return 0, fmt.Errorf("count contact hits: %w", err)
	}
	return n, nil
}

// searchEntitiesWithFields is the entities section: name matches first, then
// entities matched only by a custom-field value (owner view: private values are
// matched, labelled only), each annotated with the matching field.
func searchEntitiesWithFields(db *gorm.DB, userID uint, query string, lim, offset int) ([]SearchEntityHit, error) {
	hits, err := searchEntityHits(db, userID, ftsQuery(query), lim, offset)
	if err != nil {
		return nil, err
	}
	if len(hits) < lim {
		nameTotal := offset + len(hits)
		if len(hits) == 0 && offset > 0 {
			if err := db.Raw(`SELECT COUNT(*) FROM entities e JOIN entities_fts f ON f.entity_id = e.id
				WHERE entities_fts MATCH ? AND f.user_id = ? AND e.user_id = ? AND e.deleted_at IS NULL`,
				ftsQuery(query), userID, userID).Scan(&nameTotal).Error; err != nil {
				return nil, fmt.Errorf("count entity hits: %w", err)
			}
		}
		fieldOffset := offset - nameTotal
		if fieldOffset < 0 {
			fieldOffset = 0
		}
		extra, err := searchEntityFieldOnlyHits(db, userID, query, lim-len(hits), fieldOffset)
		if err != nil {
			return nil, err
		}
		for i := range extra {
			extra[i].MatchedOn = nil
		}
		hits = append(hits, extra...)
	}
	if err := annotateEntityHits(db, userID, query, hits); err != nil {
		return nil, err
	}
	return hits, nil
}
