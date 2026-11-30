package releaseworkflow

import (
	"strings"
	"testing"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// Issue #3041 (Part 4): the accessibility spec only expands to every theme x
// mode in the release battery. That chain is three separate files:
//
//	release-dry-run.yml  -> dispatches release.yml with dry_run=true
//	release-validate.yml -> calls e2e-tests.yml with all_themes: true
//	e2e-tests.yml        -> maps inputs.all_themes to A11Y_ALL_THEMES
//
// Any link can be removed without a test noticing, and the per-PR runs would
// keep passing because they deliberately stay on the default theme. Pin the
// wiring here rather than trusting the release-gates prose.
func TestCommittedThemeMatrixWiring(t *testing.T) {
	validate, errs := parseDoc(
		"release-validate.yml",
		committedFile(t, ".github/workflows/release-validate.yml"),
	)
	require.Empty(t, errs)
	with := asMap(jobOf(validate, "e2e-tests")["with"])
	assert.Equal(
		t,
		true,
		with["all_themes"],
		"release-validate.yml must call e2e-tests.yml with all_themes: true",
	)

	e2eTests, errs := parseDoc(
		"e2e-tests.yml",
		committedFile(t, ".github/workflows/e2e-tests.yml"),
	)
	require.Empty(t, errs)
	on := asMap(e2eTests["on"])
	allThemes := asMap(asMap(asMap(on["workflow_call"])["inputs"])["all_themes"])
	assert.Equal(t, "boolean", allThemes["type"], "all_themes must stay a boolean input")
	assert.Equal(t, false, allThemes["default"], "per-PR runs must default to the default theme")

	found := false
	for _, jobValue := range asMap(e2eTests["jobs"]) {
		for _, step := range stepsOf(asMap(jobValue)) {
			env := asMap(step["env"])
			if value, ok := env["A11Y_ALL_THEMES"].(string); ok &&
				strings.Contains(value, "inputs.all_themes") {
				found = true
			}
		}
	}
	assert.True(
		t,
		found,
		"no e2e-tests.yml step maps inputs.all_themes to A11Y_ALL_THEMES",
	)

	dryRun := committedFile(t, ".github/workflows/release-dry-run.yml")
	assert.Contains(t, dryRun, "gh workflow run release.yml",
		"the weekly dry run must dispatch release.yml")
	assert.Contains(t, dryRun, "dry_run=true",
		"the weekly dry run must exercise the battery, not a real release")
}
