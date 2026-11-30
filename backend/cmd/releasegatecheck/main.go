// Command releasegatecheck is the structural gate for the release-gate registry
// (REL-03, issue #447).
//
// docs/development/release-gates.md is the canonical list of what must pass
// before a tag publishes; .github/release-gates.json is its machine-readable
// twin, read by the `release-gate` job in docker-publish.yml. An unenforced
// list is a wish, so this command re-verifies on every run:
//
//  1. The JSON parses and every gate obeys the registry's structural rules
//     (known tier / check_kind, unique name, non-empty criterion, and the
//     release_gate:true invariants).
//
//  2. Every gate names a workflow file that actually exists under
//     .github/workflows/.
//
//  3. The human-readable table in docs/development/release-gates.md has exactly
//     one row per registry gate, with a matching tier and mandatory flag — so a
//     gate cannot be added to one without the other, and a listed gate can
//     never lack a real job.
//
//  4. Every workflow the release composer must call (each release_gate:true
//     gate and each release-tier suite) declares a top-level `workflow_call`
//     trigger, so ADR 0021's composition is possible and a new mandatory gate
//     cannot silently reintroduce the dispatch-and-poll path; and the composer
//     (`release-validate.yml`) calls exactly that set — no omission, no extra.
//
//  5. The build-once release image wiring holds (issue #1484,
//     releaseworkflow.CheckCandidate): release-validate.yml builds the candidate
//     and exports its digest, every image-running gate pulls that digest instead
//     of rebuilding, and docker-publish.yml re-tags it and asserts published ==
//     tested.
//
//  6. The operator/source-build compose split holds
//     (releaseworkflow.CheckComposeImages): the canonical docker-compose.yml
//     pulls the published image and never builds, while the build override is
//     the only file that builds the checked-out tree.
//
//  7. The release battery's flake-exposure wiring holds (issue #1487,
//     releaseworkflow.CheckResilience): every composed gate honours the
//     composer's skip_gates input, the results job records the per-gate
//     ledger, release.yml's rerun_gates and docker-publish.yml's tag-time reuse
//     are wired through `cmd/releaseplan`, and the DAST and Go-floor bounded
//     retries run through their scripts (whose exit codes agree with zapgate).
//
//  8. The manual-gate attestation ledger holds (issue #1486): .github/manual-gates.json
//     is structurally valid, every attestation proves the test RAN (and any
//     retained JUnit evidence hashes to what it claims), and release.yml's
//     required `attest_manual_gates` input is enforced by an unconditional
//     preflight step, recorded in release-readiness.json, and passed by the
//     dry-run rehearsal (releaseworkflow.CheckManualGates).
//
//  9. No mandatory release-internal gate of docker-publish.yml is push-only
//     (issue #1396): a `github.event_name == 'push'` guard skips the job on the
//     workflow_dispatch fallback while the run still concludes success, unless
//     the gate is allowlisted with a reason and a defined failing check on the
//     dispatch path.
//
//  10. The dry-run rehearsal assembles main's changelog fragments in its
//     throwaway checkout while a real release still blocks on them (issue
//     #3083, releaseworkflow.CheckDryRunChangelog).
//
// Exit 0: everything lines up. Exit 1: at least one finding. Exit 2: the check
// itself could not run.
package main

import (
	"fmt"
	"io"
	"os"
	"path/filepath"
	"sort"

	"mycorrhizal/internal/manualgates"
	"mycorrhizal/internal/releasegates"
	"mycorrhizal/internal/releaseworkflow"
)

const (
	registryFile = ".github/release-gates.json"
	docFile      = "docs/development/release-gates.md"
	workflowsDir = ".github/workflows"
	composerFile = ".github/workflows/release-validate.yml"
)

// osExit is os.Exit through a seam so tests can drive main() itself without
// killing the test process.
var osExit = os.Exit

func main() {
	osExit(run(os.Stdout))
}

func run(w io.Writer) int {
	root, err := findRepoRoot()
	if err != nil {
		fmt.Fprintln(os.Stderr, "releasegatecheck:", err)
		return 2
	}
	return runAt(w, root)
}

// runAt is the testable core: it runs every check rooted at root (the real
// repository root in production, a constructed temp directory in tests) and
// returns the process exit code.
func runAt(w io.Writer, root string) int {
	// #nosec G304 -- root is the repo root from findRepoRoot, the leaf is a constant
	regBytes, err := os.ReadFile(filepath.Join(root, registryFile))
	if err != nil {
		fmt.Fprintln(os.Stderr, "releasegatecheck: read", registryFile, err)
		return 2
	}
	// #nosec G304 -- root is the repo root from findRepoRoot, the leaf is a constant
	docBytes, err := os.ReadFile(filepath.Join(root, docFile))
	if err != nil {
		fmt.Fprintln(os.Stderr, "releasegatecheck: read", docFile, err)
		return 2
	}

	reg, findings := releasegates.Parse(regBytes)
	findings = append(findings, releasegates.CheckWorkflows(reg, func(name string) bool {
		_, statErr := os.Stat(filepath.Join(root, workflowsDir, name))
		return statErr == nil
	})...)
	findings = append(findings, releasegates.CheckCallable(reg, func(name string) (string, bool) {
		// #nosec G304 -- name is a gate's declared workflow filename, and the
		// read is confined to the .github/workflows directory.
		b, readErr := os.ReadFile(filepath.Join(root, workflowsDir, name))
		return string(b), readErr == nil
	})...)
	// #nosec G304 -- constant leaf under the repository root
	composerBytes, err := os.ReadFile(filepath.Join(root, composerFile))
	if err != nil {
		fmt.Fprintln(os.Stderr, "releasegatecheck: read", composerFile, err)
		return 2
	}
	findings = append(findings, releasegates.CheckComposer(reg, string(composerBytes))...)
	// #nosec G304 -- constant leaf under the repository root
	releaseBytes, err := os.ReadFile(filepath.Join(root, workflowsDir, "release.yml"))
	if err != nil {
		fmt.Fprintln(os.Stderr, "releasegatecheck: read release.yml", err)
		return 2
	}
	findings = append(findings, releaseworkflow.CheckRelease(string(releaseBytes))...)
	// #nosec G304 -- constant leaf under the repository root
	promoteBytes, err := os.ReadFile(filepath.Join(root, workflowsDir, "promote-rc.yml"))
	if err != nil {
		fmt.Fprintln(os.Stderr, "releasegatecheck: read promote-rc.yml", err)
		return 2
	}
	findings = append(findings, releaseworkflow.CheckPromote(string(promoteBytes))...)
	// #nosec G304 -- constant leaf under the repository root
	publishBytes, err := os.ReadFile(filepath.Join(root, workflowsDir, "docker-publish.yml"))
	if err != nil {
		fmt.Fprintln(os.Stderr, "releasegatecheck: read docker-publish.yml", err)
		return 2
	}
	findings = append(findings, releasegates.CheckDispatchPath(reg, string(publishBytes))...)
	// Issue #1484: the build-once wiring across the composer, the image-running
	// gates and docker-publish.yml's re-tag + digest-equality assertion.
	gateTexts := map[string]string{}
	for _, name := range releaseworkflow.ImageGateFiles {
		// #nosec G304 -- name is one of a fixed list of workflow basenames under the repo root
		b, readErr := os.ReadFile(filepath.Join(root, workflowsDir, name))
		if readErr != nil {
			fmt.Fprintln(os.Stderr, "releasegatecheck: read", name, readErr)
			return 2
		}
		gateTexts[name] = string(b)
	}
	findings = append(findings, releaseworkflow.CheckCandidate(string(composerBytes), string(publishBytes), gateTexts)...)
	// The operator/source-build split: the canonical compose file pulls the
	// published image, and only the build override builds the checked-out tree.
	composeTexts := make([]string, 0, 2)
	for _, name := range []string{releaseworkflow.CanonicalComposeFile, releaseworkflow.BuildComposeFile} {
		// #nosec G304 -- fixed repo-relative paths under the repository root
		b, readErr := os.ReadFile(filepath.Join(root, name))
		if readErr != nil {
			fmt.Fprintln(os.Stderr, "releasegatecheck: read", name, readErr)
			return 2
		}
		composeTexts = append(composeTexts, string(b))
	}
	findings = append(findings, releaseworkflow.CheckComposeImages(composeTexts[0], composeTexts[1])...)
	// Issue #1487: the flake-exposure wiring (per-gate ledger + skip conditions,
	// rerun_gates, tag-time reuse, the two bounded retries).
	res := releaseworkflow.ResilienceFiles{Composer: string(composerBytes), Release: string(releaseBytes), Publish: string(publishBytes)}
	for _, in := range []struct {
		dst  *string
		rel  string
		name string
	}{
		{&res.Zap, filepath.Join(workflowsDir, releaseworkflow.ZapFile), releaseworkflow.ZapFile},
		{&res.MinVersion, filepath.Join(workflowsDir, releaseworkflow.MinVersionFile), releaseworkflow.MinVersionFile},
		{&res.ZapScript, releaseworkflow.ZapScript, releaseworkflow.ZapScript},
		{&res.ZapgateSrc, releaseworkflow.ZapgateSource, releaseworkflow.ZapgateSource},
	} {
		// #nosec G304 -- fixed repo-relative paths under the repository root
		b, readErr := os.ReadFile(filepath.Join(root, in.rel))
		if readErr != nil {
			fmt.Fprintln(os.Stderr, "releasegatecheck: read", in.name, readErr)
			return 2
		}
		*in.dst = string(b)
	}
	findings = append(findings, releaseworkflow.CheckResilience(res)...)
	// Issue #1486: the manual-gate attestation ledger is structurally valid with
	// verifiable evidence, and release.yml / the dry-run rehearsal enforce it.
	// #nosec G304 -- fixed repo-relative path under the repository root
	ledgerBytes, err := os.ReadFile(filepath.Join(root, releaseworkflow.ManualGatesFile))
	if err != nil {
		fmt.Fprintln(os.Stderr, "releasegatecheck: read", releaseworkflow.ManualGatesFile, err)
		return 2
	}
	ledger, ledgerFindings := manualgates.ParseLedger(ledgerBytes)
	findings = append(findings, ledgerFindings...)
	if len(ledgerFindings) == 0 {
		findings = append(findings, manualgates.VerifyEvidence(ledger, func(p string) ([]byte, bool) {
			// #nosec G304 -- p is an evidence path recorded in the committed ledger, resolved under the repo root
			b, readErr := os.ReadFile(filepath.Join(root, p))
			return b, readErr == nil
		})...)
	}
	// #nosec G304 -- fixed workflow basename under the repository root
	dryRunBytes, err := os.ReadFile(filepath.Join(root, workflowsDir, releaseworkflow.DryRunFile))
	if err != nil {
		fmt.Fprintln(os.Stderr, "releasegatecheck: read", releaseworkflow.DryRunFile, err)
		return 2
	}
	findings = append(findings, releaseworkflow.CheckManualGates(string(releaseBytes), string(dryRunBytes))...)
	findings = append(findings, releaseworkflow.CheckDryRunPaperwork(string(releaseBytes), string(dryRunBytes))...)
	// Issue #3083: the weekly dry run folds main's unassembled changelog
	// fragments in its throwaway checkout; a real release still blocks on them.
	findings = append(findings, releaseworkflow.CheckDryRunChangelog(string(releaseBytes))...)
	findings = append(findings, releasegates.CrossCheckDoc(reg, string(docBytes))...)

	if len(findings) == 0 {
		fmt.Fprintf(w, "release gates OK: %d gates, all workflows exist and are composable, the composer covers them exactly, doc table matches (%s)\n",
			len(reg.Gates), registryFile)
		return 0
	}
	sort.Strings(findings)
	for _, f := range findings {
		fmt.Fprintln(w, f)
	}
	fmt.Fprintf(w, "\n%d release-gate finding(s). Fix %s and/or %s.\n", len(findings), registryFile, docFile)
	return 1
}

// findRepoRoot walks up from the working directory until it finds backend/go.mod
// — the sentinel cmd/docscheck and cmd/deprecations use.
func findRepoRoot() (string, error) {
	dir, err := os.Getwd()
	if err != nil {
		return "", err // # pragma: no cover — os.Getwd fails only when the cwd has been deleted out from under the process
	}
	for {
		if _, statErr := os.Stat(filepath.Join(dir, "backend", "go.mod")); statErr == nil {
			return dir, nil
		}
		parent := filepath.Dir(dir)
		if parent == dir {
			return "", fmt.Errorf("could not locate repository root (no backend/go.mod) from working directory")
		}
		dir = parent
	}
}
