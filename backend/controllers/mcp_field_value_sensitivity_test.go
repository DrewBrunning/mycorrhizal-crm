package controllers

// MCP get_contact builds the owner-facing contact detail, which carries every
// custom-field value so the owner's own detail view is full fidelity. MCP is a
// copy out to the caller's model, so include_sensitive=false must withhold
// values whose definition is private or secret, the same default-deny the
// tool already applies to addresses, personalInfo and relationship edges.

import (
	"context"
	"encoding/json"
	"testing"

	"mycorrhizal/config"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

func seedMCPFieldValueTiers(t *testing.T, f *mcpFixture, subject models.Contact) {
	t.Helper()
	for _, tier := range []struct{ key, sensitivity, value string }{
		{"mcp_fv_normal", models.RelationshipSensitivityNormal, "NormalMark"},
		{"mcp_fv_private", models.RelationshipSensitivityPrivate, "PrivateMark"},
		{"mcp_fv_secret", models.RelationshipSensitivitySecret, "SecretMark"},
	} {
		def := models.FieldDefinition{UserID: f.alice.ID, Label: tier.key, Key: tier.key, Target: "contact", Type: "text", Sensitivity: tier.sensitivity}
		require.NoError(t, f.db.Create(&def).Error)
		raw, err := json.Marshal(tier.value)
		require.NoError(t, err)
		require.NoError(t, f.db.Create(&models.FieldValue{FieldDefinitionID: def.ID, UserID: f.alice.ID, EntityID: subject.VCardUID, Value: raw}).Error)
	}
}

func mcpFieldValueStrings(t *testing.T, structured map[string]any) []string {
	t.Helper()
	rawValues, ok := structured["field_values"].([]any)
	require.True(t, ok, "get_contact must return a field_values array")
	out := make([]string, 0, len(rawValues))
	for _, raw := range rawValues {
		if s, ok := raw.(map[string]any)["value"].(string); ok {
			out = append(out, s)
		}
	}
	return out
}

func TestMCP_GetContact_WithholdsSensitiveCustomFieldValuesByDefault(t *testing.T) {
	f := newMCPFixture(t)
	subject := seedMCPContacts(t, f.db, f.alice.ID, 1, "Subject")[0]
	seedMCPFieldValueTiers(t, f, subject)

	get := func(include bool) []string {
		t.Helper()
		r := f.call(t, f.alice.ID, "get_contact", map[string]any{"id": subject.ID, "include_sensitive": include})
		require.False(t, r.isError, r.text)
		return mcpFieldValueStrings(t, r.structured)
	}

	assert.Equal(t, []string{"NormalMark"}, get(false),
		"private/secret custom-field values must not reach MCP get_contact without include_sensitive")
	assert.ElementsMatch(t, []string{"NormalMark", "PrivateMark", "SecretMark"}, get(true),
		"include_sensitive=true must include every custom-field tier, like the tool's other sensitive data")
}

// The filter belongs to the MCP copy-out, not to the shared builder: the
// owner's own REST detail stays full fidelity.
func TestBuildContactDetailScoped_KeepsEveryCustomFieldValueForTheOwner(t *testing.T) {
	f := newMCPFixture(t)
	subject := seedMCPContacts(t, f.db, f.alice.ID, 1, "Subject")[0]
	seedMCPFieldValueTiers(t, f, subject)

	detail, err := buildContactDetailScoped(context.Background(), f.db, f.alice.ID, &subject, config.Config{}, false, nil)
	require.NoError(t, err)
	values := make([]string, 0, len(detail.FieldValues))
	for _, v := range detail.FieldValues {
		var s string
		require.NoError(t, json.Unmarshal(v.Value, &s))
		values = append(values, s)
	}
	assert.ElementsMatch(t, []string{"NormalMark", "PrivateMark", "SecretMark"}, values)
}

// A failed definition lookup must fail the read, never fall back to
// returning the unfiltered values.
func TestMCPWithholdSensitiveFieldValues_FailsClosedWhenDefinitionsAreUnreadable(t *testing.T) {
	f := newMCPFixture(t)
	subject := seedMCPContacts(t, f.db, f.alice.ID, 1, "Subject")[0]
	seedMCPFieldValueTiers(t, f, subject)
	var values []models.FieldValue
	require.NoError(t, f.db.Where("user_id = ?", f.alice.ID).Find(&values).Error)
	require.Len(t, values, 3)

	dbtest.HideTable(t, f.db, "field_definitions")
	kept, err := mcpWithholdSensitiveFieldValues(f.db, f.alice.ID, values)
	require.Error(t, err)
	assert.Nil(t, kept)

	empty, err := mcpWithholdSensitiveFieldValues(f.db, f.alice.ID, nil)
	require.NoError(t, err, "no values means no lookup")
	assert.Empty(t, empty)
}
