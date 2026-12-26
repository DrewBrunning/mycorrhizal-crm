package controllers

// Issue #4094: MCP get_contact reuses the contact-detail builder, so retired
// custom-field values must be absent there too, regardless of include_sensitive.

import (
	"encoding/json"
	"testing"
	"time"

	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

func TestMCP_GetContact_HidesRetiredCustomFieldValues(t *testing.T) {
	f := newMCPFixture(t)
	subject := seedMCPContacts(t, f.db, f.alice.ID, 1, "Subject")[0]

	active := models.FieldDefinition{
		UserID: f.alice.ID, Label: "Active", Key: "mcp_active", Target: "contact",
		Type: "text", Sensitivity: models.RelationshipSensitivityNormal,
	}
	retired := models.FieldDefinition{
		UserID: f.alice.ID, Label: "Retired", Key: "mcp_retired", Target: "contact",
		Type: "text", Sensitivity: models.RelationshipSensitivityNormal,
	}
	require.NoError(t, f.db.Create(&active).Error)
	require.NoError(t, f.db.Create(&retired).Error)
	require.NoError(t, f.db.Model(&models.FieldDefinition{}).Where("id = ?", retired.ID).
		Update("retired_at", time.Now().UTC()).Error)
	for _, item := range []struct {
		def   models.FieldDefinition
		value string
	}{
		{active, "ActiveMark"},
		{retired, "RetiredMark"},
	} {
		raw, err := json.Marshal(item.value)
		require.NoError(t, err)
		require.NoError(t, f.db.Create(&models.FieldValue{
			FieldDefinitionID: item.def.ID, UserID: f.alice.ID, EntityID: subject.VCardUID, Value: raw,
		}).Error)
	}

	for _, include := range []bool{false, true} {
		r := f.call(t, f.alice.ID, "get_contact", map[string]any{"id": subject.ID, "include_sensitive": include})
		require.False(t, r.isError, r.text)
		values := mcpFieldValueStrings(t, r.structured)
		assert.Contains(t, values, "ActiveMark", "include_sensitive=%v keeps active values", include)
		assert.NotContains(t, values, "RetiredMark", "include_sensitive=%v must hide retired values", include)
	}
}
