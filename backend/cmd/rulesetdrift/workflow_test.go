package main

import (
	"os"
	"path/filepath"
	"strings"
	"testing"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// The ruleset-drift step must never fall back to GITHUB_TOKEN. That token can
// list rulesets, but only sees the public view (no bypass_actors), so every
// committed ruleset would look drifted. Fork PRs and Dependabot runs get no
// GOVERNANCE_READ_TOKEN, so they must take the documented "skip, exit 0" path.
func TestGovernanceDriftSkipsWithoutReadToken(t *testing.T) {
	b, err := os.ReadFile(filepath.Join("..", "..", "..", ".github", "workflows", "governance-drift.yml"))
	require.NoError(t, err)
	wf := string(b)

	assert.False(t, strings.Contains(wf, "secrets.GOVERNANCE_READ_TOKEN || secrets.GITHUB_TOKEN"),
		"falling back to GITHUB_TOKEN yields the public ruleset view and false drift")
	assert.True(t, strings.Contains(wf, "GH_TOKEN: ${{ secrets.GOVERNANCE_READ_TOKEN }}"),
		"ruleset-drift must read only GOVERNANCE_READ_TOKEN")
	assert.True(t, strings.Contains(wf, `[ -z "${GH_TOKEN:-}" ]`),
		"step must exit 0 with a note when the token is unset")
}
