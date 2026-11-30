package releaseworkflow

import "strings"

// Dry-run handling of the changelog-assembly gate (issue #3083).
//
// Between releases `main` always carries unassembled changelog.d/ fragments --
// adding one per PR is the policy (docs/changelog-policy.md) -- so a bare
// `changelogassemble -check` turns every weekly rehearsal red until the next
// cut, even though nothing is wrong with the pipeline. A dry run cuts no tag,
// so it folds the fragments in its throwaway checkout first and then runs the
// same check. A real release still blocks: assembling there would hide a
// fragment nobody committed.
const changelogGateStep = "Gate - changelog fragments are assembled (changelogassemble)"

// CheckDryRunChangelog reports every way that dry-run/real split is broken.
// release is release.yml.
func CheckDryRunChangelog(release string) []string {
	rel, errs := parseDoc(ReleaseFile, release)
	if errs != nil {
		return errs
	}
	var step anyMap
	for _, s := range stepsOf(jobOf(rel, "preflight")) {
		if asStr(s["name"]) == changelogGateStep {
			step = s
		}
	}
	if step == nil {
		return []string{ReleaseFile + " release job needs the step `" + changelogGateStep + "`"}
	}

	var findings []string
	if !strings.Contains(asStr(asMap(step["env"])["DRY_RUN"]), "inputs.dry_run") {
		findings = append(findings, ReleaseFile+" step `"+changelogGateStep+"` must take DRY_RUN from `inputs.dry_run`")
	}

	run := asStr(step["run"])
	inIf := false
	assembleInIf, assembleOutsideIf, checkOutsideIf := false, false, false
	for _, l := range strings.Split(run, "\n") {
		t := strings.TrimSpace(l)
		switch t {
		case dryRunGuard:
			inIf = true
		case "fi":
			inIf = false
		}
		if strings.HasPrefix(t, "go run ./cmd/changelogassemble -write") {
			if inIf {
				assembleInIf = true
			} else {
				assembleOutsideIf = true
			}
		}
		if strings.Contains(t, "go run ./cmd/changelogassemble -check") && !inIf {
			checkOutsideIf = true
		}
	}
	if !assembleInIf {
		findings = append(findings, ReleaseFile+" step `"+changelogGateStep+"` must run `changelogassemble -write` inside `"+dryRunGuard+"`: main carries unassembled fragments between releases, so a bare -check turns every rehearsal red (issue #3083)")
	}
	if assembleOutsideIf {
		findings = append(findings, ReleaseFile+" step `"+changelogGateStep+"` must not assemble outside the dry-run branch: a real release has to block on unassembled fragments")
	}
	if !checkOutsideIf {
		findings = append(findings, ReleaseFile+" step `"+changelogGateStep+"` must keep a bare `changelogassemble -check` outside the dry-run branch so a real release still blocks")
	}

	// Real-mode integrity: no step-level escape that would soften a real cut,
	// and no skip in a dry run either -- the rehearsal exists to run it.
	if strings.Contains(asStr(step["if"]), "dry_run") {
		findings = append(findings, ReleaseFile+" step `"+changelogGateStep+"` must not be skipped via `if: ...dry_run...`: the dry run has to execute it")
	}
	if asStr(step["continue-on-error"]) == "true" {
		findings = append(findings, ReleaseFile+" step `"+changelogGateStep+"` must not be continue-on-error: a real release has to block on it")
	}
	return findings
}
