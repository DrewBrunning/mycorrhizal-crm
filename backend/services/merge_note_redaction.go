package services

import (
	"strings"

	"mycorrhizal/logger"
	"mycorrhizal/models"

	"gorm.io/gorm"
)

// PassthroughRedaction says which passthrough vCard properties a merge note may
// name but not quote, because a private or secret custom field owns them (issue
// #4410). A merge note has no sensitivity tier and is indexed for search.
// JSContact passthrough has no projection to take a tier from, so the note
// writers never quote it, whatever this holds.
type PassthroughRedaction struct {
	tiers map[string]string // lower-cased property name -> private|secret
	// all hides every property: the definitions could not be read.
	all bool
}

// LoadPassthroughRedaction reads the user's contact field definitions, retired
// ones included, and collects the vCard properties the protected ones project.
// plans adds the properties an import maps onto a protected field. A failed
// lookup hides every property value.
func LoadPassthroughRedaction(db *gorm.DB, userID uint, plans ...importFieldPlan) PassthroughRedaction {
	var defs []models.FieldDefinition
	if err := db.Where("user_id = ? AND projection LIKE ? AND "+contactTargetSQL, userID, "vcard:%").
		Find(&defs).Error; err != nil {
		logger.Warn().Err(err).Uint("user_id", userID).Msg("merge note: failed to load field definitions; hiding all passthrough values")
		return PassthroughRedaction{all: true}
	}
	r := PassthroughRedaction{tiers: map[string]string{}}
	for _, d := range defs {
		_, name, _ := strings.Cut(d.Projection, ":")
		r.protect(name, d.Sensitivity)
	}
	for _, plan := range plans {
		for name, d := range plan {
			r.protect(name, d.Sensitivity)
		}
	}
	return r
}

// protect records name under the stricter of its known tiers.
func (r PassthroughRedaction) protect(name, sensitivity string) {
	name = strings.ToLower(strings.TrimSpace(name))
	if models.IsSensitiveSensitivity(sensitivity) && sensitivityRank(sensitivity) > sensitivityRank(r.tiers[name]) {
		r.tiers[name] = strings.ToLower(strings.TrimSpace(sensitivity))
	}
}

// hiddenTier returns the tier that keeps the property's value out of a note.
func (r PassthroughRedaction) hiddenTier(name string) (string, bool) {
	if r.all {
		return models.RelationshipSensitivitySecret, true
	}
	tier, ok := r.tiers[strings.ToLower(strings.TrimSpace(name))]
	return tier, ok
}

// hidesAdded reports whether an added value must be counted, not written.
func (r PassthroughRedaction) hidesAdded(a models.ImportAddedValue) bool {
	if a.Kind != "vcard_property" {
		return models.IsSensitiveSensitivity(a.Sensitivity)
	}
	// Value is formatJCardProp's "NAME[;PARAM=x]: value".
	name := a.Value
	if i := strings.IndexAny(name, ";:"); i >= 0 {
		name = name[:i]
	}
	_, hidden := r.hiddenTier(name)
	return hidden
}

// hiddenNotCarried returns what a note writes instead of a not-carried value it
// must not quote.
func (r PassthroughRedaction) hiddenNotCarried(field string) (string, bool) {
	if strings.HasPrefix(field, "passthrough.jscontact.") {
		return "(value not shown)", true
	}
	name, ok := strings.CutPrefix(field, "passthrough.vcard.")
	if !ok {
		return "", false
	}
	tier, hidden := r.hiddenTier(name)
	if !hidden {
		return "", false
	}
	return "(value not shown: " + tier + " field)", true
}
