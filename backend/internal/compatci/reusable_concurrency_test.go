package compatci

// Issue #3707: a reusable workflow's top-level `concurrency:` is evaluated
// with the CALLER's `github` context. release.yml (dry run) and
// nightly-tests-on-demand.yml are both `workflow_dispatch` on main, so a
// group of `unit-tests-${{ github.event_name }}-${{ github.ref }}` resolved to
// the same string for both: the release's unit-tests leg sat pending for
// 1h50m behind the on-demand run's and the dry-run watcher timed out. Worse,
// GitHub keeps one pending run per group, so a third entrant cancels the
// pending one -- a real release could be cancelled, not just delayed.
// `github.workflow` is the caller's name inside a called workflow, so putting
// it in the group keeps each caller in its own lane.

import (
	"os"
	"path/filepath"
	"sort"
	"strings"
	"testing"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"go.yaml.in/yaml/v3"
)

type concurrencyWorkflow struct {
	On          yaml.Node `yaml:"on"`
	Concurrency yaml.Node `yaml:"concurrency"`
}

// hasWorkflowCall reports whether an `on:` node (scalar, sequence or mapping)
// declares the workflow_call trigger.
func hasWorkflowCall(on yaml.Node) bool {
	switch on.Kind {
	case yaml.ScalarNode:
		return on.Value == "workflow_call"
	case yaml.SequenceNode:
		for _, n := range on.Content {
			if n.Value == "workflow_call" {
				return true
			}
		}
	case yaml.MappingNode:
		for i := 0; i < len(on.Content); i += 2 {
			if on.Content[i].Value == "workflow_call" {
				return true
			}
		}
	}
	return false
}

// concurrencyGroup returns the top-level group expression, whether written as
// `concurrency: <group>` or `concurrency: {group: <group>}`; "" when absent.
func concurrencyGroup(c yaml.Node) string {
	switch c.Kind {
	case yaml.ScalarNode:
		return c.Value
	case yaml.MappingNode:
		for i := 0; i < len(c.Content); i += 2 {
			if c.Content[i].Value == "group" {
				return c.Content[i+1].Value
			}
		}
	}
	return ""
}

// callerScopeFindings lists reusable workflows whose top-level concurrency
// group would collide across different callers.
func callerScopeFindings(workflows map[string][]byte) ([]string, error) {
	var out []string
	for name, src := range workflows {
		var w concurrencyWorkflow
		if err := yaml.Unmarshal(src, &w); err != nil {
			return nil, err
		}
		if !hasWorkflowCall(w.On) {
			continue
		}
		group := concurrencyGroup(w.Concurrency)
		if group == "" {
			continue
		}
		if !strings.Contains(group, "github.workflow") {
			out = append(out, name+": concurrency group "+group+" does not include ${{ github.workflow }}, so two different callers (e.g. release.yml and nightly-tests-on-demand.yml) share one lane")
		}
	}
	sort.Strings(out)
	return out, nil
}

func TestReusableWorkflowConcurrencyIsCallerScoped(t *testing.T) {
	paths, err := filepath.Glob(filepath.Join(workflowsDirRel, "*.yml"))
	require.NoError(t, err)
	require.NotEmpty(t, paths)
	workflows := map[string][]byte{}
	for _, p := range paths {
		src, err := os.ReadFile(p)
		require.NoError(t, err)
		workflows[filepath.Base(p)] = src
	}
	findings, err := callerScopeFindings(workflows)
	require.NoError(t, err)
	assert.Empty(t, findings)
}

func TestCallerScopeFindingsMutations(t *testing.T) {
	cases := map[string]struct {
		src  string
		want int
	}{
		"event-and-ref only (the #3707 shape)": {"on:\n  workflow_call:\nconcurrency:\n  group: x-${{ github.event_name }}-${{ github.ref }}\n", 1},
		"static group":                         {"on: [push, workflow_call]\nconcurrency:\n  group: zap-dast\n", 1},
		"scalar concurrency":                   {"on: workflow_call\nconcurrency: x-${{ github.ref }}\n", 1},
		"caller-scoped":                        {"on:\n  workflow_call:\nconcurrency:\n  group: x-${{ github.workflow }}-${{ github.ref }}\n", 0},
		"not reusable":                         {"on:\n  push:\nconcurrency:\n  group: x-${{ github.ref }}\n", 0},
		"no concurrency":                       {"on:\n  workflow_call:\n", 0},
	}
	for name, tc := range cases {
		t.Run(name, func(t *testing.T) {
			got, err := callerScopeFindings(map[string][]byte{"w.yml": []byte(tc.src)})
			require.NoError(t, err)
			assert.Len(t, got, tc.want)
		})
	}
}
