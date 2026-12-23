package gormerr_test

import (
	"testing"

	"mycorrhizal/internal/lint/gormerr"

	"golang.org/x/tools/go/analysis/analysistest"
)

// TestAnalyzer runs the pass over testdata/src/a, whose `// want` comments
// are the positive cases; every unannotated line (negatives, a_test.go) must
// produce no diagnostic. testdata/src/controllers pins the issue #3477 and #3478
// extensions (bare Creates and unchecked Count/Find/First are flagged in
// controllers _test.go) and testdata/src/services pins #3478 for services.
// analysistest.Run is itself the assertion — it fails unless the analyzer's
// diagnostics match those `// want` comments.
func TestAnalyzer(t *testing.T) {
	analysistest.Run(t, analysistest.TestData(), gormerr.Analyzer, "a", "controllers", "services")
}
