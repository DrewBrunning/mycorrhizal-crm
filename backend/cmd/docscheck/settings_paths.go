package main

import (
	"fmt"
	"os"
	"path/filepath"
	"regexp"
	"sort"
	"strings"
)

// ADR 0050 §6: web Settings is a hub of groups, so a user doc that sends the
// reader to "Settings → Passkeys" names a page that no longer exists; the path
// is "Settings → Account → Passkeys". This check lives in docscheck, not only
// in a Go test, because docs-only PRs never run the backend test job.

// oldSettingsPathRe rejects a card, or a page that left Settings, named
// directly under Settings without its group.
var oldSettingsPathRe = regexp.MustCompile(
	`Settings *(→|>) *(API|App passwords|Passkeys|Two-factor|Notifications|Birthday|Feeds|Webhooks|GeoPulse|CardDAV|Data|Export|Admin\b|System events|Assistant)`)

// androidSettingsPaths are the hits that describe the Android app, which the
// issue leaves alone. Each entry is a file and the text around the hit, so a
// web path added to the same file is still reported.
var androidSettingsPaths = []struct{ file, text string }{
	{"docs/android-app.md", "(Settings > Two-factor authentication)"},
	{"docs/deployment.md", "Settings → System events on Android"},
	{"docs/integration-ownership.md", "Android: Settings → System events"},
	{"docs/operations/observability.md", "`/system-events` (web) and Settings → System events"},
	{"docs/security/data-retention-lifecycle.md", "(Settings → Data → \"Restore from bundle\", offered only on an empty `Local` profile)"},
	{"docs/settings.md", "The Android app has the same flow (Settings → GeoPulse,"},
}

func withoutAndroidSettingsPaths(file, line string) string {
	for _, a := range androidSettingsPaths {
		if a.file == file {
			line = strings.ReplaceAll(line, a.text, "")
		}
	}
	return line
}

// newSettingsPaths are the Settings-group directions the user docs must keep
// after the IA move.
var newSettingsPaths = []struct{ file, path string }{
	{"README.md", "Tracking & notifications"},
	{"docs/api-reference.md", "Account"},
	{"docs/carddav.md", "Account"},
	{"docs/carddav.md", "Integrations"},
	{"docs/deployment.md", "Account"},
	{"docs/deployment.md", "Administration"},
	{"docs/deployment.md", "Integrations"},
	{"docs/integration-ownership.md", "Administration"},
	{"docs/integration-ownership.md", "Integrations"},
	{"docs/integration-ownership.md", "Tracking & notifications"},
	{"docs/mcp.md", "Account"},
	{"docs/mcp.md", "Privacy & security"},
	{"docs/notifications.md", "Tracking & notifications"},
	// The page already names Settings → Account for Android, so ask for the cards.
	{"docs/settings.md", "Account → Passkeys"},
	{"docs/settings.md", "Account → Two-factor authentication"},
	{"docs/settings.md", "Integrations"},
	{"docs/settings.md", "Privacy & security"},
	{"docs/settings.md", "Tracking & notifications"},
}

// subscriptionDirections pin the CardDAV/CalDAV subscription directions to
// Settings → Integrations: Data no longer renders the subscription cards, so
// sending a stopped sync there points the reader at a page with no
// subscriptions on it.
var subscriptionDirections = []string{
	"per subscription (URL, username, password) in Settings → Integrations.",
	"Settings → Integrations, on the subscription (status",
	"Settings → Integrations, on the calendar subscription",
	"Settings → Integrations** for CardDAV/CalDAV subscriptions",
}

// readUserDocsAt returns README.md and every docs page, keyed by repo-relative
// path, excluding the generated docs/changelog.md page. Missing files are
// absent from the map; callers report the required ones they need.
func readUserDocsAt(root string) map[string]string {
	docs := map[string]string{}
	read := func(rel string) {
		body, err := os.ReadFile(filepath.Join(root, filepath.FromSlash(rel))) // #nosec G304 -- rel is a fixed or walked doc path, never request input
		if err == nil {
			docs[rel] = string(body)
		}
	}
	read("README.md")
	for _, rel := range listMarkdown(filepath.Join(root, "docs")) {
		rel = "docs/" + filepath.ToSlash(rel)
		if rel == "docs/changelog.md" {
			continue
		}
		read(rel)
	}
	return docs
}

func checkSettingsPaths(root string) []string {
	docs := readUserDocsAt(root)
	var findings []string

	for _, required := range []string{"README.md", "docs/settings.md", "docs/operations/observability.md"} {
		if _, ok := docs[required]; !ok {
			findings = append(findings, fmt.Sprintf("%s: missing from the user-doc settings-path check", required))
		}
	}

	files := make([]string, 0, len(docs))
	for file := range docs {
		files = append(files, file)
	}
	sort.Strings(files)
	for _, file := range files {
		for i, line := range strings.Split(docs[file], "\n") {
			for _, hit := range oldSettingsPathRe.FindAllString(withoutAndroidSettingsPaths(file, line), -1) {
				findings = append(findings, fmt.Sprintf("%s:%d: %q is not a web path any more; name its settings group (ADR 0050 §6)", file, i+1, hit))
			}
		}
	}

	for _, tc := range newSettingsPaths {
		if want := "Settings → " + tc.path; !strings.Contains(docs[tc.file], want) {
			findings = append(findings, fmt.Sprintf("%s does not mention %q", tc.file, want))
		}
	}

	body := strings.Join(strings.Fields(docs["docs/integration-ownership.md"]), " ")
	if got := strings.Count(body, "terminal alert in Settings → Integrations"); got < 2 {
		findings = append(findings, fmt.Sprintf("docs/integration-ownership.md: CardDAV/CalDAV sync failures must name Settings → Integrations in both table rows (got %d)", got))
	}
	for _, want := range subscriptionDirections {
		if !strings.Contains(body, want) {
			findings = append(findings, fmt.Sprintf("docs/integration-ownership.md: subscription directions must name Settings → Integrations at %q", want))
		}
	}
	return findings
}
