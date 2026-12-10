#!/usr/bin/env bash
#
# Tests for ../check-draft-filters.py (issue #3551).
#
# Pins the regression gate's contract:
#   * a pull_request workflow with an unguarded job fails, naming the file/job;
#   * a gated workflow whose pull_request.types drops ready_for_review fails;
#   * dropping one of GitHub's default types (opened/synchronize/reopened)
#     fails too, because declaring `types:` replaces the defaults;
#   * dco.yml and the closed-only reap-branch-runs.yml are the reasoned
#     allowlist, and a new closed-only workflow is NOT silently exempt;
#   * non-pull_request workflows are out of scope;
#   * the real repository is clean.

set -u

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SCRIPT="$SCRIPT_DIR/../check-draft-filters.py"
REPO_ROOT="$(cd "$SCRIPT_DIR/../../.." && pwd)"

pass=0
fail=0

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

write_gated() {
  local dir="$1" types="${2:-opened, synchronize, reopened, ready_for_review, labeled}"
  mkdir -p "$dir"
  cat > "$dir/gated.yml" <<YAML
name: Gated
on:
  push:
  pull_request:
    types: [$types]
jobs:
  changes:
    runs-on: ubuntu-latest
    if: github.event_name != 'pull_request' || github.event.pull_request.draft == false
  report:
    runs-on: ubuntu-latest
    if: (github.event_name != 'pull_request' || github.event.pull_request.draft == false) && always() && (github.repository == 'x')
YAML
  cat > "$dir/dco.yml" <<'YAML'
name: DCO
on:
  pull_request:
jobs:
  dco:
    runs-on: ubuntu-latest
YAML
  cat > "$dir/reap-branch-runs.yml" <<'YAML'
name: Reap branch runs
on:
  pull_request:
    types: [closed]
jobs:
  cancel:
    runs-on: ubuntu-latest
YAML
  cat > "$dir/push-only.yml" <<'YAML'
name: Push only
on:
  push:
    branches: [main]
jobs:
  build:
    runs-on: ubuntu-latest
YAML
}

run_case() {
  local dir="$1" out="$work/out.txt"
  python3 "$SCRIPT" "$dir" >"$out" 2>&1
  rc=$?
  cat "$out"
  return "$rc"
}

expect_pass() {
  local label="$1" dir="$2"
  echo "== PASS case: $label"
  if run_case "$dir"; then
    pass=$((pass + 1))
  else
    echo "FAIL: expected pass: $label"
    fail=$((fail + 1))
  fi
}

expect_fail_contains() {
  local label="$1" dir="$2" needle="$3"
  echo "== FAIL case: $label"
  if run_case "$dir"; then
    echo "FAIL: expected failure: $label"
    fail=$((fail + 1))
    return
  fi
  if grep -Fq -- "$needle" "$work/out.txt"; then
    pass=$((pass + 1))
  else
    echo "FAIL: output did not mention: $needle"
    fail=$((fail + 1))
  fi
}

# Clean baseline: guards present, all four types declared, allowlist honoured,
# and non-PR workflows ignored.
write_gated "$work/pass"
expect_pass "fully guarded pull_request workflow + allowlist" "$work/pass"

# Remove one job guard: fail by file and job.
write_gated "$work/bad-guard"
python3 - "$work/bad-guard/gated.yml" <<'PY'
import sys
from pathlib import Path
path = Path(sys.argv[1])
text = path.read_text()
text = text.replace(
    "    if: github.event_name != 'pull_request' || github.event.pull_request.draft == false\n",
    "",
)
path.write_text(text)
PY
expect_fail_contains "unguarded job" "$work/bad-guard" "gated.yml: job 'changes' lacks the draft guard"

# ready_for_review removed: the suite would never start when marked ready.
write_gated "$work/bad-ready" "opened, synchronize, reopened, labeled"
expect_fail_contains "missing ready_for_review" "$work/bad-ready" "'ready_for_review'"

# A default type removed: declaring types replaces GitHub's defaults.
write_gated "$work/bad-default" "opened, synchronize, ready_for_review"
expect_fail_contains "missing default type" "$work/bad-default" "'reopened'"

# A closed-only workflow is not automatically exempt; it must be allowlisted.
mkdir -p "$work/bad-closed"
cat > "$work/bad-closed/another-cleanup.yml" <<'YAML'
name: Another cleanup
on:
  pull_request:
    types: [closed]
jobs:
  cancel:
    runs-on: ubuntu-latest
YAML
expect_fail_contains "unallowlisted closed-only workflow" "$work/bad-closed" "another-cleanup.yml"

# Quoting variations in a hand-written guard still count.
mkdir -p "$work/quoted"
cat > "$work/quoted/quoted.yml" <<'YAML'
name: Quoted guard
on:
  pull_request:
    types: [opened, synchronize, reopened, ready_for_review]
jobs:
  build:
    runs-on: ubuntu-latest
    if: github.event_name != "pull_request" || github.event.pull_request.draft == false
YAML
expect_pass "double-quoted guard" "$work/quoted"

# The repository itself must be clean.
echo "== PASS case: repository workflows"
if run_case "$REPO_ROOT/.github/workflows"; then
  pass=$((pass + 1))
else
  echo "FAIL: repository workflows are not draft-guarded"
  fail=$((fail + 1))
fi

echo
if [ "$fail" -ne 0 ]; then
  echo "check-draft-filters.test.sh: $fail failed, $pass passed"
  exit 1
fi
echo "check-draft-filters.test.sh: all $pass cases passed"
