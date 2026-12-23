package main

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
)

// writeSettingsPathsFixture adds the minimum user-doc content that
// checkSettingsPaths requires to the shared docscheck fixture tree.
func writeSettingsPathsFixture(t *testing.T, root string) {
	t.Helper()
	appendDoc := func(rel, content string) {
		p := filepath.Join(root, filepath.FromSlash(rel))
		existing, err := os.ReadFile(p) // #nosec G304 -- fixed fixture paths under t.TempDir()
		if err != nil && !os.IsNotExist(err) {
			t.Fatal(err)
		}
		body := string(existing)
		if body == "" && strings.HasPrefix(rel, "docs/") {
			body = "---\ntitle: x\n---\n\n"
		}
		if err := os.MkdirAll(filepath.Dir(p), 0o755); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(p, []byte(body+content+"\n"), 0o644); err != nil {
			t.Fatal(err)
		}
	}

	appendDoc("README.md", "Settings → Tracking & notifications")
	appendDoc("docs/api-reference.md", "Settings → Account")
	appendDoc("docs/carddav.md", "Settings → Account\nSettings → Integrations")
	appendDoc("docs/deployment.md", "Settings → Account\nSettings → Administration\nSettings → Integrations")
	appendDoc("docs/integration-ownership.md", strings.Join([]string{
		"| CardDAV | Sync failure / terminal alert in Settings → Integrations |",
		"| CalDAV | Sync failure / terminal alert in Settings → Integrations |",
		"per subscription (URL, username, password) in Settings → Integrations.",
		"Settings → Integrations, on the subscription (status",
		"Settings → Integrations, on the calendar subscription",
		"Settings → Administration",
		"Settings → Tracking & notifications",
		"**Settings → Integrations** for CardDAV/CalDAV subscriptions",
	}, "\n"))
	appendDoc("docs/mcp.md", "Settings → Account\nSettings → Privacy & security")
	appendDoc("docs/notifications.md", "Settings → Tracking & notifications")
	appendDoc("docs/settings.md", strings.Join([]string{
		"Settings → Account → Passkeys",
		"Settings → Account → Two-factor authentication",
		"Settings → Integrations",
		"Settings → Privacy & security",
		"Settings → Tracking & notifications",
	}, "\n"))
	appendDoc("docs/operations/observability.md", "Settings → Integrations")
}

// TestUserDocsSettingsPaths is the repository gate for TC8 (ADR 0050 §6): the
// same check runs in the docscheck command so a docs-only PR exercises it too.
func TestUserDocsSettingsPaths(t *testing.T) {
	root, err := findRepoRoot()
	if err != nil {
		t.Fatal(err)
	}
	if findings := checkSettingsPaths(root); len(findings) > 0 {
		t.Fatalf("user docs settings paths:\n%s", strings.Join(findings, "\n"))
	}
}

func TestSettingsPathsDetectsOldPath(t *testing.T) {
	root := fixtureTree(t)
	write(t, root, "docs/extra.md", "---\ntitle: x\n---\n\nSettings → Notifications\n")
	if got := strings.Join(checkSettingsPaths(root), "\n"); !strings.Contains(got, "is not a web path any more") {
		t.Fatalf("findings %q do not reject the old Settings path", got)
	}
}

func TestSettingsPathsDetectsMissingNewPath(t *testing.T) {
	root := fixtureTree(t)
	write(t, root, "docs/mcp.md", "---\ntitle: x\n---\n\n")
	if got := strings.Join(checkSettingsPaths(root), "\n"); !strings.Contains(got, `docs/mcp.md does not mention "Settings → Account"`) {
		t.Fatalf("findings %q do not report the missing Settings path", got)
	}
}

func TestSettingsPathsDetectsWrongSubscriptionDirection(t *testing.T) {
	root := fixtureTree(t)
	p := filepath.Join(root, "docs/integration-ownership.md")
	body, err := os.ReadFile(p) // #nosec G304 -- fixture path under t.TempDir()
	if err != nil {
		t.Fatal(err)
	}
	broken := strings.ReplaceAll(string(body), "terminal alert in Settings → Integrations", "terminal alert in Data")
	if err := os.WriteFile(p, []byte(broken), 0o644); err != nil {
		t.Fatal(err)
	}
	if got := strings.Join(checkSettingsPaths(root), "\n"); !strings.Contains(got, "CardDAV/CalDAV sync failures must name Settings → Integrations") {
		t.Fatalf("findings %q do not report the subscription direction", got)
	}
}

func TestSettingsPathsDetectsMissingRequiredDoc(t *testing.T) {
	root := fixtureTree(t)
	if err := os.Remove(filepath.Join(root, "README.md")); err != nil {
		t.Fatal(err)
	}
	if got := strings.Join(checkSettingsPaths(root), "\n"); !strings.Contains(got, "README.md: missing from the user-doc settings-path check") {
		t.Fatalf("findings %q do not report the missing README", got)
	}
}

func TestSettingsPathsSkipsGeneratedChangelog(t *testing.T) {
	root := fixtureTree(t)
	write(t, root, "docs/changelog.md", "Settings → Notifications\n")
	if findings := checkSettingsPaths(root); len(findings) > 0 {
		t.Fatalf("generated docs/changelog.md must be skipped, got %q", findings)
	}
}
