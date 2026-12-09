#!/usr/bin/env bash
#
# Tests for ../report-failing-instrumented-tests.py (issue #3472).
#
# Pins the two things the android-tests.yml failure-visibility step relies on:
# finding a <failure>/<error> testcase in the nested AGP result layout and
# printing exactly `Class#method: <first line>`; and never failing the job when
# the directory is absent or an XML file is malformed, because the step also
# runs when a first attempt failed but the retry passed.

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPORT="$SCRIPT_DIR/../report-failing-instrumented-tests.py"

pass=0
fail=0

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

check() {
  local name="$1" want="$2" absent="${3:-}" output="$4"
  if grep -qF -- "$want" <<<"$output" && { [ -z "$absent" ] || ! grep -qF -- "$absent" <<<"$output"; }; then
    pass=$((pass + 1))
    echo "PASS: $name"
  else
    fail=$((fail + 1))
    echo "FAIL: $name (want '$want', absent '$absent')"
    printf '    | %s\n' "${output//$'\n'/$'\n    | '}"
  fi
}

# AGP nests connected results per device/flavor (#3278); the old flat glob
# missed them and the summary claimed a clean scan.
mkdir -p "$work/connected/debug/flavors/obtainium" "$work/flaky-attempt-1"
cat > "$work/connected/debug/flavors/obtainium/TEST-com.example.LoginListDetailEditTest.xml" <<'XML'
<?xml version="1.0" encoding="UTF-8"?>
<testsuite name="com.example.LoginListDetailEditTest">
  <testcase classname="com.example.LoginListDetailEditTest" name="loginThenListDetailEditThenListRefresh">
    <failure message="java.lang.AssertionError: expected the renamed row">
java.lang.AssertionError: expected the renamed row
	at com.example.LoginListDetailEditTest.loginThenListDetailEditThenListRefresh(LoginListDetailEditTest.kt:40)
    </failure>
  </testcase>
  <testcase classname="com.example.LoginListDetailEditTest" name="aPassingTest" />
</testsuite>
XML

cat > "$work/flaky-attempt-1/TEST-com.example.QueueTest.xml" <<'XML'
<?xml version="1.0" encoding="UTF-8"?>
<testsuite name="com.example.QueueTest">
  <testcase classname="com.example.QueueTest" name="queueWhileOffline">
    <error message="java.net.ConnectException: connection refused">
java.net.ConnectException: connection refused
	at com.example.QueueTest.queueWhileOffline(QueueTest.kt:99)
    </error>
  </testcase>
</testsuite>
XML

out="$(python3 "$REPORT" "$work/connected" "$work/flaky-attempt-1")"
check "nested connected failure is named with its first line" \
  'com.example.LoginListDetailEditTest#loginThenListDetailEditThenListRefresh: java.lang.AssertionError: expected the renamed row' \
  "aPassingTest" "$out"
check "preserved first-attempt error is named too" \
  'com.example.QueueTest#queueWhileOffline: java.net.ConnectException: connection refused' \
  "" "$out"
check "summary heading is present" "## Failing instrumented tests" "" "$out"

# Same testcase in both roots is reported once.
cp "$work/flaky-attempt-1/TEST-com.example.QueueTest.xml" "$work/connected/debug/flavors/obtainium/"
out="$(python3 "$REPORT" "$work/connected" "$work/flaky-attempt-1")"
count="$(grep -cF 'com.example.QueueTest#queueWhileOffline:' <<<"$out")"
if [ "$count" -eq 1 ]; then
  pass=$((pass + 1))
  echo "PASS: duplicate testcase across roots is reported once"
else
  fail=$((fail + 1))
  echo "FAIL: duplicate testcase reported $count times"
fi

# Missing results and malformed XML are warnings, never a non-zero exit.
out="$(python3 "$REPORT" "$work/does-not-exist")"
rc=$?
if [ "$rc" -eq 0 ]; then
  pass=$((pass + 1))
  echo "PASS: a missing results directory exits 0"
else
  fail=$((fail + 1))
  echo "FAIL: a missing results directory exited $rc"
fi
check "missing results directory warns" "no instrumented JUnit XML found" "" "$out"

printf '<testsuite><testcase' > "$work/broken.xml"
out="$(python3 "$REPORT" "$work/broken.xml")"
rc=$?
if [ "$rc" -eq 0 ]; then
  pass=$((pass + 1))
  echo "PASS: malformed XML exits 0"
else
  fail=$((fail + 1))
  echo "FAIL: malformed XML exited $rc"
fi
check "malformed XML warns" "could not parse" "" "$out"

# A run with no failures says so.
mkdir -p "$work/clean"
cat > "$work/clean/TEST-clean.xml" <<'XML'
<?xml version="1.0" encoding="UTF-8"?>
<testsuite name="com.example.CleanTest">
  <testcase classname="com.example.CleanTest" name="passes" />
</testsuite>
XML
out="$(python3 "$REPORT" "$work/clean")"
check "clean run reports no failures" "No failing instrumented test cases found." "" "$out"

echo
echo "report-failing-instrumented-tests tests: ${pass} passed, ${fail} failed"
[ "$fail" -eq 0 ]
