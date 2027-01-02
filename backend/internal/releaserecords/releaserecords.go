// Package releaserecords checks that a tree holds the records of every release
// that has been tagged.
//
// A patch release is cut from a release/vX.Y.Z branch, so the records it
// writes there (CHANGELOG.md section, removed changelog.d/ fragments, schema
// dump and SupportedReleases entry, ASVS and adversarial-delta rows) reach
// main only if somebody brings them back. v1.8.3, v1.9.2 and v1.9.3 never were
// (issues #4589, #4608). The tag is the source of truth: whatever the
// tagged tree recorded, the checked tree must record too.
//
// It is meant for main only. A release branch legitimately lacks the records
// of releases cut after it forked.
package releaserecords

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"io/fs"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"slices"
	"strconv"
	"strings"

	"mycorrhizal/internal/schemafixture"
)

const (
	changelogFile = "CHANGELOG.md"
	releasesFile  = "backend/internal/schemafixture/releases.go"
	dumpDir       = "backend/database/testdata/schemas/"
	asvsFile      = "docs/security/asvs-l2-verification-report.md"
	ledgerFile    = "docs/security/adversarial-deltas.md"
	fragmentDir   = "changelog.d"
)

var (
	finalTagRe = regexp.MustCompile(`^v([0-9]+)\.([0-9]+)\.([0-9]+)$`)
	// A report section 10 row: | pass | date | commit | claim | description |
	asvsRowRe = regexp.MustCompile(`^\|\s*[0-9]+\.[0-9]+\s*\|\s*([0-9]{4}-[0-9]{2}-[0-9]{2})\s*\|[^|]*\|[^|]*\|\s*(.*)$`)
	boldRe    = regexp.MustCompile(`^\*\*[^*]+\*\*`)
)

// Check compares the tree at root with every final release tag at or above the
// upgrade floor and returns one finding per missing record. supported is the
// tree's schemafixture.SupportedReleases. An error means the check could not
// run, including a checkout that holds no release tags.
func Check(ctx context.Context, root string, supported []schemafixture.Release) ([]string, error) {
	c := &checker{ctx: ctx, root: root, supported: map[string]bool{}}
	for _, r := range supported {
		c.supported[r.Tag] = true
	}
	tags := c.releaseTags()
	if c.err == nil && len(tags) == 0 {
		c.err = errors.New("no release tags found; fetch them (git fetch --tags, or actions/checkout with fetch-depth: 0)")
	}
	var findings []string
	for _, tag := range tags {
		for _, f := range c.tag(tag) {
			findings = append(findings, tag+": "+f)
		}
		if c.err != nil {
			return nil, fmt.Errorf("%s: %w", tag, c.err)
		}
	}
	return findings, c.err
}

// checker keeps the first git or read failure in err, which voids the whole
// run; after one, every lookup returns empty.
type checker struct {
	ctx       context.Context
	root      string
	supported map[string]bool
	err       error
}

func (c *checker) git(args ...string) string {
	if c.err != nil {
		return ""
	}
	cmd := exec.CommandContext(c.ctx, "git", args...) // #nosec G204 -- build tooling; fixed binary, refs come from this repository's tags
	cmd.Dir = c.root
	var stderr bytes.Buffer
	cmd.Stderr = &stderr
	out, err := cmd.Output()
	if err != nil {
		c.err = fmt.Errorf("git %s: %w: %s", strings.Join(args, " "), err, strings.TrimSpace(stderr.String()))
	}
	return string(out)
}

// has reports whether rev's tree holds path.
func (c *checker) has(rev, path string) bool {
	return strings.TrimSpace(c.git("ls-tree", "--name-only", rev, "--", path)) != ""
}

// show returns path as of rev, or "" when rev's tree has no such file.
func (c *checker) show(rev, path string) string {
	if !c.has(rev, path) {
		return ""
	}
	return c.git("show", rev+":"+path)
}

// read returns a file of the checked tree; a missing file is empty, so every
// record it should hold is reported.
func (c *checker) read(path string) (string, bool) {
	data, err := os.ReadFile(filepath.Join(c.root, path)) // #nosec G304 -- fixed record paths and paths git listed
	if err != nil && !errors.Is(err, fs.ErrNotExist) && c.err == nil {
		c.err = err
	}
	return string(data), err == nil
}

// releaseTags returns the tags that must be recorded. RC tags, releases below
// the upgrade floor, and tags inherited from the upstream project (their tree
// has no release registry) are left out.
func (c *checker) releaseTags() []string {
	floor, _ := versionKey(schemafixture.FloorTag)
	var tags []string
	for _, tag := range strings.Fields(c.git("tag", "--list", "v*")) {
		if key, ok := versionKey(tag); ok && key >= floor && c.has(tag, releasesFile) {
			tags = append(tags, tag)
		}
	}
	return tags
}

// versionKey maps vX.Y.Z to an orderable number.
func versionKey(tag string) (int, bool) {
	m := finalTagRe.FindStringSubmatch(tag)
	if m == nil {
		return 0, false
	}
	key := 0
	for _, part := range m[1:] {
		n, _ := strconv.Atoi(part) // the pattern admits only 1-3 digits
		key = key*1000 + n
	}
	return key, true
}

func (c *checker) tag(tag string) []string {
	base := strings.TrimSpace(c.git("merge-base", tag, "HEAD"))
	findings := c.schema(tag)
	findings = append(findings, c.changelog(tag)...)
	findings = append(findings, c.ledger(tag)...)
	findings = append(findings, c.asvs(tag, base)...)
	return append(findings, c.fragments(tag, base)...)
}

func (c *checker) schema(tag string) []string {
	var findings []string
	if !c.supported[tag] {
		findings = append(findings, "SupportedReleases in "+releasesFile+" has no entry")
	}
	path := dumpDir + tag + ".sql"
	have, ok := c.read(path)
	if !ok {
		return append(findings, path+" is missing")
	}
	if want := c.show(tag, path); want != "" && want != have {
		findings = append(findings, path+" differs from the copy in the tag")
	}
	return findings
}

// changelogSection returns the body of doc's `## [version]` section.
func changelogSection(doc, version string) (string, bool) {
	var body strings.Builder
	found := false
	for _, line := range strings.Split(doc, "\n") {
		if strings.HasPrefix(line, "## ") {
			if found {
				break
			}
			found = strings.HasPrefix(line, "## ["+version+"]")
			continue
		}
		if found {
			body.WriteString(line + "\n")
		}
	}
	return body.String(), found
}

func (c *checker) changelog(tag string) []string {
	doc, _ := c.read(changelogFile)
	version := strings.TrimPrefix(tag, "v")
	if _, ok := changelogSection(doc, version); ok {
		return nil
	}
	return []string{changelogFile + " has no `## [" + version + "]` section"}
}

func hasLinePrefix(doc, prefix string) bool {
	return strings.HasPrefix(doc, prefix) || strings.Contains(doc, "\n"+prefix)
}

func (c *checker) ledger(tag string) []string {
	row := "| " + tag + " |"
	tagged := c.show(tag, ledgerFile)
	have, _ := c.read(ledgerFile)
	if !hasLinePrefix(tagged, row) || hasLinePrefix(have, row) {
		return nil
	}
	return []string{ledgerFile + " has no `" + row + "` row"}
}

// asvsRows maps each section 10 row to an identity that survives renumbering
// and an added note: its date and bold lead phrase.
func asvsRows(doc string) map[string]bool {
	rows := map[string]bool{}
	for _, line := range strings.Split(doc, "\n") {
		m := asvsRowRe.FindStringSubmatch(line)
		if m == nil {
			continue
		}
		lead := boldRe.FindString(m[2])
		if lead == "" {
			lead = m[2]
		}
		rows[m[1]+" "+lead] = true
	}
	return rows
}

// asvs requires the rows the release added after it forked from HEAD.
func (c *checker) asvs(tag, base string) []string {
	doc, _ := c.read(asvsFile)
	old, have := asvsRows(c.show(base, asvsFile)), asvsRows(doc)
	var findings []string
	for row := range asvsRows(c.show(tag, asvsFile)) {
		if !old[row] && !have[row] {
			findings = append(findings, asvsFile+" has no section 10 row dated and titled `"+row+"`")
		}
	}
	slices.Sort(findings)
	return findings
}

// fragments reports changelog.d/ files the release removed that the tree still
// carries: either unchanged, or already published in the release's section.
func (c *checker) fragments(tag, base string) []string {
	rng := base + ".." + tag
	removed := strings.Fields(c.git("log", "--diff-filter=D", "--no-renames", "--name-only", "--format=", rng, "--", fragmentDir))
	slices.Sort(removed)
	doc, _ := c.read(changelogFile)
	section, _ := changelogSection(doc, strings.TrimPrefix(tag, "v"))
	var findings []string
	for _, path := range slices.Compact(removed) {
		if !strings.HasSuffix(path, ".md") || filepath.Base(path) == "README.md" {
			continue
		}
		have, ok := c.read(path)
		if !ok {
			continue
		}
		deletion := strings.TrimSpace(c.git("log", "-1", "--diff-filter=D", "--no-renames", "--format=%H", rng, "--", path))
		if have == c.show(deletion+"^", path) || strings.Contains(section, strings.TrimSpace(have)) {
			findings = append(findings, path+" already shipped in this release; delete it")
		}
	}
	return findings
}
