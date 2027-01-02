package releaserecords

import (
	"os"
	"path/filepath"
	"strings"
	"testing"

	"mycorrhizal/internal/gittest"
	"mycorrhizal/internal/schemafixture"
)

func TestMain(m *testing.M) { os.Exit(gittest.Main(m)) }

const (
	asvsHead = "## 10. Changelog\n\n| Pass | Date | Commit | Claim | Notes |\n|---|---|---|---|---|\n"
	row100   = "| 1.0 | 2026-01-01 | (see PR) | L2 | **v1.0.0 review** of the baseline. |\n"
	row101   = "| 1.1 | 2026-02-01 | (see PR) | L2 | **v1.0.1 patch review** over v1.0.0. |\n"
	// A restored row may be renumbered and annotated, as the v1.8.3 row was.
	row101restored = "| 1.7 | 2026-02-01 | (see PR) | L2 | **v1.0.1 patch review** (row 1.1 on the release branch) over v1.0.0. |\n"

	ledgerHead = "| Release | Date | Surface | Coverage |\n|---|---|---|---|\n"
	ledger100  = "| v1.0.0 | 2026-01-01 | route | baseline |\n"
	ledger101  = "| v1.0.1 | 2026-02-01 | auth-path | patch |\n"

	fragment = "- **Fix a thing** ([#5](https://example.test/issues/5)): it works.\n"

	changelog100 = "# Changelog\n\n## [Unreleased]\n\n## [1.0.0] - 2026-01-01\n\n- **First**: yes.\n"
	changelog101 = "# Changelog\n\n## [Unreleased]\n\n## [1.0.1] - 2026-02-01\n\n### Fixed\n\n" + fragment +
		"\n## [1.0.0] - 2026-01-01\n\n- **First**: yes.\n"
)

var both = []schemafixture.Release{{Tag: "v1.0.0", Version: 1}, {Tag: "v1.0.1", Version: 1}}

type repo struct {
	t   *testing.T
	dir string
}

func (r repo) git(args ...string) { gittest.Run(r.t, r.dir, args...) }

func (r repo) write(path, body string) {
	r.t.Helper()
	full := filepath.Join(r.dir, path)
	if err := os.MkdirAll(filepath.Dir(full), 0o750); err != nil {
		r.t.Fatal(err)
	}
	if err := os.WriteFile(full, []byte(body), 0o600); err != nil {
		r.t.Fatal(err)
	}
}

func (r repo) commit(msg string) {
	r.git("add", "-A")
	r.git("commit", "-q", "-m", msg)
}

// newRepo builds main with a released v1.0.0 and one pending fragment, then
// releases v1.0.1 from release/v1.0.1 and returns to main, which has moved on.
func newRepo(t *testing.T) repo {
	t.Helper()
	r := repo{t, t.TempDir()}
	r.git("init", "-q", "-b", "main")
	r.git("config", "user.name", "Test")
	r.git("config", "user.email", "test@example.com")
	r.write(releasesFile, "package schemafixture\n")
	r.write(changelogFile, changelog100)
	r.write(asvsFile, asvsHead+row100)
	r.write(ledgerFile, ledgerHead+ledger100)
	r.write(dumpDir+"v1.0.0.sql", "-- 1.0.0\n")
	r.commit("v1.0.0")
	r.git("tag", "v1.0.0")
	r.write("changelog.d/fixed-5.md", fragment)
	r.commit("fix")

	r.git("checkout", "-q", "-b", "release/v1.0.1")
	if err := os.Remove(filepath.Join(r.dir, "changelog.d/fixed-5.md")); err != nil {
		t.Fatal(err)
	}
	r.write(changelogFile, changelog101)
	r.write(asvsFile, asvsHead+row100+row101)
	r.write(ledgerFile, ledgerHead+ledger101+ledger100)
	r.write(dumpDir+"v1.0.1.sql", "-- 1.0.1\n")
	r.commit("v1.0.1")
	r.git("tag", "v1.0.1")

	r.git("checkout", "-q", "main")
	r.write("other.txt", "main moved on\n")
	r.commit("more work")
	return r
}

// restore brings every v1.0.1 record back to main.
func (r repo) restore() {
	r.t.Helper()
	if err := os.Remove(filepath.Join(r.dir, "changelog.d/fixed-5.md")); err != nil {
		r.t.Fatal(err)
	}
	r.write(changelogFile, changelog101)
	r.write(asvsFile, asvsHead+row100+row101restored)
	r.write(ledgerFile, ledgerHead+ledger101+ledger100)
	r.write(dumpDir+"v1.0.1.sql", "-- 1.0.1\n")
}

func check(t *testing.T, r repo, supported []schemafixture.Release) []string {
	t.Helper()
	findings, err := Check(t.Context(), r.dir, supported)
	if err != nil {
		t.Fatal(err)
	}
	return findings
}

func assertOne(t *testing.T, findings []string, wants ...string) {
	t.Helper()
	if len(findings) != 1 {
		t.Fatalf("want exactly one finding, got %d: %v", len(findings), findings)
	}
	for _, w := range wants {
		if !strings.Contains(findings[0], w) {
			t.Errorf("finding %q does not mention %q", findings[0], w)
		}
	}
}

func TestPatchReleaseWithoutRecordsOnMainFails(t *testing.T) {
	r := newRepo(t)
	got := strings.Join(check(t, r, both[:1]), "\n")
	for _, want := range []string{
		"v1.0.1: SupportedReleases", dumpDir + "v1.0.1.sql", "## [1.0.1]",
		"changelog.d/fixed-5.md", "v1.0.1 patch review", "| v1.0.1 |",
	} {
		if !strings.Contains(got, want) {
			t.Errorf("findings do not mention %q:\n%s", want, got)
		}
	}
	if strings.Contains(got, "v1.0.0:") {
		t.Errorf("v1.0.0 has its records, got:\n%s", got)
	}
}

func TestRestoredRecordsPass(t *testing.T) {
	r := newRepo(t)
	r.restore()
	if got := check(t, r, both); len(got) != 0 {
		t.Fatalf("want no findings, got %v", got)
	}
}

func TestEachMissingRecordIsReportedAlone(t *testing.T) {
	cases := map[string]struct {
		break_ func(repo)
		want   string
	}{
		"changelog section": {func(r repo) { r.write(changelogFile, changelog100) }, "## [1.0.1]"},
		"asvs row":          {func(r repo) { r.write(asvsFile, asvsHead+row100) }, "v1.0.1 patch review"},
		"ledger row":        {func(r repo) { r.write(ledgerFile, ledgerHead+ledger100) }, "| v1.0.1 |"},
		"shipped fragment":  {func(r repo) { r.write("changelog.d/fixed-5.md", fragment) }, "changelog.d/fixed-5.md"},
		"different dump":    {func(r repo) { r.write(dumpDir+"v1.0.1.sql", "-- other\n") }, "differs"},
	}
	for name, tc := range cases {
		t.Run(name, func(t *testing.T) {
			r := newRepo(t)
			r.restore()
			tc.break_(r)
			assertOne(t, check(t, r, both), "v1.0.1", tc.want)
		})
	}
}

// A later change for the same issue may reuse the fragment filename.
func TestReusedFragmentNameWithNewTextPasses(t *testing.T) {
	r := newRepo(t)
	r.restore()
	r.write("changelog.d/fixed-5.md", "- **Fix a follow-up** ([#5](https://example.test/issues/5)): also works.\n")
	if got := check(t, r, both); len(got) != 0 {
		t.Fatalf("want no findings, got %v", got)
	}
}

// RC tags, pre-floor tags and tags from the upstream project this repo was
// forked from (no schemafixture registry in their tree) carry no records.
func TestTagsWithoutRecordsAreIgnored(t *testing.T) {
	r := newRepo(t)
	r.restore()
	r.commit("restore")
	r.git("tag", "v1.1.0-rc.1")
	r.git("tag", "v0.9.0")
	r.git("checkout", "-q", "--orphan", "upstream")
	r.git("rm", "-rqf", ".")
	r.write("README.md", "another project\n")
	r.commit("upstream")
	r.git("tag", "v1.5.9")
	r.git("checkout", "-q", "main")
	if got := check(t, r, both); len(got) != 0 {
		t.Fatalf("want no findings, got %v", got)
	}
}

// A checkout with no release tags cannot prove anything, so it must not pass.
func TestNoReleaseTagsIsAnError(t *testing.T) {
	r := newRepo(t)
	r.git("tag", "-d", "v1.0.0", "v1.0.1")
	if _, err := Check(t.Context(), r.dir, both); err == nil {
		t.Fatal("want an error when there are no release tags")
	}
}

func TestNotARepositoryIsAnError(t *testing.T) {
	if _, err := Check(t.Context(), t.TempDir(), both); err == nil {
		t.Fatal("want an error outside a git repository")
	}
}

// A record that exists but cannot be read must not pass as checked.
func TestUnreadableRecordIsAnError(t *testing.T) {
	for _, path := range []string{changelogFile, asvsFile, ledgerFile, dumpDir + "v1.0.1.sql", "changelog.d/fixed-5.md"} {
		t.Run(path, func(t *testing.T) {
			r := newRepo(t)
			r.restore()
			full := filepath.Join(r.dir, path)
			if err := os.RemoveAll(full); err != nil {
				t.Fatal(err)
			}
			if err := os.MkdirAll(full, 0o750); err != nil {
				t.Fatal(err)
			}
			if _, err := Check(t.Context(), r.dir, both); err == nil {
				t.Fatal("want an error")
			}
		})
	}
}

// A tag that shares no history with HEAD cannot be compared.
func TestUnrelatedReleaseTagIsAnError(t *testing.T) {
	r := newRepo(t)
	r.git("checkout", "-q", "--orphan", "elsewhere")
	r.commit("unrelated")
	r.git("tag", "v1.2.0")
	r.git("checkout", "-q", "main")
	if _, err := Check(t.Context(), r.dir, both); err == nil || !strings.Contains(err.Error(), "v1.2.0") {
		t.Fatalf("want an error naming v1.2.0, got %v", err)
	}
}
