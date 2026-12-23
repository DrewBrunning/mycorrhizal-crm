#!/usr/bin/env python3
"""Issue #3551: keep draft PRs from queuing the CI matrix.

Every workflow with a `pull_request:` trigger must skip all of its jobs on a
draft PR, then start normally when the PR is marked ready:

  * each job carries
    `github.event_name != 'pull_request' || github.event.pull_request.draft == false`
    (combined with any existing `if:` using `&&`);
  * `pull_request.types` includes `ready_for_review`.  Declaring `types:`
    replaces GitHub's defaults, so `opened`, `synchronize` and `reopened` must
    be listed too;
  * only the allowlisted workflows below may opt out, each with a written
    reason.

A job skipped by its `if:` reports "skipped", which is not a mergeable state on
a draft (drafts cannot merge) and becomes a normal run when `ready_for_review`
fires.  See `.github/AGENTS.md`, "Draft PRs".

Usage:
    check-draft-filters.py [WORKFLOWS_DIR]

`WORKFLOWS_DIR` defaults to `<repo>/.github/workflows`.  Exit codes: 0 clean,
1 at least one violation, 2 the checker could not run (for example PyYAML is
missing).
"""

from __future__ import annotations

import sys
from pathlib import Path

try:
    import yaml
except ModuleNotFoundError:  # pragma: no cover - exercised only on a broken runner
    sys.stderr.write(
        "check-draft-filters: PyYAML is required (python3-yaml). "
        "It is preinstalled on the GitHub ubuntu-latest image; install it "
        "locally with `python3 -m pip install pyyaml` (or the distro package).\n"
    )
    raise SystemExit(2)

# The only two exceptions.  Keep this list small: a reason is mandatory, and
# it lives next to the entry so a reviewer can challenge it.
ALLOWLIST = {
    "dco.yml": (
        "cheap, useful sign-off feedback on a draft PR; it is a single short "
        "bash job with no build or test matrix"
    ),
    "reap-branch-runs.yml": (
        "closed-only cleanup: pull_request.types is [closed] and the job must "
        "cancel a closed branch's leftover runs regardless of draft state"
    ),
}

DEFAULT_PR_TYPES = ("opened", "synchronize", "reopened")
REQUIRED_PR_TYPES = DEFAULT_PR_TYPES + ("ready_for_review",)

GUARD_EVENT = "github.event_name != 'pull_request'"
GUARD_DRAFT = "github.event.pull_request.draft == false"


class Problem:
    def __init__(self, path: Path, message: str) -> None:
        self.path = path
        self.message = message

    def __str__(self) -> str:
        return f"  {self.path}: {self.message}"


def workflow_files(workflows_dir: Path) -> list[Path]:
    files = sorted(workflows_dir.glob("*.yml")) + sorted(workflows_dir.glob("*.yaml"))
    return [path for path in files if path.is_file()]


def trigger_config(document: object) -> object:
    """Return `on:` even though YAML 1.1 parses the bare key as True."""
    if not isinstance(document, dict):
        return None
    if "on" in document:
        return document["on"]
    if True in document:  # PyYAML 1.1 resolves an unquoted `on` to True
        return document[True]
    return None


def pull_request_config(document: object) -> tuple[bool, object]:
    """Return (has_pull_request_trigger, pull_request_value)."""
    triggers = trigger_config(document)
    if isinstance(triggers, dict):
        if "pull_request" not in triggers:
            return False, None
        return True, triggers["pull_request"]
    if isinstance(triggers, list):
        return "pull_request" in triggers, None
    if isinstance(triggers, str):
        return triggers == "pull_request", None
    return False, None


def normalized(expression: object) -> str:
    return " ".join(str(expression).split()).replace('"', "'")


def has_draft_guard(condition: object) -> bool:
    text = normalized(condition)
    return GUARD_EVENT in text and GUARD_DRAFT in text


def check_workflow(path: Path, document: object) -> list[Problem]:
    problems: list[Problem] = []
    has_pr, pr_config = pull_request_config(document)
    if not has_pr or path.name in ALLOWLIST:
        return problems

    jobs = document.get("jobs")
    if not isinstance(jobs, dict) or not jobs:
        problems.append(Problem(path, "has a pull_request trigger but no jobs"))
        return problems

    for job_name, job in jobs.items():
        condition = job.get("if") if isinstance(job, dict) else None
        if not has_draft_guard(condition):
            rendered = "absent" if condition is None else normalized(condition)
            problems.append(
                Problem(
                    path,
                    f"job '{job_name}' lacks the draft guard "
                    f"(if: {rendered})",
                )
            )

    declared = pr_config.get("types") if isinstance(pr_config, dict) else None
    types = list(declared) if declared is not None else list(DEFAULT_PR_TYPES)
    types = [str(item) for item in types]
    missing = [item for item in REQUIRED_PR_TYPES if item not in types]
    if missing:
        problems.append(
            Problem(
                path,
                "pull_request.types is missing "
                + ", ".join(repr(item) for item in missing)
                + f" (declared: {', '.join(types)})",
            )
        )

    return problems


def main(argv: list[str]) -> int:
    default_dir = Path(__file__).resolve().parent.parent / "workflows"
    target = Path(argv[1]) if len(argv) > 1 else default_dir
    if len(argv) > 2:
        sys.stderr.write("usage: check-draft-filters.py [WORKFLOWS_DIR]\n")
        return 2
    if not target.is_dir():
        sys.stderr.write(f"check-draft-filters: not a directory: {target}\n")
        return 2

    problems: list[Problem] = []
    gated = 0
    for path in workflow_files(target):
        try:
            document = yaml.safe_load(path.read_text(encoding="utf-8"))
        except (OSError, yaml.YAMLError) as exc:
            problems.append(Problem(path, f"could not parse YAML: {exc}"))
            continue
        has_pr, _ = pull_request_config(document)
        if has_pr and path.name not in ALLOWLIST:
            gated += 1
        problems.extend(check_workflow(path, document))

    if problems:
        sys.stderr.write(
            "check-draft-filters: draft-PR filtering is incomplete "
            f"({len(problems)} problem(s)):\n"
        )
        for problem in problems:
            sys.stderr.write(f"{problem}\n")
        sys.stderr.write(
            "\nEvery job in a pull_request workflow needs:\n"
            f"  if: {GUARD_EVENT} || {GUARD_DRAFT}\n"
            "and every gated workflow needs pull_request.types to include "
            + ", ".join(REQUIRED_PR_TYPES)
            + ".\n"
        )
        return 1

    allowlisted = ", ".join(sorted(ALLOWLIST)) or "(none)"
    print(
        f"check-draft-filters: OK ({gated} gated workflow(s); "
        f"allowlist: {allowlisted})"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv))
