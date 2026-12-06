package main

// Check 9 (issue #3106): the accessibility statement stays in step with the
// themes that ship and the picker's own low-contrast wording.
//
// docs/design/theme-standards.md promises that "the accessibility statement"
// states the low-contrast tier's trade-off, and the settings page sends users
// there to learn what each colour theme is for. Both promises rot silently: a
// new theme in assets/themes/ or a reworded lowContrastNote would leave the
// statement describing an app that no longer exists. So the statement must
//
//   - carry each required section heading;
//   - have one table row per shipped theme naming its `id` (as a code span),
//     its label, group and tier, and its colour-vision target when it has one;
//   - quote the English lowContrastNote string verbatim;
//   - state, in its Conformance target section, the WCAG level the project
//     claims (issue #3215), link the conformance report, and agree with the
//     report's Standard row on that level.

import (
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"regexp"
	"sort"
	"strings"
)

const accessibilityStatement = "docs/accessibility.md"

// accessibilityReport is the VPAT-structured conformance report that is the
// evidence for the statement's claim (issue #3208).
const accessibilityReport = "docs/accessibility-vpat-wcag-2.2.md"

// accessibilityClaimedLevel is the WCAG version the project claims at level AA.
// Moving the claim means changing this, the statement and the report together.
const accessibilityClaimedLevel = "2.2"

var (
	// statementLevelRe matches "WCAG 2.2 level AA" (bold markers allowed).
	statementLevelRe = regexp.MustCompile(`WCAG (\d+\.\d+) level AA`)
	// reportStandardRe matches the report's Standard row: "| **Standard** | WCAG 2.2, ...".
	reportStandardRe = regexp.MustCompile(`\*\*Standard\*\*\s*\|\s*WCAG (\d+\.\d+)`)
)

// accessibilityHeadings are the sections issue #3106 requires, in page order.
var accessibilityHeadings = []string{
	"Conformance target",
	"Colour themes",
	"Low contrast",
	"System settings the app follows",
	"Known limitations",
}

// accessibilityRequiredEntries are the per-platform system-setting entries the
// statement must keep (issue #3184): the web and Android contrast behaviours.
var accessibilityRequiredEntries = []string{
	"Increased contrast (web)",
	"Increased contrast (Android)",
}

// shippedTheme is the subset of assets/themes/<id>.json the statement must state.
type shippedTheme struct {
	ID     string `json:"id"`
	Label  string `json:"label"`
	Group  string `json:"group"`
	Tier   string `json:"tier"`
	Vision string `json:"vision"`
}

func checkAccessibilityStatement(root string) []string {
	// #nosec G304 -- root is the repo root from findRepoRoot, the leaf is a constant
	doc, err := os.ReadFile(filepath.Join(root, filepath.FromSlash(accessibilityStatement)))
	if err != nil {
		return []string{fmt.Sprintf("accessibility: %s is missing — theme-standards.md and settings.md promise an accessibility statement (issue #3106)", accessibilityStatement)}
	}
	text := string(doc)
	var findings []string

	headings := map[string]bool{}
	for _, line := range strings.Split(text, "\n") {
		if m := mdHeadingRe.FindStringSubmatch(strings.TrimRight(line, "\r")); m != nil {
			headings[strings.TrimSpace(m[2])] = true
		}
	}
	for _, h := range accessibilityHeadings {
		if !headings[h] {
			findings = append(findings, fmt.Sprintf("accessibility: %s has no %q section heading (issue #3106)", accessibilityStatement, h))
		}
	}

	themes, err := loadShippedThemes(root)
	if err != nil {
		findings = append(findings, "accessibility: "+err.Error())
	}
	rows := tableRows(text)
	for _, th := range themes {
		if row := themeRow(rows, th.ID); row == "" {
			findings = append(findings, fmt.Sprintf("accessibility: %s has no table row for theme `%s` (assets/themes/%s.json) — add one naming its id, label, group and tier (issue #3106)", accessibilityStatement, th.ID, th.ID))
		} else {
			// Each value must come from its own cell: the label "Protanopia"
			// must not also stand in for the vision target "protanopia", and
			// the id span must not stand in for either.
			cells := rowCells(row)
			used := map[int]bool{}
			for i, c := range cells {
				if strings.Contains(c, "`"+th.ID+"`") {
					used[i] = true
					break
				}
			}
			for _, want := range []string{th.Label, th.Group, th.Tier, th.Vision} {
				if want == "" {
					continue
				}
				found := false
				for i, c := range cells {
					if !used[i] && strings.Contains(c, strings.ToLower(want)) {
						used[i], found = true, true
						break
					}
				}
				if !found {
					findings = append(findings, fmt.Sprintf("accessibility: %s row for theme `%s` does not state %q from assets/themes/%s.json in a cell of its own (issue #3106)", accessibilityStatement, th.ID, want, th.ID))
				}
			}
		}
	}

	for _, entry := range accessibilityRequiredEntries {
		if !strings.Contains(text, entry) {
			findings = append(findings, fmt.Sprintf("accessibility: %s has no %q entry (issue #3184)", accessibilityStatement, entry))
		}
	}

	findings = append(findings, checkConformanceLevel(root, text)...)

	note, err := lowContrastNote(root)
	if err != nil {
		findings = append(findings, "accessibility: "+err.Error())
	} else if !strings.Contains(text, note) {
		findings = append(findings, fmt.Sprintf("accessibility: %s does not quote the picker's lowContrastNote verbatim: %q (frontend/src/i18n/locales/en.json; issue #3106)", accessibilityStatement, note))
	}
	return findings
}

// loadShippedThemes reads every assets/themes/*.json except the schema, sorted by id.
func loadShippedThemes(root string) ([]shippedTheme, error) {
	dir := filepath.Join(root, "assets", "themes")
	entries, err := os.ReadDir(dir)
	if err != nil {
		return nil, fmt.Errorf("cannot list shipped themes in assets/themes: %v", err)
	}
	var themes []shippedTheme
	for _, e := range entries {
		name := e.Name()
		if e.IsDir() || !strings.HasSuffix(name, ".json") || strings.HasSuffix(name, ".schema.json") {
			continue
		}
		body, err := os.ReadFile(filepath.Join(dir, name)) // #nosec G304 -- name comes from ReadDir over assets/themes/, never request input
		if err != nil {
			return nil, fmt.Errorf("cannot read assets/themes/%s: %v", name, err) // # pragma: no cover — the entry was listed a moment ago; a racing deletion is not a normal state
		}
		var th shippedTheme
		if err := json.Unmarshal(body, &th); err != nil || th.ID == "" {
			return nil, fmt.Errorf("assets/themes/%s is not a theme with an id: %v", name, err)
		}
		themes = append(themes, th)
	}
	sort.Slice(themes, func(i, j int) bool { return themes[i].ID < themes[j].ID })
	return themes, nil
}

// lowContrastNote returns settings.theme.palette.lowContrastNote from the English catalogue.
func lowContrastNote(root string) (string, error) {
	// #nosec G304 -- root is the repo root from findRepoRoot, the leaf is a constant
	body, err := os.ReadFile(filepath.Join(root, "frontend", "src", "i18n", "locales", "en.json"))
	if err != nil {
		return "", fmt.Errorf("cannot read frontend/src/i18n/locales/en.json: %v", err)
	}
	var cat struct {
		Settings struct {
			Theme struct {
				Palette struct {
					LowContrastNote string `json:"lowContrastNote"`
				} `json:"palette"`
			} `json:"theme"`
		} `json:"settings"`
	}
	if err := json.Unmarshal(body, &cat); err != nil || cat.Settings.Theme.Palette.LowContrastNote == "" {
		return "", fmt.Errorf("frontend/src/i18n/locales/en.json has no settings.theme.palette.lowContrastNote string")
	}
	return cat.Settings.Theme.Palette.LowContrastNote, nil
}

// tableRows returns the Markdown table rows of a page.
func tableRows(text string) []string {
	var rows []string
	for _, line := range strings.Split(text, "\n") {
		if l := strings.TrimSpace(line); strings.HasPrefix(l, "|") {
			rows = append(rows, l)
		}
	}
	return rows
}

// themeRow returns the first table row naming id as a code span, or "".
func themeRow(rows []string, id string) string {
	span := "`" + id + "`"
	for _, r := range rows {
		if strings.Contains(r, span) {
			return r
		}
	}
	return ""
}

// rowCells splits a Markdown table row into its trimmed, lower-cased cells.
func rowCells(row string) []string {
	parts := strings.Split(strings.Trim(row, "|"), "|")
	cells := make([]string, len(parts))
	for i, p := range parts {
		cells[i] = strings.ToLower(strings.TrimSpace(p))
	}
	return cells
}

// checkConformanceLevel verifies the statement's claimed WCAG level, its link to
// the conformance report, and that the report evaluates the same level.
func checkConformanceLevel(root, text string) []string {
	var findings []string
	section := headingSection(text, "Conformance target")
	level := ""
	if m := statementLevelRe.FindStringSubmatch(strings.ReplaceAll(section, "**", "")); m != nil {
		level = m[1]
	}
	switch {
	case level == "":
		findings = append(findings, fmt.Sprintf("accessibility: the Conformance target in %s names no WCAG level (expected \"WCAG %s level AA\", issue #3215)", accessibilityStatement, accessibilityClaimedLevel))
	case level != accessibilityClaimedLevel:
		findings = append(findings, fmt.Sprintf("accessibility: %s states WCAG %s level AA, expected WCAG %s (issue #3215; the report %s is the evidence)", accessibilityStatement, level, accessibilityClaimedLevel, accessibilityReport))
	}
	if !strings.Contains(text, filepath.Base(strings.TrimSuffix(accessibilityReport, ".md"))+".html") {
		findings = append(findings, fmt.Sprintf("accessibility: %s does not link the conformance report %s (issue #3215)", accessibilityStatement, accessibilityReport))
	}

	// #nosec G304 -- root is the repo root from findRepoRoot, the leaf is a constant
	report, err := os.ReadFile(filepath.Join(root, filepath.FromSlash(accessibilityReport)))
	if err != nil {
		return append(findings, fmt.Sprintf("accessibility: %s is missing — the statement's claim needs its evidence (issue #3215)", accessibilityReport))
	}
	m := reportStandardRe.FindStringSubmatch(string(report))
	if m == nil {
		return append(findings, fmt.Sprintf("accessibility: %s has no Standard row naming a WCAG level (issue #3215)", accessibilityReport))
	}
	if level != "" && m[1] != level {
		findings = append(findings, fmt.Sprintf("accessibility: the report states WCAG %s but the statement states WCAG %s (issue #3215)", m[1], level))
	}
	return findings
}

// headingSection returns the text under the heading titled title, up to the next heading.
func headingSection(text, title string) string {
	var out []string
	in := false
	for _, line := range strings.Split(text, "\n") {
		if m := mdHeadingRe.FindStringSubmatch(strings.TrimRight(line, "\r")); m != nil {
			if in {
				break
			}
			in = strings.TrimSpace(m[2]) == title
			continue
		}
		if in {
			out = append(out, line)
		}
	}
	return strings.Join(out, "\n")
}
