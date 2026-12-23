package compatci

// A fork mirrors upstream but has none of its accounts, secrets or repository
// settings, and nobody should have to create them to keep a fork green. Work
// that needs them, or that nobody needs in order to merge into a fork
// (scheduled runs, publication, upstream triage), runs only upstream. This
// pins those guards so a new workflow cannot silently drop them.

import (
	"os"
	"path/filepath"
	"regexp"
	"slices"
	"strings"
	"testing"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"go.yaml.in/yaml/v3"
)

const (
	upstreamOnly = "github.repository == 'DrewBrunning/mycorrhizal-crm'"
	// scheduleGuard keeps push, pull_request and manual runs working in forks.
	scheduleGuard = "(github.event_name != 'schedule' || " + upstreamOnly + ")"
)

// upstreamOnlyWorkflows never run in a fork, whatever the event.
var upstreamOnlyWorkflows = map[string]string{
	"alpine-pin-bump.yml":                 "needs the release GitHub App",
	"bypassed-check-alert.yml":            "assumes the upstream ruleset and PR-only merges",
	"codecov-patch-stub-workflow-run.yml": "only serves upstream's Codecov contexts",
	"dependency-review.yml":               "needs the dependency graph, which forks have disabled",
	"docker-publish.yml":                  "publishes images and releases",
	"docs.yml":                            "needs GitHub Pages",
	"governance-drift.yml":                "compares against upstream's live rulesets and releases",
	"main-failure-alert.yml":              "files upstream triage issues",
	"nightly-failure-alert.yml":           "files upstream triage issues",
	"nightly-failure-reconcile.yml":       "files upstream triage issues",
	"promote-rc.yml":                      "needs the release GitHub App",
	"rc-fix.yml":                          "enforces upstream's release process",
	"release-dry-run.yml":                 "rehearses the upstream release",
	"release.yml":                         "needs the release GitHub App",
	"scorecard.yml":                       "publishes upstream's public score",
	"security-cadence.yml":                "tracks upstream maintainer obligations",
	"syft-sbom.yml":                       "signs into the public transparency log",
}

type guardedWorkflow struct {
	On   map[string]any   `yaml:"on"`
	Jobs map[string]ciJob `yaml:"jobs"`
}

var (
	statusFunction = regexp.MustCompile(`(always|failure|cancelled)\(\)`)
	// needsSuccess matches `needs.a.result == 'success'`, alone or as a
	// parenthesised `||` chain of such terms.
	needsSuccess = regexp.MustCompile(`^\(?needs\.[\w-]+\.result == 'success'(\s*\|\|\s*needs\.[\w-]+\.result == 'success')*\)?$`)
)

// canStartRun reports whether a job can run when everything it needs was
// skipped. A job without a status function is skipped along with its
// dependencies, as is one that demands that a dependency succeeded.
func canStartRun(j ciJob) bool {
	if j.Needs == nil {
		return true
	}
	return statusFunction.MatchString(j.If) && !slices.ContainsFunc(conjuncts(j.If), needsSuccess.MatchString)
}

// requires reports whether guard is a top-level conjunct of cond, so that no
// `||` branch can bypass it. It descends through parenthesised `&&` groups
// (the draft guard from #3551 wraps a job's original condition in an extra
// pair), but never through `||`.
func requires(cond, guard string) bool {
	terms := conjuncts(cond)
	if len(terms) == 1 {
		term := strings.TrimSpace(terms[0])
		if term == guard {
			return true
		}
		// A single parenthesised term may itself be an `&&` group.
		if inner := stripOuterParens(term); inner != term {
			return requires(inner, guard)
		}
		return false
	}
	for _, term := range terms {
		if requires(term, guard) {
			return true
		}
	}
	return false
}

// stripOuterParens removes one pair of parentheses that encloses the whole
// condition, so a guard nested by grouping (`((a) && (b))`) is still
// recognised as a top-level conjunct. Callers recurse, so removing one layer
// at a time keeps `((guard))` distinguishable from `(a || b)`.
func stripOuterParens(cond string) string {
	cond = strings.TrimSpace(cond)
	if len(cond) < 2 || cond[0] != '(' || cond[len(cond)-1] != ')' {
		return cond
	}
	depth := 0
	for i := 0; i < len(cond); i++ {
		switch cond[i] {
		case '(':
			depth++
		case ')':
			depth--
			if depth == 0 && i != len(cond)-1 {
				return cond
			}
		}
	}
	return cond[1 : len(cond)-1]
}

// conjuncts splits cond on its top-level `&&`. A condition with a top-level
// `||` has none, nor does one that is only partly inside `${{ }}`, which GitHub
// treats as a non-empty and so always true string.
func conjuncts(cond string) []string {
	cond = strings.TrimSpace(cond)
	if strings.HasPrefix(cond, "${{") && strings.HasSuffix(cond, "}}") {
		cond = cond[len("${{") : len(cond)-len("}}")]
	}
	if strings.Contains(cond, "${{") || strings.Contains(cond, "}}") {
		return nil
	}
	depth, start := 0, 0
	var terms []string
	for i := 0; i < len(cond); i++ {
		switch {
		case cond[i] == '(':
			depth++
		case cond[i] == ')':
			depth--
		case depth == 0 && strings.HasPrefix(cond[i:], "||"):
			return nil
		case depth == 0 && strings.HasPrefix(cond[i:], "&&"):
			terms = append(terms, strings.TrimSpace(cond[start:i]))
			start = i + 2
		}
	}
	return append(terms, strings.TrimSpace(cond[start:]))
}

func guardedWorkflows(t *testing.T) map[string]guardedWorkflow {
	t.Helper()
	paths, err := filepath.Glob(filepath.Join(workflowsDirRel, "*.yml"))
	require.NoError(t, err)
	require.NotEmpty(t, paths)
	out := map[string]guardedWorkflow{}
	for _, p := range paths {
		src, err := os.ReadFile(p)
		require.NoError(t, err)
		var w guardedWorkflow
		require.NoError(t, yaml.Unmarshal(src, &w), p)
		out[filepath.Base(p)] = w
	}
	return out
}

func TestForksSkipUpstreamOnlyWorkflows(t *testing.T) {
	all := guardedWorkflows(t)
	for file, reason := range upstreamOnlyWorkflows {
		w, ok := all[file]
		require.True(t, ok, "%s no longer exists; update upstreamOnlyWorkflows", file)
		for name, job := range w.Jobs {
			if canStartRun(job) {
				assert.True(t, requires(job.If, upstreamOnly), "%s job %s must require %q (%s)", file, name, upstreamOnly, reason)
			}
		}
	}
}

func TestForksSkipScheduledRuns(t *testing.T) {
	for file, w := range guardedWorkflows(t) {
		if _, scheduled := w.On["schedule"]; !scheduled {
			continue
		}
		for name, job := range w.Jobs {
			if canStartRun(job) {
				assert.True(t, requires(job.If, scheduleGuard) || requires(job.If, upstreamOnly),
					"%s job %s must require %q", file, name, scheduleGuard)
			}
		}
	}
}

func TestForksSkipCodecov(t *testing.T) {
	uploads := 0
	for file, w := range guardedWorkflows(t) {
		if _, skipped := upstreamOnlyWorkflows[file]; skipped {
			continue
		}
		for name, job := range w.Jobs {
			for _, step := range job.Steps {
				if !strings.HasPrefix(step.Uses, "codecov/") {
					continue
				}
				uploads++
				assert.True(t, requires(step.If, upstreamOnly),
					"%s job %s step %q needs a Codecov account, so it must require %q", file, name, step.Name, upstreamOnly)
			}
		}
	}
	assert.NotZero(t, uploads, "no Codecov upload found; the scan is broken")

	stub, ok := loadCIWorkflow(t, "unit-tests.yml").Jobs["codecov-patch-stub"]
	require.True(t, ok, "unit-tests.yml has no codecov-patch-stub job")
	assert.True(t, requires(stub.If, upstreamOnly), "codecov-patch-stub only serves upstream's Codecov contexts, so it must require %q", upstreamOnly)
}

func TestCanStartRunWhenDependenciesAreSkipped(t *testing.T) {
	job := func(cond string) ciJob { return ciJob{Needs: "a", If: cond} }
	assert.True(t, canStartRun(ciJob{}))
	assert.True(t, canStartRun(job("always()")))
	assert.True(t, canStartRun(job("!cancelled() && needs.a.result != 'failure'")))
	assert.True(t, canStartRun(job("always() && (needs.a.result == 'success' || inputs.force)")))
	assert.False(t, canStartRun(job("")))
	assert.False(t, canStartRun(job("always() && needs.a.result == 'success'")))
	assert.False(t, canStartRun(job("${{ always() && (needs.a.result == 'success' || needs.b.result == 'success') }}")))
}

func TestRequiresRejectsBypassableGuards(t *testing.T) {
	assert.True(t, requires(upstreamOnly, upstreamOnly))
	assert.True(t, requires("${{ always() && "+upstreamOnly+" }}", upstreamOnly))
	assert.True(t, requires(scheduleGuard+" && (a || b)", scheduleGuard))
	assert.False(t, requires("", upstreamOnly))
	assert.False(t, requires(upstreamOnly+" || always()", upstreamOnly))
	assert.False(t, requires("(a || "+upstreamOnly+")", upstreamOnly))
	assert.False(t, requires("${{ always() }} && "+upstreamOnly, upstreamOnly))

	// #3551 prefixed every job with the draft guard and wrapped the original
	// condition in parens: the existing guards must still be found, and a
	// bypassable branch inside the group must still be rejected.
	draftGuard := "(github.event_name != 'pull_request' || github.event.pull_request.draft == false)"
	assert.True(t, requires(draftGuard+" && "+upstreamOnly, upstreamOnly))
	assert.True(t, requires(draftGuard+" && ("+scheduleGuard+" && (a || b))", scheduleGuard))
	assert.False(t, requires(draftGuard+" && (a || "+upstreamOnly+")", upstreamOnly))
}
