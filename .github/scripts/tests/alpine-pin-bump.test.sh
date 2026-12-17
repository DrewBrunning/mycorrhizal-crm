#!/usr/bin/env bash
#
# Tests for ../alpine-pin-bump.sh.
#
# The script rewrites `pkg=version` pins in a Dockerfile's `RUN apk add` block
# to whatever the final stage's base image currently indexes. `docker` is
# replaced with a shim that records the image it was asked to run and answers
# `apk search -e` from a canned index, so the tests need no network.

# SC2319: `rc=$?` deliberately captures the status of the preceding `[ ... ]` test.
# shellcheck disable=SC2319
set -u

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SCRIPT="$SCRIPT_DIR/../alpine-pin-bump.sh"

WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

cat >"$WORK/docker" <<'SHIM'
#!/usr/bin/env bash
# args: run --rm --platform P --pull never --user root --entrypoint sh IMAGE -c SCRIPT sh ARG...
# Logs "<platform> <image>" per call. The index is $FAKE_INDEX.<platform with
# / as _> when that file exists, else $FAKE_INDEX. Index lines are
# "<pkg>-<version>" (a package; repeat a pkg to list more than one version,
# newest first) or "<virtual>><pkg>-<version>" (a virtual name that package
# provides).
# Search mode (SCRIPT has no `apk add`): prints "<name> <newest> <all...>" per
# ARG, like the in-container loop does; empty when nothing matches.
# Install mode (`apk add`): ARGs are pins; exits 1 naming the first pin the
# index cannot satisfy.
platform="" image="" script=""
while [ $# -gt 0 ]; do
  case "$1" in
    --platform) platform="$2"; shift 2 ;;
    --pull|--user|--entrypoint) shift 2 ;;
    -c) script="$2"; shift 3; break ;;
    run|--rm) shift ;;
    *) image="$1"; shift ;;
  esac
done
printf '%s %s\n' "$platform" "$image" >>"$FAKE_DOCKER_LOG"
[ -z "${FAKE_DOCKER_FAIL:-}" ] || exit 7
index="$FAKE_INDEX.${platform//\//_}"
[ -f "$index" ] || index="$FAKE_INDEX"
entries() { # every "<pkg>-<version>" entry matching name $1
  grep -E "^$1-[0-9]" "$index"
  grep "^$1>" "$index" | cut -d'>' -f2
}
case "$script" in
  *"apk add"*)
    for pin in "$@"; do
      n="${pin%%=*}" v="${pin#*=}"
      entries "$n" | grep -qE -- "-$v\$" && continue
      echo "ERROR: unable to select packages:"
      echo "  $n-x: breaks: world[$pin]"
      exit 1
    done
    ;;
  *)
    for n in "$@"; do
      all="$(entries "$n" | tr '\n' ' ')"
      printf '%s %s %s\n' "$n" "${all%% *}" "$all"
    done
    ;;
esac
SHIM
chmod +x "$WORK/docker"

export ALPINE_PIN_BUMP_DOCKER="$WORK/docker"
cat >"$WORK/pull" <<'SHIM'
#!/usr/bin/env bash
printf 'pull %s\n' "$*" >>"$FAKE_DOCKER_LOG"
SHIM
chmod +x "$WORK/pull"
export ALPINE_PIN_BUMP_PULL="$WORK/pull"
unset ALPINE_PIN_BUMP_PLATFORMS
export ALPINE_PIN_BUMP_DATE="2026-11-04"
export FAKE_DOCKER_LOG="$WORK/docker.log"
export FAKE_INDEX="$WORK/index"

pass=0
fail=0

check() { # $1 = name, $2 = condition exit code (0 = pass), $3 = detail
  if [ "$2" -eq 0 ]; then
    pass=$((pass + 1))
    echo "PASS: $1"
  else
    fail=$((fail + 1))
    echo "FAIL: $1 ($3)"
  fi
}

reset() {
  : >"$FAKE_DOCKER_LOG"
  unset FAKE_DOCKER_FAIL
  rm -f "$FAKE_INDEX".*
  printf '%s\n' tzdata-2026f-r0 nginx-1.30.6-r0 zlib-1.3.2-r1 >"$FAKE_INDEX"
}

multiline() {
  cat >"$1" <<'DF'
FROM --platform=$BUILDPLATFORM golang:1.27-alpine@sha256:aaa AS builder
RUN apk add --no-cache git=2.0-r0
FROM alpine:3.24@sha256:bbb
ENV TZ=UTC
RUN apk add --no-cache \
    tzdata=2026e-r0 \
    nginx=1.30.6-r0 \
    zlib=1.3.2-r1 \
    && rm -f /var/log/apk.log
WORKDIR /app
DF
}

# --- stale pin is bumped, others untouched, comment inserted, summary printed
reset
multiline "$WORK/a"
out="$(bash "$SCRIPT" "$WORK/a" 2>&1)"
code=$?
check "exit 0 on bump" "$code" "got $code: $out"
grep -qF "    tzdata=2026f-r0 \\" "$WORK/a"
rc=$?; check "tzdata pin rewritten" "$rc" "$(cat "$WORK/a")"
grep -q 'nginx=1.30.6-r0' "$WORK/a" && grep -q 'zlib=1.3.2-r1' "$WORK/a"
rc=$?; check "current pins untouched" "$rc" "$(cat "$WORK/a")"
grep -q 'ENV TZ=UTC' "$WORK/a"
rc=$?; check "non-apk key=value lines untouched" "$rc" "$(cat "$WORK/a")"
grep -q 'git=2.0-r0' "$WORK/a"
rc=$?; check "earlier stage's apk add untouched" "$rc" "$(cat "$WORK/a")"
[ "$(grep -n 'alpine-pin-bump' "$WORK/a" | cut -d: -f1)" = "$(($(grep -n '^RUN apk add --no-cache \\$' "$WORK/a" | cut -d: -f1) - 1))" ]
rc=$?; check "dated comment sits directly above the final-stage RUN" "$rc" "$(cat "$WORK/a")"
grep -q '2026-11-04 (alpine-pin-bump, automated): tzdata 2026e-r0 -> 2026f-r0' "$WORK/a"
rc=$?; check "comment names the bump" "$rc" "$(cat "$WORK/a")"
printf '%s\n' "$out" | grep -qF "$WORK/a: tzdata 2026e-r0 -> 2026f-r0"
rc=$?; check "summary line on stdout" "$rc" "$out"
[ "$(grep -v '^pull ' "$FAKE_DOCKER_LOG")" = "$(printf '%s\n' 'linux/amd64 alpine:3.24@sha256:bbb' 'linux/arm64 alpine:3.24@sha256:bbb')" ]
rc=$?; check "queries the FINAL stage's image once per published platform, flags stripped" "$rc" "$(cat "$FAKE_DOCKER_LOG")"
[ "$(grep '^pull ' "$FAKE_DOCKER_LOG")" = "$(printf '%s\n' 'pull alpine:3.24@sha256:bbb linux/amd64' 'pull alpine:3.24@sha256:bbb linux/arm64')" ]
rc=$?; check "pulls the image for each platform before running it" "$rc" "$(cat "$FAKE_DOCKER_LOG")"

# --- single-line apk add
reset
cat >"$WORK/b" <<'DF'
FROM alpine:3.24@sha256:bbb
RUN apk add --no-cache tzdata=2026e-r0 zlib=1.3.2-r1
DF
bash "$SCRIPT" "$WORK/b" >/dev/null 2>&1
grep -q 'RUN apk add --no-cache tzdata=2026f-r0 zlib=1.3.2-r1' "$WORK/b"
rc=$?; check "single-line apk add is bumped" "$rc" "$(cat "$WORK/b")"

# --- up to date: byte-identical, silent
reset
multiline "$WORK/c"
sed -i 's/2026e-r0/2026f-r0/' "$WORK/c"
cp "$WORK/c" "$WORK/c.orig"
out="$(bash "$SCRIPT" "$WORK/c" 2>&1)"
cmp -s "$WORK/c" "$WORK/c.orig"
rc=$?; check "no-op leaves file byte-identical" "$rc" "$(diff "$WORK/c.orig" "$WORK/c")"
[ -z "$out" ]
rc=$?; check "no-op prints nothing" "$rc" "$out"

# --- package missing from the index: warn, leave pin, exit 0
reset
printf '%s\n' nginx-1.30.6-r0 zlib-1.3.2-r1 >"$FAKE_INDEX"
multiline "$WORK/d"
cp "$WORK/d" "$WORK/d.orig"
out="$(bash "$SCRIPT" "$WORK/d" 2>&1)"
code=$?
cmp -s "$WORK/d" "$WORK/d.orig"
rc=$?; check "package absent from index keeps its pin" "$rc" "$(diff "$WORK/d.orig" "$WORK/d")"
[ "$code" -eq 0 ] && printf '%s\n' "$out" | grep -q 'WARNING.*tzdata'
rc=$?; check "absent package warns, exits 0" "$rc" "code=$code out=$out"

# --- a virtual name resolves to the package that provides it
reset
printf '%s\n' 'libc6-compat>gcompat-1.1.0-r5' libssl3-extra-9.9-r0 libssl3-3.5.9-r0 >"$FAKE_INDEX"
cat >"$WORK/e" <<'DF'
FROM alpine:3.24@sha256:bbb
RUN apk add --no-cache libc6-compat=1.1.0-r4 libssl3=3.5.8-r0
DF
bash "$SCRIPT" "$WORK/e" >/dev/null 2>&1
grep -q 'libc6-compat=1.1.0-r5 libssl3=3.5.9-r0' "$WORK/e"
rc=$?; check "virtual provides and prefix-sharing names resolve exactly" "$rc" "$(cat "$WORK/e")"

# --- docker failure surfaces as a non-zero exit
reset
multiline "$WORK/f"
FAKE_DOCKER_FAIL=1 bash "$SCRIPT" "$WORK/f" >/dev/null 2>&1
code=$?
[ "$code" -ne 0 ]
rc=$?; check "docker failure fails the script" "$rc" "exit $code"

# --- a Dockerfile with no apk add is skipped without touching docker
reset
printf 'FROM alpine:3.24@sha256:bbb\nRUN echo hi\n' >"$WORK/g"
bash "$SCRIPT" "$WORK/g" >/dev/null 2>&1
code=$?
[ "$code" -eq 0 ] && [ ! -s "$FAKE_DOCKER_LOG" ]
rc=$?; check "no apk add: exit 0, docker not called" "$rc" "code=$code log=$(cat "$FAKE_DOCKER_LOG")"

# --- 2026-12-16 (PR #3792 / v1.9.0 build-candidate): x86_64 has busybox r34,
# aarch64 still has only r32 and the pin is r32. The old pin still installs on
# arm64 but is gone from amd64, so no single pin works: hold it and report the
# split on stdout (it goes into the PR body).
reset
printf '%s\n' busybox-1.37.0-r34 zlib-1.4-r0 >"$FAKE_INDEX.linux_amd64"
printf '%s\n' busybox-1.37.0-r32 zlib-1.4-r0 >"$FAKE_INDEX.linux_arm64"
printf 'FROM alpine:3.24@sha256:bbb\nRUN apk add --no-cache zlib=1.3-r0 busybox=1.37.0-r32\n' >"$WORK/h"
out="$(bash "$SCRIPT" "$WORK/h" 2>"$WORK/h.err")"
code=$?
grep -q 'busybox=1.37.0-r32' "$WORK/h" && ! grep -q 'busybox=1.37.0-r34' "$WORK/h"
rc=$?; check "arches disagree: pin is left alone" "$rc" "$(cat "$WORK/h")"
grep -q 'zlib=1.4-r0' "$WORK/h" && grep -q 'automated): zlib 1.3-r0 -> 1.4-r0\.' "$WORK/h"
rc=$?; check "arches disagree on one pin: the pin they agree on still bumps" "$rc" "$(cat "$WORK/h")"
[ "$code" -eq 0 ] && printf '%s\n' "$out" | grep -qF "$WORK/h: busybox held at 1.37.0-r32: platforms split (linux/amd64 has 1.37.0-r34, linux/arm64 has 1.37.0-r32); 1.37.0-r32 is gone from linux/amd64, so no single pin installs on every platform yet"
rc=$?; check "split pin is reported on stdout" "$rc" "code=$code out=$out"
grep -q 'WARNING.*busybox.*linux/amd64 has 1.37.0-r34, linux/arm64 has 1.37.0-r32' "$WORK/h.err"
rc=$?; check "split pin logs why on stderr" "$rc" "$(cat "$WORK/h.err")"

# --- the arches disagree but the current pin still installs on both (the
# amd64 index carries the old version alongside the new one): hold it quietly,
# no split line, a log line on stderr.
reset
printf '%s\n' busybox-1.37.0-r34 busybox-1.37.0-r32 >"$FAKE_INDEX.linux_amd64"
printf '%s\n' busybox-1.37.0-r32 >"$FAKE_INDEX.linux_arm64"
printf 'FROM alpine:3.24@sha256:bbb\nRUN apk add --no-cache busybox=1.37.0-r32\n' >"$WORK/i"
cp "$WORK/i" "$WORK/i.orig"
out="$(bash "$SCRIPT" "$WORK/i" 2>"$WORK/i.err")"
cmp -s "$WORK/i" "$WORK/i.orig" && [ -z "$out" ]
rc=$?; check "arches disagree, old pin installs everywhere: held, nothing on stdout" "$rc" "out=$out $(diff "$WORK/i.orig" "$WORK/i")"
grep -q 'busybox.*pin left at 1.37.0-r32.*still installs on every platform' "$WORK/i.err"
rc=$?; check "held-but-installable pin logs why on stderr" "$rc" "$(cat "$WORK/i.err")"

# --- a package one platform's index lacks entirely is not bumped
reset
printf '%s\n' tzdata-2026f-r0 >"$FAKE_INDEX.linux_amd64"
printf '%s\n' nginx-1.30.6-r0 >"$FAKE_INDEX.linux_arm64"
printf 'FROM alpine:3.24@sha256:bbb\nRUN apk add --no-cache tzdata=2026e-r0\n' >"$WORK/j"
bash "$SCRIPT" "$WORK/j" >/dev/null 2>"$WORK/j.err"
grep -q 'tzdata=2026e-r0' "$WORK/j" && grep -q 'WARNING.*tzdata.*linux/arm64' "$WORK/j.err"
rc=$?; check "package missing on one platform keeps its pin and names the platform" "$rc" "$(cat "$WORK/j") $(cat "$WORK/j.err")"

# --- ALPINE_PIN_BUMP_PLATFORMS overrides the platform list
reset
printf 'FROM alpine:3.24@sha256:bbb\nRUN apk add --no-cache tzdata=2026e-r0\n' >"$WORK/k"
ALPINE_PIN_BUMP_PLATFORMS="linux/riscv64" bash "$SCRIPT" "$WORK/k" >/dev/null 2>&1
[ "$(grep -v '^pull ' "$FAKE_DOCKER_LOG")" = "linux/riscv64 alpine:3.24@sha256:bbb" ]
rc=$?; check "ALPINE_PIN_BUMP_PLATFORMS overrides the platforms" "$rc" "$(cat "$FAKE_DOCKER_LOG")"

# --- the default platform list is the one the images are published for.
# A new platform in docker-publish.yml / release-validate.yml must be added to
# the script too, or the bump could again pick a pin one platform lacks.
REPO_ROOT="$SCRIPT_DIR/../../.."
want="$(grep -m1 -oP '^ALPINE_PIN_BUMP_PLATFORMS_DEFAULT="\K[^"]+' "$SCRIPT" | tr ' ' ',')"
for wf in docker-publish.yml release-validate.yml; do
  got="$(grep -oP '^\s*platforms:\s*\K\S+' "$REPO_ROOT/.github/workflows/$wf" | sort -u)"
  [ -n "$want" ] && [ "$got" = "$want" ]
  rc=$?; check "default platforms match $wf's published platforms" "$rc" "script=$want $wf=$got"
done

# --- --check installs every pin on every platform and passes when all install
reset
printf '%s\n' tzdata-2026f-r0 'libc6-compat>gcompat-1.1.0-r5' >"$FAKE_INDEX"
printf 'FROM golang:1@sha256:aaa AS b\nRUN apk add git=1-r0\nFROM alpine:3.24@sha256:bbb\nRUN apk add --no-cache tzdata=2026f-r0 libc6-compat=1.1.0-r5\n' >"$WORK/l"
cp "$WORK/l" "$WORK/l.orig"
out="$(bash "$SCRIPT" --check "$WORK/l" 2>&1)"
code=$?
[ "$code" -eq 0 ] && cmp -s "$WORK/l" "$WORK/l.orig"
rc=$?; check "--check passes when every pin installs on every platform, file untouched" "$rc" "code=$code out=$out"
printf '%s\n' "$out" | grep -qF "OK: $WORK/l: tzdata=2026f-r0 libc6-compat=1.1.0-r5 install on linux/amd64" &&
  printf '%s\n' "$out" | grep -qF "OK: $WORK/l: tzdata=2026f-r0 libc6-compat=1.1.0-r5 install on linux/arm64"
rc=$?; check "--check reports each platform" "$rc" "$out"

# --- --check fails when a pin is missing on one platform (the #3792 merge)
reset
printf '%s\n' busybox-1.37.0-r34 >"$FAKE_INDEX.linux_amd64"
printf '%s\n' busybox-1.37.0-r32 >"$FAKE_INDEX.linux_arm64"
printf 'FROM alpine:3.24@sha256:bbb\nRUN apk add --no-cache busybox=1.37.0-r34\n' >"$WORK/m"
out="$(bash "$SCRIPT" --check "$WORK/m" 2>&1)"
code=$?
[ "$code" -ne 0 ] && printf '%s\n' "$out" | grep -q "^::error file=$WORK/m::.*busybox=1.37.0-r34.*linux/arm64"
rc=$?; check "--check fails naming the platform a pin does not install on" "$rc" "code=$code out=$out"
printf '%s\n' "$out" | grep -qF "OK: $WORK/m: busybox=1.37.0-r34 install on linux/amd64"
rc=$?; check "--check still checks every platform after a failure" "$rc" "$out"

echo "passed=$pass failed=$fail"
[ "$fail" -eq 0 ]
