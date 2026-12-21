package prepr

import (
	"os"
	"path/filepath"
	"slices"
	"testing"
)

// TestLinkIconPathsSelectAreas pins issues #3885/#3887: the shared icon JSON and
// its generator run the frontend/Android suites (and the backend parity guard
// reads the JSON), while each generated artifact runs its own platform suite.
func TestLinkIconPathsSelectAreas(t *testing.T) {
	file, err := os.Open(filepath.Join(repoRoot(t), ".github", "filters.yaml"))
	if err != nil {
		t.Fatalf("open filters.yaml: %v", err)
	}
	defer file.Close()
	f, err := LoadFilters(file)
	if err != nil {
		t.Fatalf("LoadFilters: %v", err)
	}
	cases := []struct {
		path string
		want []string
	}{
		{"assets/link-field-type-icons.json", []string{"frontend", "android", "backend"}},
		{"scripts/link-icons/generate.mjs", []string{"frontend", "android"}},
		{"scripts/link-icons/generate.test.mjs", []string{"frontend", "android"}},
		{"frontend/src/linkFieldTypeIcons.generated.ts", []string{"frontend"}},
		{"android/core/ui/src/main/kotlin/com/mycorrhizal/crm/ui/icons/MdiLinkIconPaths.kt", []string{"android"}},
	}
	for _, tc := range cases {
		got := f.Select([]string{tc.path})
		for _, want := range tc.want {
			if !slices.Contains(got, want) {
				t.Errorf("Select([%q]) = %v, want it to contain %q", tc.path, got, want)
			}
		}
	}
}

// TestFrontendFastRunsLinkIconDrift pins the local mirror of the CI step in
// unit-tests.yml's Frontend (Vitest) job: the generator drift test runs for a
// frontend-selected change.
func TestFrontendFastRunsLinkIconDrift(t *testing.T) {
	area, ok := Lookup("frontend")
	if !ok {
		t.Fatal("frontend area missing")
	}
	found := false
	for _, cmd := range area.Fast {
		argv := append(append([]string{}, cmd.Argv...), cmd.Shell)
		if !slices.Contains(argv, "scripts/link-icons/generate.test.mjs") {
			continue
		}
		found = true
		if !slices.Contains(argv, "node") || !slices.Contains(argv, "--test") {
			t.Errorf("link-icons fast step = %+v, want node --test", cmd)
		}
	}
	if !found {
		t.Fatalf("frontend Fast has no link-icons drift step; got %v", labelsOf(area.Fast))
	}
}
