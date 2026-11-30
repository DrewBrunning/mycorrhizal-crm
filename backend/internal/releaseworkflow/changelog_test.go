package releaseworkflow

import (
	"strings"
	"testing"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

func TestCommittedDryRunChangelog(t *testing.T) {
	m := loadManual(t)
	assert.Empty(t, CheckDryRunChangelog(m.release))
}

// Each case breaks one half of the dry-run/real split (issue #3083): either the
// rehearsal stops assembling main's fragments, or a real release stops blocking
// on them.
func TestCheckDryRunChangelogCatchesEachRegression(t *testing.T) {
	guard := "          if [ \"$DRY_RUN\" = \"true\" ]; then\n            go run ./cmd/changelogassemble -write\n          fi\n"
	cases := []struct {
		name   string
		mutate func(t *testing.T, m *manualFiles)
		want   string
	}{
		{"dry-run branch dropped", func(t *testing.T, m *manualFiles) {
			m.release = replaceOnce(t, m.release, guard, "")
		}, "must run `changelogassemble -write` inside"},
		{"assemble outside the dry-run branch", func(t *testing.T, m *manualFiles) {
			m.release = replaceOnce(t, m.release, guard, "          go run ./cmd/changelogassemble -write\n")
		}, "must not assemble outside the dry-run branch"},
		{"check removed", func(t *testing.T, m *manualFiles) {
			m.release = replaceOnce(t, m.release, "if ! go run ./cmd/changelogassemble -check; then", "if false; then")
		}, "must keep a bare `changelogassemble -check`"},
		{"DRY_RUN env not from input", func(t *testing.T, m *manualFiles) {
			m.release = replaceOnce(t, m.release, "          DRY_RUN: ${{ inputs.dry_run }}\n        run: |\n          if [ \"$DRY_RUN\" = \"true\" ]; then\n            go run ./cmd/changelogassemble -write", "          DRY_RUN: \"false\"\n        run: |\n          if [ \"$DRY_RUN\" = \"true\" ]; then\n            go run ./cmd/changelogassemble -write")
		}, "must take DRY_RUN from"},
		{"step skipped in dry run", func(t *testing.T, m *manualFiles) {
			m.release = replaceOnce(t, m.release, "      - name: "+changelogGateStep+"\n", "      - name: "+changelogGateStep+"\n        if: ${{ inputs.dry_run }}\n")
		}, "must not be skipped via"},
		{"continue-on-error", func(t *testing.T, m *manualFiles) {
			m.release = replaceOnce(t, m.release, "      - name: "+changelogGateStep+"\n", "      - name: "+changelogGateStep+"\n        continue-on-error: true\n")
		}, "must not be continue-on-error"},
		{"step missing", func(t *testing.T, m *manualFiles) {
			m.release = replaceOnce(t, m.release, "- name: "+changelogGateStep, "- name: Gate - renamed")
		}, "release job needs the step"},
		{"release unparseable", func(t *testing.T, m *manualFiles) { m.release = "a: [" }, "does not parse"},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			m := loadManual(t)
			tc.mutate(t, &m)
			f := CheckDryRunChangelog(m.release)
			require.NotEmpty(t, f)
			assert.Contains(t, strings.Join(f, "\n"), tc.want)
		})
	}
}
