#!/usr/bin/env bash
#
# Tests for ../go-mod-download-retry.sh (issues #3334/#3336).
#
# What these pin: a transient module-proxy failure is retried (loudly) and the
# step then succeeds, while a download that keeps failing still fails the step
# after the attempt budget. `go` is a stub on PATH that fails its first
# $FAIL_UNTIL calls and records every invocation.

set -u

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SCRIPT="$SCRIPT_DIR/../go-mod-download-retry.sh"

pass=0
fail=0

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
mkdir -p "$work/bin"

cat > "$work/bin/go" <<'STUB'
#!/usr/bin/env bash
echo "go $*" >> "$GO_LOG"
count=0
if [ -f "$GO_COUNTER" ]; then
  count="$(cat "$GO_COUNTER")"
fi
count=$((count + 1))
echo "$count" > "$GO_COUNTER"
if [ "$count" -le "${FAIL_UNTIL:-0}" ]; then
  exit 1
fi
exit 0
STUB
chmod +x "$work/bin/go"

# scenario NAME WANT_RC WANT_CALLS WANT_SUBSTRING -- ENV=VAL...
scenario() {
  local name="$1" want_rc="$2" want_calls="$3" want_out="$4"
  shift 5
  : > "$work/go.log"
  : > "$work/count"
  local out rc calls
  out="$(env PATH="$work/bin:$PATH" GO_LOG="$work/go.log" GO_COUNTER="$work/count" \
    GO_MOD_DOWNLOAD_DELAY_SECONDS=0 "$@" bash "$SCRIPT" 2>&1)"
  rc=$?
  calls="$(wc -l < "$work/go.log")"
  if [ "$rc" -eq "$want_rc" ] && [ "$calls" -eq "$want_calls" ] && grep -qF -- "$want_out" <<<"$out"; then
    pass=$((pass + 1))
    echo "PASS: $name"
  else
    fail=$((fail + 1))
    echo "FAIL: $name (rc=$rc want=$want_rc, calls=$calls want=$want_calls, want '$want_out')"
    printf '    | %s\n' "${out//$'\n'/$'\n    | '}"
  fi
}

scenario "a green download is one call and no warning" 0 1 "" -- FAIL_UNTIL=0
scenario "one transient proxy failure is retried and the step passes" 0 2 \
  "::warning::go mod download attempt 1 failed" -- FAIL_UNTIL=1
scenario "a download that keeps failing still fails the step" 1 3 \
  "::error::go mod download failed after 3 attempt(s)" -- FAIL_UNTIL=99
scenario "the attempt budget is configurable" 1 2 \
  "after 2 attempt(s)" -- FAIL_UNTIL=99 GO_MOD_DOWNLOAD_ATTEMPTS=2
scenario "a non-positive attempt budget is a usage error, not a download" 2 0 \
  "must be a positive integer" -- GO_MOD_DOWNLOAD_ATTEMPTS=0

echo "$pass passed, $fail failed"
[ "$fail" -eq 0 ]
