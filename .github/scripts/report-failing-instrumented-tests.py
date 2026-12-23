#!/usr/bin/env python3
"""Name failing Android instrumented tests in the log and job summary.

Issue #3472: the nightly E2E jobs used to fail with only "There were failing
tests" in the log, and the alerts were closed without triage. This script
walks the JUnit XML that AGP writes under
`app/build/outputs/androidTest-results/connected/**/*.xml` (and the preserved
`app/build/flaky-attempt-*/*.xml` from a failed first attempt) and prints one
`Class#method: <first failure line>` per failing `<testcase>`.

It is deliberately informational: the calling step runs under
`if: failure() || steps.<attempt-1>.outcome == 'failure'`, so it must never
turn a green retry red. A missing directory or a malformed XML is a warning,
not a non-zero exit.

Usage:
    report-failing-instrumented-tests.py [PATH ...]

With no paths it reads the connected results plus the preserved first attempt.
"""

from __future__ import annotations

import glob
import os
import sys
import xml.etree.ElementTree as ET
from typing import Iterable

DEFAULT_PATHS = (
    "app/build/outputs/androidTest-results/connected",
    "app/build/flaky-attempt-1",
)


def _first_line(case: ET.Element, failure: ET.Element) -> str:
    text = (failure.text or "").strip()
    if not text:
        text = (failure.get("message") or "").strip()
    line = text.splitlines()[0].strip() if text else "no failure message"
    # Keep the job summary readable when an assertion embeds a long diff.
    return line if len(line) <= 500 else line[:497] + "..."


def _xml_files(path: str) -> Iterable[str]:
    if os.path.isdir(path):
        yield from sorted(glob.glob(os.path.join(path, "**", "*.xml"), recursive=True))
    elif os.path.isfile(path):
        yield path


def failing_tests(paths: Iterable[str]) -> tuple[list[str], list[str]]:
    """Return (failure lines, warnings) for every testcase with failure/error."""
    lines: list[str] = []
    warnings: list[str] = []
    seen: set[str] = set()

    found_any_xml = False
    for root in paths:
        files = list(_xml_files(root))
        if not files:
            warnings.append(f"no instrumented JUnit XML found under {root}")
            continue
        found_any_xml = True
        for path in files:
            try:
                tree = ET.parse(path)
            except ET.ParseError as exc:
                warnings.append(f"could not parse {path}: {exc}")
                continue
            for case in tree.getroot().iter("testcase"):
                failure = case.find("failure")
                if failure is None:
                    failure = case.find("error")
                if failure is None:
                    continue
                classname = case.get("classname") or "(unknown class)"
                name = case.get("name") or "(unknown test)"
                line = f"{classname}#{name}: {_first_line(case, failure)}"
                if line not in seen:
                    seen.add(line)
                    lines.append(line)

    if not found_any_xml and not warnings:
        warnings.append("no instrumented JUnit XML found")
    return lines, warnings


def main(argv: list[str]) -> int:
    paths = argv[1:] or list(DEFAULT_PATHS)
    lines, warnings = failing_tests(paths)

    for warning in warnings:
        print(f"::warning::{warning}")
        print(f"warning: {warning}")

    if not lines:
        print("No failing instrumented test cases found.")
        return 0

    print("## Failing instrumented tests\n")
    for line in lines:
        print(f"- `{line}`")
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv))
