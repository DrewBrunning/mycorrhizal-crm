package main

import (
	"fmt"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"testing"
)

// Issue #3893 TC8 (ADR 0050 §6): web Settings is a hub of groups, so a user doc
// that sends the reader to "Settings → Passkeys" names a page that no longer
// exists; the path is "Settings → Account → Passkeys".

// oldSettingsPathRe is the issue's `git grep` pattern: a card, or a page that
// left Settings, named directly under Settings without its group.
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

// readUserDocs returns README.md and every docs page, keyed by
// repo-relative path. docs/changelog.md is generated for the site and its
// entries describe past releases.
func readUserDocs(t *testing.T) map[string]string {
	t.Helper()
	root, err := findRepoRoot()
	if err != nil {
		t.Fatal(err)
	}
	files := []string{"README.md"}
	for _, rel := range listMarkdown(filepath.Join(root, "docs")) {
		files = append(files, "docs/"+filepath.ToSlash(rel))
	}
	docs := map[string]string{}
	for _, rel := range files {
		if rel == "docs/changelog.md" {
			continue
		}
		body, err := os.ReadFile(filepath.Join(root, filepath.FromSlash(rel)))
		if err != nil {
			t.Fatal(err)
		}
		docs[rel] = string(body)
	}
	return docs
}

func TestUserDocsNameNoOldSettingsPath(t *testing.T) {
	docs := readUserDocs(t)
	for _, want := range []string{"README.md", "docs/settings.md", "docs/operations/observability.md"} {
		if docs[want] == "" {
			t.Fatalf("%s was not scanned", want)
		}
	}
	for file, body := range docs {
		for i, line := range strings.Split(body, "\n") {
			for _, hit := range oldSettingsPathRe.FindAllString(withoutAndroidSettingsPaths(file, line), -1) {
				t.Errorf("%s:%d: %q is not a web path any more; name its settings group (ADR 0050 §6)", file, i+1, hit)
			}
		}
	}
}

// TestUserDocsNameTheNewSettingsPaths stops the test above from being satisfied
// by deleting the directions instead of correcting them.
func TestUserDocsNameTheNewSettingsPaths(t *testing.T) {
	docs := readUserDocs(t)
	for _, tc := range []struct{ file, path string }{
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
	} {
		t.Run(fmt.Sprintf("%s names %s", tc.file, tc.path), func(t *testing.T) {
			if want := "Settings → " + tc.path; !strings.Contains(docs[tc.file], want) {
				t.Errorf("%s does not mention %q", tc.file, want)
			}
		})
	}
}
