#!/usr/bin/env bash
#
# Tests for the run-on-your-own-computer launchers (issue #4391):
# local/mycorrhizal-local.sh, local/mycorrhizal-local.ps1 and the Compose file
# they start. Both launchers go through the same cases against fake `docker`
# and browser commands, so no container is ever started here.
#
# Usage: mycorrhizal-local.test.sh [all|sh|ps1|compose]
#
# The PowerShell cases need `pwsh` and the Compose check needs `docker compose`.
# Without them a local run says SKIP; with CI set, a missing tool is a failure.

set -u

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
LOCAL_DIR="$SCRIPT_DIR/../../local"
what="${1:-all}"

pass=0
fail=0
check() {
  local name="$1" ok="$2" detail="${3:-}"
  if [ "$ok" = 1 ]; then
    pass=$((pass + 1))
    echo "PASS: $name"
  else
    fail=$((fail + 1))
    echo "FAIL: $name ${detail}"
  fi
}
is() { if "$@" >/dev/null 2>&1; then echo 1; else echo 0; fi; }
isnt() { if "$@" >/dev/null 2>&1; then echo 0; else echo 1; fi; }
unavailable() {
  if [ -n "${CI:-}" ]; then
    check "$1" 0 "(required in CI)"
  else
    echo "SKIP: $1 -- NOT RUN"
  fi
}

tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT

fakes="$tmp/fakes"
mkdir -p "$fakes"
cat >"$fakes/docker" <<'EOF'
#!/bin/sh
echo "docker $*" >>"$FAKE_LOG"
case "$*" in
  info) exit "${FAKE_INFO_EXIT:-0}" ;;
  "volume inspect mycorrhizal-local_data") [ "${FAKE_VOLUME:-0}" = 1 ] && exit 0
    echo "Error: no such volume" >&2; exit 1 ;;
  "compose up -d --wait") exit "${FAKE_UP_EXIT:-0}" ;;
  "compose port mycorrhizal 8080") echo "127.0.0.1:${FAKE_PORT:-7300}"; exit 0 ;;
esac
echo "fake docker: unexpected arguments: $*" >&2
exit 99
EOF
for name in xdg-open open; do
  cat >"$fakes/$name" <<EOF
#!/bin/sh
echo "$name \$*" >>"\$FAKE_LOG"
exit "\${FAKE_OPEN_EXIT:-0}"
EOF
done
cat >"$fakes/uname" <<'EOF'
#!/bin/sh
echo "${FAKE_UNAME:-Linux}"
EOF
chmod +x "$fakes"/*

# new_case <name> -- a fresh folder (with a space in its path) holding the launcher.
new_case() {
  case_dir="$tmp/$kind-$1/my folder"
  mkdir -p "$case_dir"
  cp "$LOCAL_DIR/mycorrhizal-local.$kind" "$case_dir/" 2>/dev/null
  log="$tmp/$kind-$1/log"
  : >"$log"
}

# run_launcher [VAR=value ...] -- run it from a different working directory.
run_launcher() {
  local cmd
  if [ "$kind" = sh ]; then
    cmd=(sh "$case_dir/mycorrhizal-local.sh")
  else
    cmd=(pwsh -NoProfile -NonInteractive -File "$case_dir/mycorrhizal-local.ps1")
  fi
  (cd "$tmp" && env PATH="$fakes:$PATH" FAKE_LOG="$log" "$@" "${cmd[@]}") >"$tmp/out" 2>&1
  status=$?
}

# Start-Process returns before the browser command has run.
logged() {
  for _ in 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16 17 18 19 20; do
    grep -qE -- "$1" "$log" && return 0
    [ "$kind" = sh ] && return 1
    sleep 0.25
  done
  return 1
}
browser_opened() { logged '^(xdg-open|open) '; }
never_opened() {
  [ "$kind" = ps1 ] && sleep 1
  ! grep -qE '^(xdg-open|open) ' "$log"
}
said() { grep -qiF -- "$1" "$tmp/out"; }
key_bytes() { sed -n 's/^JWT_SECRET_KEY=//p' "$case_dir/.env" | tr -d '\r' | base64 -d | wc -c; }
out() { tr '\n' ' ' <"$tmp/out"; }

launcher_cases() {
  kind="$1"

  new_case stopped
  run_launcher FAKE_INFO_EXIT=1
  check "$kind: Docker not running exits 1" "$(is test "$status" = 1)" "status=$status $(out)"
  check "$kind: Docker not running is explained" "$(is said "Docker is not running")" "$(out)"
  check "$kind: Docker not running links the install page" "$(is said "https://docs.docker.com/")" "$(out)"
  check "$kind: Docker not running writes no .env" "$(isnt test -e "$case_dir/.env")"
  check "$kind: Docker not running starts nothing" "$(isnt grep -q "compose up" "$log")"

  new_case first
  run_launcher
  check "$kind: first run succeeds" "$(is test "$status" = 0)" "status=$status $(out)"
  check "$kind: first run creates .env" "$(is test -s "$case_dir/.env")"
  check "$kind: key is 32 bytes of base64" "$(is test "$(key_bytes)" = 32)" "bytes=$(key_bytes)"
  check "$kind: .env starts with the key, no byte order mark" \
    "$(is test "$(head -c 15 "$case_dir/.env")" = "JWT_SECRET_KEY=")"
  if [ "$kind" = sh ]; then
    check "sh: .env is readable only by its owner" \
      "$(is test "$(stat -c %a "$case_dir/.env")" = 600)" "mode=$(stat -c %a "$case_dir/.env")"
  fi
  check "$kind: first run starts and waits for the app" "$(is grep -qx "docker compose up -d --wait" "$log")"
  check "$kind: first run opens the browser at localhost" \
    "$(is logged '^xdg-open http://localhost:7300/?$')" "$(tr '\n' ' ' <"$log")"
  check "$kind: the address is printed" "$(is said "http://localhost:7300")" "$(out)"
  first_key="$(cat "$case_dir/.env")"

  # Second run: the volume exists now, and the user added a setting.
  echo "REMINDER_TIMEZONE=Europe/Berlin" >>"$case_dir/.env"
  before="$(cat "$case_dir/.env")"
  : >"$log"
  run_launcher FAKE_VOLUME=1
  check "$kind: second run succeeds" "$(is test "$status" = 0)" "status=$status $(out)"
  check "$kind: second run leaves .env unchanged" "$(is test "$(cat "$case_dir/.env")" = "$before")"
  check "$kind: second run opens the browser" "$(is browser_opened)"

  new_case other
  run_launcher
  check "$kind: each install gets its own key" "$(isnt test "$(cat "$case_dir/.env" 2>/dev/null)" = "$first_key")"

  new_case lost
  run_launcher FAKE_VOLUME=1
  check "$kind: lost .env with existing data exits 1" "$(is test "$status" = 1)" "status=$status $(out)"
  check "$kind: lost .env says to restore it from a backup" "$(is said "backup")" "$(out)"
  check "$kind: lost .env creates no new key" "$(isnt test -e "$case_dir/.env")"
  check "$kind: lost .env starts nothing" "$(isnt grep -q "compose up" "$log")"
  check "$kind: lost .env opens no browser" "$(is never_opened)"

  new_case upfail
  run_launcher FAKE_UP_EXIT=1
  check "$kind: a failed start exits 1" "$(is test "$status" = 1)" "status=$status $(out)"
  check "$kind: a failed start opens no browser" "$(is never_opened)"

  new_case port
  run_launcher FAKE_PORT=8123
  check "$kind: a custom port is used in the address" \
    "$(is logged '^xdg-open http://localhost:8123/?$')" "$(tr '\n' ' ' <"$log")"

  if [ "$kind" = sh ]; then
    new_case noopen
    run_launcher FAKE_OPEN_EXIT=3
    check "sh: a browser that cannot be opened is not an error" "$(is test "$status" = 0)" "status=$status"
    check "sh: ... and the address is printed" "$(is said "Open http://localhost:7300")" "$(out)"

    new_case mac
    run_launcher FAKE_UNAME=Darwin
    check "sh: macOS uses open" "$(is logged '^open http://localhost:7300$')" "$(tr '\n' ' ' <"$log")"

    new_case nokey
    mkdir -p "$tmp/badssl"
    printf '#!/bin/sh\nexit 1\n' >"$tmp/badssl/openssl"
    chmod +x "$tmp/badssl/openssl"
    (cd "$tmp" && env PATH="$tmp/badssl:$fakes:$PATH" FAKE_LOG="$log" sh "$case_dir/mycorrhizal-local.sh") >"$tmp/out" 2>&1
    status=$?
    check "sh: a failed key generation exits 1" "$(is test "$status" = 1)" "status=$status $(out)"
    check "sh: ... and leaves no .env behind" "$(isnt test -e "$case_dir/.env")"
    check "sh: ... and starts nothing" "$(isnt grep -q "compose up" "$log")"
  fi
}

compose_cases() {
  local file="$LOCAL_DIR/docker-compose.yml" rendered
  rendered="$(env -u LOCAL_PORT -u IMAGE_TAG JWT_SECRET_KEY=test docker compose --env-file /dev/null -f "$file" config 2>&1)"
  check "compose: config passes" "$(is test $? = 0)" "$rendered"
  check "compose: one port is published" "$(is test "$(grep -c 'published:' <<<"$rendered")" = 1)"
  check "compose: it is bound to 127.0.0.1" "$(is grep -q 'host_ip: 127.0.0.1' <<<"$rendered")"
  check "compose: default port is 7300" "$(is grep -q 'published: "7300"' <<<"$rendered")"
  check "compose: a missing key is refused" \
    "$(isnt env -u JWT_SECRET_KEY docker compose --env-file /dev/null -f "$file" config)"
}

case "$what" in
  all | sh) launcher_cases sh ;;
esac
case "$what" in
  all | ps1)
    if command -v pwsh >/dev/null 2>&1; then
      launcher_cases ps1
    else
      unavailable "PowerShell launcher cases (pwsh not installed)"
    fi
    ;;
esac
case "$what" in
  all | compose)
    if docker compose version >/dev/null 2>&1; then
      compose_cases
    else
      unavailable "Compose file checks (docker compose not available)"
    fi
    ;;
esac

echo "$pass passed, $fail failed"
[ "$fail" = 0 ]
