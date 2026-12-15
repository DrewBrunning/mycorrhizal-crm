package compatci

// Issue #3707 follow-up: the nightly `property` leg ran its 8000-check
// generative pass under `-race`. The backend's SQLite is pure Go
// (modernc.org/sqlite), so the race detector instruments the whole database
// engine: that pass took 2h26m on a quiet night and 3h34m on a contended one
// (of a 240-minute job limit), while the identical 8000 checks without -race
// took 15 minutes. Race detection depends on concurrency, not iteration
// count, so the -race pass runs the property leg at the push tier and a
// separate gating no-race pass carries the nightly depth.

import (
	"strings"
	"testing"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"go.yaml.in/yaml/v3"
)

const deepPropertyStep = "Deep property pass (nightly depth, no -race)"

type depthStep struct {
	Name            string         `yaml:"name"`
	If              string         `yaml:"if"`
	Run             string         `yaml:"run"`
	ContinueOnError any            `yaml:"continue-on-error"`
	Env             map[string]any `yaml:"env"`
}

// propertyDepthFindings checks unit-tests.yml's backend-tests job.
func propertyDepthFindings(src []byte) ([]string, error) {
	var w struct {
		Jobs map[string]struct {
			Steps []depthStep `yaml:"steps"`
		} `yaml:"jobs"`
	}
	if err := yaml.Unmarshal(src, &w); err != nil {
		return nil, err
	}
	job, ok := w.Jobs["backend-tests"]
	if !ok {
		return []string{"unit-tests.yml has no backend-tests job"}, nil
	}
	var out []string
	var race, deep, cover *depthStep
	for i := range job.Steps {
		s := &job.Steps[i]
		switch {
		case strings.HasPrefix(s.Name, "Run tests"):
			race = s
		case s.Name == deepPropertyStep:
			deep = s
		case strings.HasPrefix(s.Name, "Collect coverage"):
			cover = s
		}
	}
	if race == nil {
		return append(out, "backend-tests has no `Run tests` (-race) step"), nil
	}
	rc, _ := race.Env["RAPID_CHECKS"].(string)
	if !strings.Contains(rc, "matrix.leg == 'property'") || !strings.Contains(rc, "'1000'") {
		out = append(out, "the -race `Run tests` step must cap RAPID_CHECKS at the push tier ('1000') for the property leg")
	}
	if deep == nil {
		return append(out, "backend-tests has no `"+deepPropertyStep+"` step carrying the nightly depth"), nil
	}
	if !strings.Contains(deep.If, "matrix.leg == 'property'") || !strings.Contains(deep.If, "inputs.nightly") || !strings.Contains(deep.If, "'schedule'") {
		out = append(out, "the deep property pass must run on the property leg at nightly depth (schedule or inputs.nightly)")
	}
	if strings.Contains(deep.Run, "-race") {
		out = append(out, "the deep property pass must not use -race (that is the 10x cost this split removes)")
	}
	if deep.ContinueOnError != nil && deep.ContinueOnError != false {
		out = append(out, "the deep property pass must gate the job (no continue-on-error)")
	}
	if _, overridden := deep.Env["RAPID_CHECKS"]; overridden {
		out = append(out, "the deep property pass must inherit the job's tiered RAPID_CHECKS (8000 at nightly depth)")
	}
	if cover != nil && !strings.Contains(cover.If, "matrix.leg != 'property'") {
		out = append(out, "the coverage pass must not re-run the property leg at nightly depth; the deep pass writes its profile")
	}
	return out, nil
}

func TestNightlyPropertyDepthRunsWithoutRace(t *testing.T) {
	findings, err := propertyDepthFindings(readWorkflowFile(t, "unit-tests.yml"))
	require.NoError(t, err)
	assert.Empty(t, findings)
}

func TestPropertyDepthFindingsMutations(t *testing.T) {
	good := `jobs:
  backend-tests:
    steps:
      - name: Run tests (retry-on-failure, except nightly)
        env:
          RAPID_CHECKS: ${{ (matrix.leg == 'property' && (github.event_name == 'schedule' || inputs.nightly)) && '1000' || env.RAPID_CHECKS }}
        run: gotestsum -- -race
      - name: Deep property pass (nightly depth, no -race)
        if: matrix.leg == 'property' && (github.event_name == 'schedule' || inputs.nightly)
        run: go test ./x -coverprofile=c.out
      - name: Collect coverage (no retry)
        if: always() && !(matrix.leg == 'property' && (github.event_name == 'schedule' || inputs.nightly)) || matrix.leg != 'property'
        run: go test ./x
`
	got, err := propertyDepthFindings([]byte(good))
	require.NoError(t, err)
	assert.Empty(t, got)

	mutations := map[string][2]string{
		"race pass keeps nightly depth": {"&& '1000' ||", "&& '8000' ||"},
		"deep pass uses -race":          {"go test ./x -coverprofile", "go test ./x -race -coverprofile"},
		"deep pass is non-gating":       {"        run: go test ./x -coverprofile=c.out\n", "        continue-on-error: true\n        run: go test ./x -coverprofile=c.out\n"},
		"deep pass step missing":        {"Deep property pass (nightly depth, no -race)", "Something else"},
		"deep pass not nightly-scoped":  {"        if: matrix.leg == 'property' && (github.event_name == 'schedule' || inputs.nightly)\n", "        if: matrix.leg == 'property'\n"},
		"coverage re-runs the leg":      {" || matrix.leg != 'property'\n", "\n"},
	}
	for name, m := range mutations {
		t.Run(name, func(t *testing.T) {
			require.Contains(t, good, m[0])
			got, err := propertyDepthFindings([]byte(strings.Replace(good, m[0], m[1], 1)))
			require.NoError(t, err)
			assert.NotEmpty(t, got)
		})
	}
}
