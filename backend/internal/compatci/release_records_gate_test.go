// Issues #4589, #4608: a patch release is cut from release/vX.Y.Z, and nothing noticed
// when its records never came back to main. releaserecordscheck does; these
// tests pin where it runs. It must run for main only, because a release branch
// legitimately lacks the records of releases cut after it forked.
package compatci

import (
	"strings"
	"testing"
)

func releaseRecordsStep(t *testing.T, file, job string) ciStep {
	t.Helper()
	for _, step := range loadCIWorkflow(t, file).Jobs[job].Steps {
		if strings.Contains(step.Run, "./cmd/releaserecordscheck") {
			return step
		}
	}
	t.Fatalf("%s job %q does not run ./cmd/releaserecordscheck", file, job)
	return ciStep{}
}

func assertStepCondition(t *testing.T, step ciStep, wants ...string) {
	t.Helper()
	got := strings.Join(strings.Fields(step.If), " ")
	for _, want := range wants {
		if !strings.Contains(got, want) {
			t.Errorf("step %q condition %q lacks %q", step.Name, got, want)
		}
	}
}

func TestReleaseRecordsCheckRunsForMainInRequiredJob(t *testing.T) {
	step := releaseRecordsStep(t, "unit-tests.yml", "docs-citations")
	assertStepCondition(t, step,
		"github.repository == 'DrewBrunning/mycorrhizal-crm'",
		"github.event_name == 'pull_request' && github.base_ref == 'main'",
		// push, and the nightly run that reports a release nobody followed up.
		"github.event_name == 'push' || github.event_name == 'schedule'",
		"github.ref == 'refs/heads/main'",
	)
}

func TestReleaseRecordsCheckBlocksAFinalCutFromMain(t *testing.T) {
	step := releaseRecordsStep(t, "release.yml", "preflight")
	assertStepCondition(t, step, "inputs.ref == 'main'", "steps.validate.outputs.is_rc != 'true'")
}
