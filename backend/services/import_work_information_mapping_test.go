package services

// Issue #4097: SuggestColumnMappings must map the CSV export's own "Work
// Information" header (and keep its existing aliases), while the CRM-only
// columns stay unmapped because the account bundle is the full restore path.

import (
	"testing"

	"github.com/stretchr/testify/assert"
)

func TestSuggestColumnMappings_ExportedWorkInformationHeaderMaps(t *testing.T) {
	mappings := SuggestColumnMappings([]string{"Work Information"})
	assert.Equal(t, "work_information", findMapping(t, mappings, "Work Information").ContactField)
}

func TestSuggestColumnMappings_ExistingWorkInformationAliasesStillMap(t *testing.T) {
	headers := []string{"Work", "work_information", "Job", "Occupation"}
	mappings := SuggestColumnMappings(headers)
	for _, header := range headers {
		assert.Equalf(t, "work_information", findMapping(t, mappings, header).ContactField,
			"existing alias %q must keep mapping", header)
	}
}

func TestBuildContactFromRow_ExportedWorkInformationRoundTrips(t *testing.T) {
	headers := []string{"Firstname", "Lastname", "Work Information"}
	row := []string{"Ada", "Lovelace", "Engineer"}
	c := BuildContactFromRow(1, headers, row, SuggestColumnMappings(headers))
	assert.Equal(t, "Engineer", c.WorkInformation)
}

func TestSuggestColumnMappings_CRMExportColumnsStayUnmapped(t *testing.T) {
	// The CSV wizard imports ordinary contact columns; periods, ambient,
	// target closeness, archived/favorite and the JSON arrays are not mapped
	// from CSV (the account bundle restores them).
	headers := []string{
		"Periods", "Ambient", "Target Closeness", "Archived", "Favorite",
		"Emails JSON", "Phones JSON", "URLs JSON", "IMPPs JSON",
	}
	mappings := SuggestColumnMappings(headers)
	for _, header := range headers {
		assert.Equalf(t, "", findMapping(t, mappings, header).ContactField,
			"%q must stay unmapped in the CSV wizard", header)
	}
}
