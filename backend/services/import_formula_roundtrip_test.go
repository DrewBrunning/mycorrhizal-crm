package services

// Issue #3473: the CSV export neutralizes a formula-leading cell with an
// apostrophe; a same-instance re-import must invert exactly that marker or a
// `+44 ...` phone number or `--MM-DD` birthday comes back corrupted. The
// shared vector file carries the export transform; inverting every expected
// output must reproduce the original input.

import (
	"encoding/json"
	"os"
	"path/filepath"
	"testing"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

func TestUnneutralizeCSVFormulaInvertsSharedVectors(t *testing.T) {
	path := filepath.Join("..", "..", "shared", "csv-formula-vectors.json")
	raw, err := os.ReadFile(path)
	require.NoError(t, err)
	var file struct {
		Vectors []struct {
			Name   string `json:"name"`
			Input  string `json:"input"`
			Output string `json:"output"`
		} `json:"vectors"`
	}
	require.NoError(t, json.Unmarshal(raw, &file))
	require.NotEmpty(t, file.Vectors)

	for _, v := range file.Vectors {
		t.Run(v.Name, func(t *testing.T) {
			assert.Equal(t, v.Input, unneutralizeCSVFormula(v.Output),
				"the import must invert the export marker for %q", v.Input)
		})
	}
}

func TestUnneutralizeCSVFormulaLeavesOrdinaryApostrophes(t *testing.T) {
	assert.Equal(t, "'Ada Lovelace", unneutralizeCSVFormula("'Ada Lovelace"))
	assert.Equal(t, "'", unneutralizeCSVFormula("'"))
	assert.Equal(t, "O'Brien", unneutralizeCSVFormula("O'Brien"))
}
