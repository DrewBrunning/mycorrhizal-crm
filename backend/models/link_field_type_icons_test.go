package models

import (
	"encoding/json"
	"os"
	"path/filepath"
	"testing"
)

// TestDefaultLinkFieldTypeIconsAreInTheSharedTable pins #3879's invariant on the
// server side: every seeded default's icon name is one of the 53 icons in the
// shared asset the web and Android generators read (#3885), so a new default
// cannot name an icon neither client can draw.
func TestDefaultLinkFieldTypeIconsAreInTheSharedTable(t *testing.T) {
	data, err := os.ReadFile(filepath.Join("..", "..", "assets", "link-field-type-icons.json"))
	if err != nil {
		t.Fatalf("read shared icon table: %v", err)
	}
	var table struct {
		Fallback string            `json:"fallback"`
		Icons    map[string]string `json:"icons"`
	}
	if err := json.Unmarshal(data, &table); err != nil {
		t.Fatalf("parse assets/link-field-type-icons.json: %v", err)
	}
	if table.Fallback == "" {
		t.Error("assets/link-field-type-icons.json has no fallback")
	}
	if _, ok := table.Icons[table.Fallback]; !ok {
		t.Errorf("fallback %q is not an entry in assets/link-field-type-icons.json", table.Fallback)
	}
	if len(LinkFieldTypeDefaults) == 0 {
		t.Fatal("LinkFieldTypeDefaults is empty")
	}
	for _, def := range LinkFieldTypeDefaults {
		if def.Icon == "" {
			t.Errorf("default link field type %q has no icon", def.Name)
			continue
		}
		path, ok := table.Icons[def.Icon]
		if !ok {
			t.Errorf("default link field type %q uses icon %q, absent from assets/link-field-type-icons.json", def.Name, def.Icon)
		} else if path == "" {
			t.Errorf("icon %q used by default %q has an empty path", def.Icon, def.Name)
		}
	}
}
