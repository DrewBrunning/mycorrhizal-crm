package main

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
)

const fixtureLowContrastNote = "Low contrast knowingly falls below WCAG AA."

// writeAccessibilityFixture gives the fixture tree two shipped themes, an
// English catalogue, and a statement that satisfies check 9.
func writeAccessibilityFixture(t *testing.T, root string) {
	t.Helper()
	write(t, root, "assets/themes/theme.schema.json", `{"title":"schema, not a theme"}`)
	write(t, root, "assets/themes/mycorrhizal.json", `{"id":"mycorrhizal","label":"Mycorrhizal","group":"everyday","tier":"standard"}`)
	write(t, root, "assets/themes/protanopia.json", `{"id":"protanopia","label":"Protanopia","group":"accessibility","tier":"standard","vision":"protanopia"}`)
	write(t, root, "frontend/src/i18n/locales/en.json", `{"settings":{"theme":{"palette":{"lowContrastNote":"`+fixtureLowContrastNote+`"}}}}`)
	write(t, root, "docs/accessibility.md", "---\ntitle: Accessibility\n---\n\n# Accessibility\n\n"+
		"## Conformance target\n\nThe web app targets **WCAG 2.2 level AA**. See the [report](accessibility-vpat-wcag-2.2.html).\n\n"+
		"## Colour themes\n\n| Theme | Id | Group | Tier | Colour vision |\n|---|---|---|---|---|\n"+
		"| Mycorrhizal | `mycorrhizal` | Everyday | standard | — |\n"+
		"| Protanopia | `protanopia` | Accessibility | standard | protanopia |\n\n"+
		"## Low contrast\n\n> "+fixtureLowContrastNote+"\n\n"+
		"## System settings the app follows\n\n- **Increased contrast (web).** A.\n- **Increased contrast (Android).** B.\n\n"+
		"## Known limitations\n\nIssues.\n")
	write(t, root, "docs/accessibility-vpat-wcag-2.2.md", "---\ntitle: Report\nparent: Using\nnav_order: 2\n---\n\n# Report\n\n| | |\n|---|---|\n| **Standard** | WCAG 2.2, levels A and AA. |\n")
}

func replaceIn(t *testing.T, root, rel, old, new string) {
	t.Helper()
	p := filepath.Join(root, filepath.FromSlash(rel))
	b, err := os.ReadFile(p)
	if err != nil {
		t.Fatal(err)
	}
	if !strings.Contains(string(b), old) {
		t.Fatalf("%s does not contain %q", rel, old)
	}
	write(t, root, rel, strings.Replace(string(b), old, new, 1))
}

func TestAccessibilityStatementPassesOnFixture(t *testing.T) {
	root := fixtureTree(t)
	if got := checkAccessibilityStatement(root); len(got) != 0 {
		t.Fatalf("expected no findings, got %q", got)
	}
}

func TestAccessibilityStatementFindings(t *testing.T) {
	cases := []struct {
		name  string
		breaK func(t *testing.T, root string)
		match string
	}{
		{"page missing", func(t *testing.T, root string) {
			os.Remove(filepath.Join(root, "docs", "accessibility.md"))
		}, "docs/accessibility.md is missing"},
		{"section heading missing", func(t *testing.T, root string) {
			replaceIn(t, root, "docs/accessibility.md", "## Known limitations", "## Limits")
		}, `no "Known limitations" section heading`},
		{"new theme without a row", func(t *testing.T, root string) {
			write(t, root, "assets/themes/tritanopia.json", `{"id":"tritanopia","label":"Tritanopia","group":"accessibility","tier":"standard","vision":"tritanopia"}`)
		}, "no table row for theme `tritanopia`"},
		{"row omits the vision target", func(t *testing.T, root string) {
			replaceIn(t, root, "docs/accessibility.md", "| standard | protanopia |", "| standard | red-blind |")
		}, "row for theme `protanopia` does not state \"protanopia\""},
		{"row omits the label", func(t *testing.T, root string) {
			replaceIn(t, root, "docs/accessibility.md", "| Mycorrhizal | `mycorrhizal`", "| Default | `mycorrhizal`")
		}, "row for theme `mycorrhizal` does not state \"Mycorrhizal\""},
		{"theme id only in prose, not a table", func(t *testing.T, root string) {
			replaceIn(t, root, "docs/accessibility.md", "| Mycorrhizal | `mycorrhizal` | Everyday | standard | — |\n", "")
			replaceIn(t, root, "docs/accessibility.md", "The web app targets **WCAG 2.2 level AA**.", "`mycorrhizal` Mycorrhizal everyday standard")
		}, "no table row for theme `mycorrhizal`"},
		{"android contrast entry missing", func(t *testing.T, root string) {
			replaceIn(t, root, "docs/accessibility.md", "Increased contrast (Android)", "Contrast")
		}, `no "Increased contrast (Android)" entry`},
		{"web contrast entry missing", func(t *testing.T, root string) {
			replaceIn(t, root, "docs/accessibility.md", "Increased contrast (web)", "Contrast")
		}, `no "Increased contrast (web)" entry`},
		{"statement still claims 2.1", func(t *testing.T, root string) {
			replaceIn(t, root, "docs/accessibility.md", "WCAG 2.2 level AA", "WCAG 2.1 level AA")
		}, "states WCAG 2.1 level AA, expected WCAG 2.2"},
		{"statement names no level", func(t *testing.T, root string) {
			replaceIn(t, root, "docs/accessibility.md", "**WCAG 2.2 level AA**", "AA")
		}, "names no WCAG level"},
		{"vpat evaluates a different level", func(t *testing.T, root string) {
			replaceIn(t, root, "docs/accessibility-vpat-wcag-2.2.md", "WCAG 2.2,", "WCAG 2.1,")
		}, "report states WCAG 2.1 but the statement states WCAG 2.2"},
		{"vpat names no standard", func(t *testing.T, root string) {
			replaceIn(t, root, "docs/accessibility-vpat-wcag-2.2.md", "**Standard**", "**Norm**")
		}, "has no Standard row naming a WCAG level"},
		{"vpat missing", func(t *testing.T, root string) {
			os.Remove(filepath.Join(root, "docs", "accessibility-vpat-wcag-2.2.md"))
		}, "docs/accessibility-vpat-wcag-2.2.md is missing"},
		{"statement does not link the vpat", func(t *testing.T, root string) {
			replaceIn(t, root, "docs/accessibility.md", "accessibility-vpat-wcag-2.2.html", "elsewhere.html")
		}, "does not link the conformance report"},
		{"note reworded in the catalogue", func(t *testing.T, root string) {
			replaceIn(t, root, "frontend/src/i18n/locales/en.json", "knowingly", "deliberately")
		}, "does not quote the picker's lowContrastNote verbatim"},
		{"note key removed", func(t *testing.T, root string) {
			write(t, root, "frontend/src/i18n/locales/en.json", `{"settings":{}}`)
		}, "has no settings.theme.palette.lowContrastNote"},
		{"catalogue missing", func(t *testing.T, root string) {
			os.Remove(filepath.Join(root, "frontend", "src", "i18n", "locales", "en.json"))
		}, "cannot read frontend/src/i18n/locales/en.json"},
		{"theme file without an id", func(t *testing.T, root string) {
			write(t, root, "assets/themes/broken.json", `{"label":"Broken"}`)
		}, "assets/themes/broken.json is not a theme with an id"},
		{"themes directory missing", func(t *testing.T, root string) {
			os.RemoveAll(filepath.Join(root, "assets", "themes"))
		}, "cannot list shipped themes"},
	}
	for _, c := range cases {
		t.Run(c.name, func(t *testing.T) {
			root := fixtureTree(t)
			c.breaK(t, root)
			got := strings.Join(checkAccessibilityStatement(root), "\n")
			if !strings.Contains(got, c.match) {
				t.Fatalf("findings %q do not mention %q", got, c.match)
			}
		})
	}
}

// TestAccessibilityStatementIgnoresSubdirectories keeps a nested folder under
// assets/themes from being read as a theme.
func TestAccessibilityStatementIgnoresSubdirectories(t *testing.T) {
	root := fixtureTree(t)
	if err := os.MkdirAll(filepath.Join(root, "assets", "themes", "nested.json"), 0o755); err != nil {
		t.Fatal(err)
	}
	if got := checkAccessibilityStatement(root); len(got) != 0 {
		t.Fatalf("expected no findings, got %q", got)
	}
}
