package controllers

import (
	"mycorrhizal/models"

	"gorm.io/gorm"
)

// mcpWithholdSensitiveFieldValues applies the MCP include_sensitive=false
// copy-out rule to custom-field values: a value is kept only when its
// definition is normal sensitivity. The contact detail builder stays
// full fidelity because the owner's own REST detail view needs every value;
// MCP is a copy out to the caller's model, so it filters here, matching the
// default-deny it applies to addresses, personalInfo and relationship edges.
func mcpWithholdSensitiveFieldValues(db *gorm.DB, userID uint, values []models.FieldValue) ([]models.FieldValue, error) {
	if len(values) == 0 {
		return values, nil
	}
	var normalIDs []string
	if err := models.ActiveFieldDefinitionsForUser(db.Model(&models.FieldDefinition{}), userID).
		Where("sensitivity = ?", models.RelationshipSensitivityNormal).
		Pluck("id", &normalIDs).Error; err != nil {
		return nil, err
	}
	normal := make(map[string]bool, len(normalIDs))
	for _, id := range normalIDs {
		normal[id] = true
	}
	kept := make([]models.FieldValue, 0, len(values))
	for _, v := range values {
		if normal[v.FieldDefinitionID] {
			kept = append(kept, v)
		}
	}
	return kept, nil
}
