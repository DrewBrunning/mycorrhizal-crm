package models

import (
	"os"
	"regexp"
	"strings"
	"testing"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	yaml "go.yaml.in/yaml/v3"
)

// Issue #2463: Detail always yields an array, whatever the column holds.
func TestImportRunDetail_AlwaysAnArray(t *testing.T) {
	for name, raw := range map[string]string{
		"empty":     "",
		"null":      "null",
		"malformed": "{not json",
		"no issues": "[]",
	} {
		got := ImportRun{IssuesJSON: raw}.Detail()
		assert.NotNil(t, got.Issues, name)
		assert.Empty(t, got.Issues, name)
	}

	got := ImportRun{IssuesJSON: `[{"row":3,"name":"A","email":"","phone":"","status":"failed","reason":"r"}]`}.Detail()
	assert.Equal(t, []ImportRowIssue{{Row: 3, Name: "A", Status: "failed", Reason: "r"}}, got.Issues)
}

// Issue #2741: warning issues share the cap with skipped/failed ones but never
// crowd them out, and keep their concept.
func TestStoredImportIssues_WarningsNeverCrowdOutSkippedAndFailed(t *testing.T) {
	var in []ImportRowIssue
	for i := 0; i < MaxImportRunIssues; i++ {
		in = append(in, ImportRowIssue{Row: i + 1, Status: "warning", Concept: "birthday"})
	}
	in = append(in, ImportRowIssue{Row: 5000, Status: "failed", Reason: "x"})
	out := storedImportIssues(in)
	assert.Len(t, out, MaxImportRunIssues)
	assert.Equal(t, "failed", out[0].Status)
	assert.Equal(t, "birthday", out[1].Concept)
}

// Issue #4427: a not_carried warning's value is contact data. Neither the Value
// field nor the English reason that repeats it may reach the stored copy; the
// caller's live issues and every other reason stay as they were.
func TestStoredImportIssues_NotCarriedValueIsDropped(t *testing.T) {
	in := []ImportRowIssue{
		{Row: 1, Name: "Ada", Status: "warning", Concept: "not_carried", Field: "pronouns", Value: "she/her", Reason: "pronouns not carried over: she/her"},
		{Row: 2, Name: "Bob", Status: "warning", Concept: "birthday", Reason: "birthday not imported: invalid value"},
		{Row: 3, Name: "Cy", Status: "failed", Reason: "Failed to create contact"},
	}
	out := storedImportIssues(in)

	assert.Equal(t, "not_carried", out[0].Concept)
	assert.Equal(t, "pronouns", out[0].Field)
	assert.Empty(t, out[0].Value)
	assert.NotContains(t, out[0].Reason, "she/her")
	assert.Contains(t, out[0].Reason, "pronouns")
	assert.Equal(t, in[1:], out[1:], "other issues are stored unchanged")
	assert.Equal(t, "she/her", in[0].Value, "the live report keeps the value")
	assert.Equal(t, "pronouns not carried over: she/her", in[0].Reason, "the live report keeps the reason")
}

// Issue #4427: the spec documents the not_carried concept, its two optional
// fields and every added-value kind.
func TestImportOpenAPI_DocumentsNotCarriedWarningAndAddedKinds(t *testing.T) {
	raw, err := os.ReadFile("../openapi.yaml")
	require.NoError(t, err)
	var doc struct {
		Components struct {
			Schemas map[string]struct {
				Required   []string `yaml:"required"`
				Properties map[string]struct {
					Type        string   `yaml:"type"`
					Enum        []string `yaml:"enum"`
					Description string   `yaml:"description"`
				} `yaml:"properties"`
			} `yaml:"schemas"`
		} `yaml:"components"`
	}
	require.NoError(t, yaml.Unmarshal(raw, &doc))

	issue := doc.Components.Schemas["ImportRowIssue"]
	assert.ElementsMatch(t, []string{"birthday", "anniversary", "not_carried"}, issue.Properties["concept"].Enum)
	for _, name := range []string{"field", "value"} {
		assert.Equal(t, "string", issue.Properties[name].Type, "ImportRowIssue.%s", name)
		assert.NotContains(t, issue.Required, name, "%s is optional", name)
	}

	kind := doc.Components.Schemas["ImportAddedValue"].Properties["kind"]
	documented := kind.Enum
	if len(documented) == 0 {
		documented = regexp.MustCompile(`[a-z]+(?:_[a-z]+)*`).FindAllString(strings.TrimPrefix(kind.Description, "One of "), -1)
	}
	require.NotEmpty(t, ImportAddedKinds)
	assert.Subset(t, documented, ImportAddedKinds)
}
