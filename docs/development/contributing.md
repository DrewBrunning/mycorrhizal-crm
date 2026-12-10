---
title: Contributing
parent: Development
nav_order: 6
---

# Contributing

## Getting Started

1. Fork the repository and clone your fork locally.
2. Follow the setup steps in [Backend](backend.html) and [Frontend](frontend.html).
3. Run `bash scripts/install-git-hooks.sh` once — it wires up local git hooks
   that mirror CI's linters and a few governance/drift checks, so a commit
   that would fail CI fails locally first. See [`.github/AGENTS.md`](../../.github/AGENTS.md)
   ("Local pre-commit checks") for exactly what runs.
4. Create a feature branch from `main`.

## Development Workflow

The full, non-negotiable sequence is in
[Implementation Workflow](implementation-workflow.html): write failing tests first, review the tests,
implement in small TDD loops, self-review, run the local per-PR suite, then open the PR.

1. Make your changes with tests.
2. Run `go test ./...` (backend) and the Playwright E2E suite (frontend).
3. Open a pull request against `main`.

## Code Style

**Backend:** Standard Go formatting (`gofmt`). Follow existing controller and service patterns with thin controllers, logic in services, always scope queries by `user_id`.

**Frontend:** TypeScript strict mode and MUI for all UI components. All user-facing strings through `i18next`. Custom hooks for data fetching, not inline `useEffect` + `fetch`.

## Pull Requests

- Keep PRs focused with one feature or fix per PR.
- Draft PRs run only the cheap DCO check; every heavy job is skipped while
  `github.event.pull_request.draft` is true. Push freely while drafting, then mark the PR ready for
  review: `ready_for_review` starts the full suite exactly once. The policy and the allowlist are in
  [`.github/AGENTS.md`](../../.github/AGENTS.md) ("Draft PRs").
- AI tools may assist coding but you are responsible for the code quality. Do not open hands-off vibe-coded PRs. In those cases rather open a feature request instead.
- Describe what changed and why, not how.
- If the change is operator-visible — a database migration, a configuration
  variable, a behavior change, a deprecation, or anything needing action before
  or after upgrading — add a fragment under `changelog.d/` (one file per change;
  format in [`changelog.d/README.md`](../../changelog.d/README.md)), with an
  `> **Upgrade**` blockquote in the assembled release section if the operator
  must act. Do not edit `CHANGELOG.md` directly: the release assembles the
  fragments into the notes. If a migration/config change genuinely needs no
  entry, write `no-changelog: <reason>` in the PR description instead. See the
  [changelog policy](../changelog-policy.html).
- Sign off every commit — see below.

## Sign your commits (DCO)

Every commit merged here must carry a `Signed-off-by:` line certifying that you
wrote the change (or otherwise have the right to submit it) under this project's
licence. This is the [Developer Certificate of Origin](https://developercertificate.org/)
(DCO 1.1); the full text is in [`DCO`](https://github.com/DrewBrunning/mycorrhizal-crm/blob/main/DCO)
at the repository root.

Add the line automatically when you commit:

```sh
git commit -s -m "your message"
```

It appends `Signed-off-by: Your Name <your@email>` using your configured
`user.name` / `user.email`, which must match the commit author.

If you already have unsigned commits on your branch, sign them all off and
force-push:

```sh
git rebase --signoff origin/main
git push --force-with-lease
```

The `DCO` GitHub Actions check runs on every pull request and fails if any
non-merge commit is missing a valid sign-off. If you ran
`scripts/install-git-hooks.sh` (step 3 above), a local `commit-msg` hook
catches a missing or non-matching sign-off before the commit is even made.

Commits authored by GitHub-native Dependabot (the only bot with write access
here — see [`GOVERNANCE.md`](https://github.com/DrewBrunning/mycorrhizal-crm/blob/main/GOVERNANCE.md))
are exempt: there's no human author to certify origin for an auto-generated
dependency bump, and Dependabot has no mechanism to add the trailer anyway.
The exemption is scoped to PRs GitHub itself attributes to `dependabot[bot]`
and cannot be triggered by forging commit author metadata in your own PR.

## Project governance

Roles, decision-making, and who holds access to sensitive project resources are
documented in [`GOVERNANCE.md`](https://github.com/DrewBrunning/mycorrhizal-crm/blob/main/GOVERNANCE.md).

## Reporting Issues

Open an issue on [GitHub](https://github.com/DrewBrunning/mycorrhizal-crm/issues/new/choose). Try to include steps to reproduce for bugs. Use the feature request template for new ideas.

Pick the template that matches the work (`.github/ISSUE_TEMPLATE/`): **Bug report**; **Feature request** (with acceptance scenarios and an out-of-scope boundary); **Architecture decision** when there are competing designs and the output is an ADR, not code; **Spike / exploration** for a timeboxed question that must end in a decision or a recorded rejection; **Milestone / release gate** is maintainer-only. Priority (`p0`–`p3`) is set by triage, not the author.
