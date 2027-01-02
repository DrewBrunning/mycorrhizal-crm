# CI, workflows, and quality gates

Read the root `AGENTS.md` first. This file covers the merge-blocking surface and the workflows that
maintain it.

## Adding a quality gate

The merge-blocking surface is **exactly** the `required_status_checks` contexts of the live
`main-protection` ruleset, mirrored by `.github/rulesets/main-protection.json`. `governancecheck`
keeps it equal to the per-PR `mandatory` gates in `.github/release-gates.json` that declare a stable
`check_context`; a mandatory per-PR gate with `check_context: null` is intentionally excluded (for
example the per-leg `Migration Tests` check). `governancecheck` runs every PR in the docs-citations
job. A check that is not a required context does not block a merge, however it is wired.

**Default: add the check as a step inside an existing required job.** That is merge-blocking with no
governance change. The three jobs that carry the load:

- **`Backend (Go)`** — `unit-tests.yml`'s lint/analyzers and `go test ./...` (so any Go test is
  enforced: schema parity, the `AutoMigrate` ratchet, `omitemptyguard`, generated-artifact drift).
- **`Frontend (Vitest)`** — `tsc --noEmit` (picks up `src/api/contractConformance.ts`), type-aware
  `yarn lint`, `yarn knip` (unused files/exports/dependencies), and the per-file coverage ratchet.
- **`Docs & security-doc citations`** — runs on every non-draft run with no path filter, so a
  repo-wide analyzer or docs/citation gate goes here (`pragmacheck`, `nightlyalertcheck`,
  `codecovcheck`, `docscheck`, `typos`, …).

Only create a new job/context when the check genuinely cannot live in one of those. Then, in the
same PR: (1) add a `tier: "per-pr"`, `mandatory: true` entry with a real `check_context` to
`.github/release-gates.json`; (2) add that context to `.github/rulesets/main-protection.json`'s
`required_status_checks`; (3) apply the committed ruleset to the live repo with
`gh api --method PUT /repos/DrewBrunning/mycorrhizal-crm/rulesets/<id> --input .github/rulesets/main-protection.json`;
(4) update `docs/development/release-gates.md` and `docs/development/repo-governance.md`.
`releasegatecheck` checks the release-gates doc table; `governancecheck` checks the repo-governance
table and the registry/ruleset coupling. The weekly `governance-drift.yml` fails if the committed and
live rulesets disagree, since step 3 is the half no in-repo test can see.

Mirror the check in `.githooks/pre-commit` for fast local feedback (never a substitute for CI), and
hand-verify it: break the thing it guards, watch the gate fail, restore. **Gates are not silently
weakened** — lowering a coverage baseline, adding a `# pragma: no cover`, allowlisting an analyzer
finding, or removing a required context needs a recorded reason. The generated baselines/contracts
and gate configs are routed to the maintainer by `.github/CODEOWNERS` (routing only).

## Local pre-commit checks

`.githooks/` are vendored hooks (no external pre-commit framework) that mirror CI's fast,
deterministic gates. Install per clone **and per worktree** as described in the root `AGENTS.md`
(`bash scripts/install-git-hooks.sh` also sets a worktree-local `core.hooksPath` override when one
shadows the shared setting, and repairs the `CLAUDE.md` aliases).

- **Always:** client-side `gitleaks` secret scan (fail-closed on a missing binary).
- **Always:** `typos` spelling check over the whole tree (issue #1910), pinned to the same version
  `unit-tests.yml` runs; fail-closed on a missing or mismatched binary. Excludes/allowlist:
  `_typos.toml`.
- **Staged shell scripts:** `shellcheck` (issue #1904) over the same discovery CI uses — every tracked
  `*.sh` plus extension-less files whose shebang is `sh`/`bash` (`.githooks/*`, `android/gradlew`) —
  fail-closed on a missing binary. The single implementation is
  `.github/scripts/shellcheck-scripts.sh` (`--staged` locally).
- **Staged `backend/`:** `gofmt -l`, `go build ./...`, `go vet ./...`, `golangci-lint` (pinned to the
  version `unit-tests.yml` uses), `gormerrcheck`, `rawtimecheck`, `reasoncodecheck`, the contract-fixtures/DATA-01/
  INT-01/API-baseline/generated-TS drift tests, and the mutation-scope config drift test.
- **Staged Go or module files:** `go mod tidy -diff` for `go.mod` and `tools.mod`, and `go mod verify`
  on both graphs (issue #1905) via `.github/scripts/check-go-modules.sh`.
- **Staged `frontend/`:** `tsc --noEmit`, `biome ci`, `eslint` (`yarn lint`, type-aware;
  `no-floating-promises`/`no-misused-promises`/`await-thenable` are errors), and `knip` (issue
  #1907).
- **Staged `link-icons` inputs or outputs** (`assets/link-field-type-icons.json`, `scripts/link-icons/**`,
  `frontend/src/linkFieldTypeIcons.generated.ts`, `android/.../icons/MdiLinkIconPaths.kt`):
  `node --test scripts/link-icons/generate.test.mjs` (issue #3885), the same drift test the
  `Frontend (Vitest)` job runs.
- **Staged `android/`:** no Gradle step (too slow); run `cd android && ./gradlew --warning-mode=fail
  detekt lintDebug :app:lintObtainiumDebug :app:lintFossDebug` locally. `detekt` includes the ktlint
  formatting gate (no baseline);
  `./gradlew detekt --auto-correct` fixes formatting. Lint warnings are errors; `android/lint.xml`
  lists the reasoned exceptions.
- **Always:** `citecheck` (including the ASVS/MASVS census test), `depexceptions`, `deprecations`,
  `docscheck`, `contextcheck`, `changelogcheck`, `changelogfragmentcheck`, `releasegatecheck`, `governancecheck`, `codecovcheck`, `pragmacheck`,
  `nightlyalertcheck`, `mainalertcheck`, `androidskipcheck`, and `check-draft-filters.py` (the
  draft guard, issue #3551).
- **`pre-merge-commit`:** reruns the pre-commit checks on a clean merge commit (git skips
  `pre-commit` there), catching merge-skew in generated artifacts.
- **`commit-msg`:** rejects a missing/mismatched DCO `Signed-off-by:` trailer — use `git commit -s`.
- **Reminder only:** staging a migration, `backend/config/config.go`, or `.env.example` prints a
  reminder to add a fragment under `changelog.d/` (or `no-changelog:` in the PR body).

Deliberately CI-only: `govulncheck`, benchmarks/fuzz targets, the full Playwright E2E suite
(`--full` only stress-runs a changed spec), and the instrumented Android suites. The pre-PR gate's
`--focused` mode runs the Go suite and Vitest with coverage locally (and `--fast` builds the
production frontend bundle); `--full` adds flake stress. None of these replaces CI.

## Scheduled workflows and alerting

The scheduled tier is the only zero-retry run (PR/push retries a flake once), so a red nightly *is*
the flake signal. `.github/workflows/nightly-failure-alert.yml` opens/comments a `nightly-failure`
issue per workflow on a failed `schedule` run and closes it on the next green one. Its
`workflow_run.workflows` list must equal the set of workflows with a `schedule:` trigger —
`go run ./cmd/nightlyalertcheck` (docs-citations job) fails otherwise. Adding a scheduled workflow
therefore means registering it in both `nightly-failure-alert.yml` and
`nightly-failure-reconcile.yml`'s `workflow_file` matrix, and giving it a
`workflow_dispatch:` trigger (the on-demand everything wrapper dispatches every scheduled
workflow through that path). The dispatch-only wrappers (`nightly-tests-on-demand.yml`,
`nightly-everything-on-demand.yml`) are never scheduled, so they need no alert registration.
Agent-eval runs are
scheduled off-peak: DeepSeek bills 01:00–04:00 and 06:00–10:00 UTC Monday–Friday
at the peak rate, and both eval workflows run `.github/scripts/deepseek-offpeak.sh`
before invoking the model.

## Forks

A fork mirrors upstream and must stay green with no accounts, secrets or settings of its own. Push,
`pull_request` and manual CI runs there. Guard anything else on
`github.repository == 'DrewBrunning/mycorrhizal-crm'`
(`backend/internal/compatci/fork_guard_test.go`):

- **Scheduled runs:** root jobs and `always()`-style jobs require
  `(github.event_name != 'schedule' || github.repository == '…')`.
- **Publication, release and triage workflows**, or ones needing upstream secrets or settings: list
  them in the test's `upstreamOnlyWorkflows`.
- **Third-party account steps** (Codecov): guard the step. The test only detects Codecov.

## Draft PRs

Draft PRs must cost no heavy runner time. Every workflow with a `pull_request:` trigger follows one
rule:

- **Every job is draft-guarded.** Add
  `if: github.event_name != 'pull_request' || github.event.pull_request.draft == false`, combining it
  with any existing `if:` using `&&` (including `always()` aggregators). On a draft the run is
  created but every job is skipped; on push, schedule, dispatch, `workflow_run` and `merge_group`
  the guard is true, so non-PR behaviour is unchanged.
- **`ready_for_review` is part of the trigger.** Declaring `pull_request.types` replaces GitHub's
  defaults, so a gated workflow lists `[opened, synchronize, reopened, ready_for_review]` plus any
  existing custom types (for example `labeled`). Marking a draft ready therefore starts the full
  suite exactly once.
- **Only `dco.yml` runs on a draft** (cheap, useful sign-off feedback). `reap-branch-runs.yml` is
  the other allowlist entry: it is a `pull_request: closed` cleanup job, not a check, and must
  cancel a closed branch's leftover runs regardless of draft state. Both reasons live in
  `.github/scripts/check-draft-filters.py`; do not add a third without a written reason.
- **Required checks stay honest.** A draft cannot merge, so a skipped required context cannot
  bypass protection. Marking ready fires `ready_for_review` and runs every job, including the
  `always()` aggregators (`Backend (Go)`, `Frontend (Vitest)`, `Android (Gradle)`, `Migration
  Tests`, `Go server binary is byte-reproducible`, …), so no required context stays pending.
- **`ci:full` does not run a draft.** The job guard wins; mark the PR ready instead. The label is
  still read by the path/`run_heavy` gates on a non-draft `labeled` event.

`push`, `schedule`, `workflow_dispatch` and `workflow_call` always run the full set, so
`release-validate.yml` still composes every gate. An unrelated `labeled` event does not re-run a
non-draft suite; the next push or ready-for-review transition does.

**Adding a PR workflow:** copy the guard onto *every* job, add `ready_for_review` (and the three
other defaults) to `pull_request.types` when the workflow is gated, and run
`python3 .github/scripts/check-draft-filters.py`. The checker fails by file and job when a guard or
trigger type is missing; it runs in the required `Docs & security-doc citations` job and in
`.githooks/pre-commit`.

Per-PR cancellation is expected. Every PR-triggered check carries
`group: <workflow>-${{ github.event_name }}-${{ github.ref }}` and
`cancel-in-progress: ${{ github.event_name == 'pull_request' }}`, so a superseded push cancels only
its own PR run and never a push/schedule/release run. A reusable (`workflow_call`) workflow also puts
`${{ github.workflow }}` (the caller's name) in its group, so two callers on one ref never share a
lane (issue #3707; `internal/compatci/reusable_concurrency_test.go`). Preserve that shape; never add
`cancel-in-progress: true` to release/deploy/publish/promote workflows. `reap-branch-runs.yml` is
the exception (it is the cleanup job that cancels a closed branch's leftover runs, not a check).

## Issue templates

`.github/ISSUE_TEMPLATE/` holds `bug_report.md`, `feature_request.md`, `adr.md` (decision record, no
code), `spike.md` (timeboxed; must end in a decision or recorded rejection) and `milestone_gate.md`
(maintainer-only; leave it alone). Keep each short. No `priority` field and no auto-applied `p*`
labels: triage owns priority.

## Workflow-specific notes

- **Mutation testing** is nightly (`workflow_dispatch` too) and threshold-gated, never per-PR or
  release: `stryker.yml` for frontend (`src/api`, `src/hooks/use*.ts`, `src/utils`) and
  `go-mutation.yml` for the safety-critical Go paths. Scope/thresholds live in
  `internal/mutationscope.Scopes` (single source for the workflow matrix and the generated configs).
  `go-mutation.yml` runs `go clean -testcache` immediately before every `gremlins unleash` — a test
  cache hit makes gremlins derive a near-zero per-mutant timeout and misreport everything TIMED OUT.
  Don't remove it. Android (issue #3505) has a deliberately **non-gating** pitest leg,
  `android-mutation` in `android-tests.yml`: `schedule`/`workflow_dispatch` only, bounded targets in
  `:core:network` and `:core:data`, thresholds at 0 until two weeks of nightly data justify a
  ratchet. It is not in the `Android (Gradle)` aggregator and must not become a required check
  without the ruleset/release-gates process above.
- **`filters.yaml`** is the path-filter map; a docs-only PR maps `docs/**` to nothing, which is why
  the docs/governance checks run unconditionally.
- **`release.yml`** is the one-tag workflow: it registers the release + schema fixture, commits the
  dump to the dispatched branch (`main`, or `release/vX.Y.Z` for a patch), and tags; `docker-publish.yml` reacts to the tag. It also refuses to tag unless the
  ASVS verification report has a new §10 row since the previous tag (issue #608) — do the pass at
  milestone-gate close, not at dispatch.
- **Breaking-change and dependency policy** live in `docs/breaking-change-policy.md` and
  `docs/dependency-upgrade-policy.md`; neither is restated here.
