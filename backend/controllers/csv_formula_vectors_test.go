package controllers

// Issue #3473: the CSV formula-injection neutralization is a cross-client
// contract (Go export, web import report, Android import report). The inputs
// and expected outputs live in shared/csv-formula-vectors.json so the three
// implementations are tested against one list instead of three drifting
// paraphrases. This is the Go consumer, pinning csvSafe itself.

import (
	"encoding/json"
	"os"
	"path/filepath"
	"testing"

	"github.com/stretchr/testify/require"
)

type csvFormulaVector struct {
	Name   string `json:"name"`
	Input  string `json:"input"`
	Output string `json:"output"`
}

type csvFormulaVectorFile struct {
	Vectors []csvFormulaVector `json:"vectors"`
}

func loadCSVFormulaVectors(t *testing.T) []csvFormulaVector {
	t.Helper()
	path := filepath.Join("..", "..", "shared", "csv-formula-vectors.json")
	raw, err := os.ReadFile(path)
	require.NoErrorf(t, err, "read shared formula vectors at %s", path)

	var file csvFormulaVectorFile
	require.NoError(t, json.Unmarshal(raw, &file))
	require.NotEmpty(t, file.Vectors, "the shared vector file must not be empty")
	return file.Vectors
}

func TestCsvSafeSharedFormulaVectors(t *testing.T) {
	for _, v := range loadCSVFormulaVectors(t) {
		t.Run(v.Name, func(t *testing.T) {
			require.Equal(t, v.Output, csvSafe(v.Input),
				"csvSafe must neutralize the shared vector %q", v.Input)
		})
	}
}

// A value with ordinary leading whitespace and no formula leader must pass
// through untouched: the neutralizer must not mangle names that merely start
// with a space.
func TestCsvSafeLeadingWhitespaceWithoutLeaderIsUntouched(t *testing.T) {
	require.Equal(t, " Ada Lovelace", csvSafe(" Ada Lovelace"))
	require.Equal(t, "   ", csvSafe("   "))
}
