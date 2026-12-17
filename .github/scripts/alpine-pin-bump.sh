#!/usr/bin/env bash
#
# Bump the exact `pkg=version` pins in each Dockerfile's `RUN apk add` block to
# the version the Dockerfile's final-stage base image currently indexes on
# EVERY platform the images are published for.
#
# Alpine publishes a new package version and prunes the old one from the index
# at the same moment, so a pin that was valid yesterday fails every cold build
# today ("breaks: world[...]", issues #1062/#1131). The pins are deliberately
# exact (hadolint DL3018), so the fix is always a bump; this script makes that
# bump mechanical and is run on a schedule by alpine-pin-bump.yml, which opens
# the PR.
#
# Alpine's per-arch builders do not publish in lockstep: on 2026-12-16 x86_64
# had busybox 1.37.0-r34 while aarch64 still had only r32, so an x86_64-only
# query bumped to a pin arm64 could not install (PR #3792), and the v1.9.0
# multi-arch build-candidate failed. So the index is queried once per platform
# (`docker run --platform`, QEMU on an amd64 runner) and a pin only moves when
# every platform agrees on the new version.
#
# Usage: alpine-pin-bump.sh Dockerfile...
#        alpine-pin-bump.sh --check Dockerfile...
#
# Bump mode: for every pin that moved it rewrites the pin in place, inserts a
# dated comment directly above the RUN line, and prints
# `<file>: <pkg> <old> -> <new>` on stdout. Silent and byte-identical when
# nothing moved. A package some platform's index does not list (or whose
# search comes back empty) is warned about on stderr and left alone (the cold
# build fails loudly on it, which needs a human). When the platforms disagree
# the pin is left alone with a stderr line; if the current pin is also gone
# from some platform (so no single pin installs everywhere) it prints
# `<file>: <pkg> held at <old>: platforms split (...)` on stdout, for the PR
# body. Base-image digests are not touched.
#
# Check mode (--check): runs the final stage's `apk add` of exactly the pinned
# packages, cold, in the final-stage base image on every platform, and exits 1
# (with an ::error:: annotation per failure) if any platform cannot install
# them. Files are not modified.
#
# The base image is pulled through docker-pull-retry.sh (registry rate limits,
# #1550). ALPINE_PIN_BUMP_PLATFORMS (space-separated) overrides the platforms;
# the default must equal the `platforms:` the images publish
# (docker-publish.yml, release-validate.yml; the test enforces it).
# ALPINE_PIN_BUMP_DOCKER, ALPINE_PIN_BUMP_PULL and ALPINE_PIN_BUMP_DATE
# override the docker binary, the pull helper and the comment date (for tests).

set -euo pipefail

DOCKER="${ALPINE_PIN_BUMP_DOCKER:-docker}"
TODAY="${ALPINE_PIN_BUMP_DATE:-$(date -u +%F)}"
PULL="${ALPINE_PIN_BUMP_PULL:-$(dirname "${BASH_SOURCE[0]}")/docker-pull-retry.sh}"
ALPINE_PIN_BUMP_PLATFORMS_DEFAULT="linux/amd64 linux/arm64"
read -r -a PLATFORMS <<<"${ALPINE_PIN_BUMP_PLATFORMS:-$ALPINE_PIN_BUMP_PLATFORMS_DEFAULT}"

MODE=bump
if [ "${1:-}" = "--check" ]; then
  MODE=check
  shift
fi

# Image ref of the last FROM line, with --platform=... style flags and `AS x`
# dropped.
final_image() {
  awk '
    /^FROM[[:space:]]/ {
      img = ""
      for (i = 2; i <= NF; i++) {
        if ($i ~ /^--/) continue
        img = $i
        break
      }
    }
    END { print img }
  ' "$1"
}

# "<line-number> <pkg=version ...>" for the final `RUN apk add` block (the
# first line of the block and every pin in it, across `\` continuations).
apk_block() {
  awk '
    /^FROM[[:space:]]/ { start = 0; pins = "" ; inblock = 0 }
    /^RUN[[:space:]]+apk[[:space:]]+add[[:space:]]/ { start = NR; inblock = 1 }
    inblock {
      for (i = 1; i <= NF; i++) {
        if ($i ~ /^[a-z0-9][a-z0-9._+-]*=[A-Za-z0-9._~-]+$/) pins = pins " " $i
      }
      if ($0 !~ /\\[[:space:]]*$/) inblock = 0
    }
    END { if (start) print start pins }
  ' "$1"
}

escape_re() { printf '%s' "$1" | sed 's/[][\.*^$+/]/\\&/g'; }

# Run a shell snippet as root in $image for platform $1 (after pulling that
# platform's image; `--pull never` so no second, unretried pull happens).
in_image() {
  local platform="$1"
  shift
  "$PULL" "$image" "$platform"
  "$DOCKER" run --rm --platform "$platform" --pull never --user root --entrypoint sh "$image" -c "$@"
}

# Version ("1.37.0-r34") of an `apk search` entry ("busybox-1.37.0-r34").
entry_version() {
  [[ "$1" =~ -([0-9][^-]*-r[0-9]+)$ ]] && printf '%s' "${BASH_REMATCH[1]}"
}

status=0
for file in "$@"; do
  block="$(apk_block "$file")"
  [ -n "$block" ] || continue
  run_line="${block%% *}"
  read -r -a pins <<<"${block#* }"

  image="$(final_image "$file")"

  if [ "$MODE" = check ]; then
    for platform in "${PLATFORMS[@]}"; do
      # shellcheck disable=SC2016 # runs inside the container; $@ must not expand here
      if out="$(in_image "$platform" 'apk add --no-cache "$@" 2>&1' sh "${pins[@]}")"; then
        echo "OK: $file: ${pins[*]} install on $platform"
      else
        status=1
        echo "::error file=$file::${pins[*]} do not install on $platform (Alpine's $platform index lacks a pinned version):"
        printf '%s\n' "$out"
      fi
    done
    continue
  fi

  names=()
  for pin in "${pins[@]}"; do names+=("${pin%%=*}"); done

  # Per platform, one line per name: "<name> <newest> <every version...>"
  # (`apk search -e` and `apk search -e -a`). The match can be a different
  # package than the one named (libc6-compat is provided by gcompat, whose
  # version it tracks).
  declare -A newest=() has=()
  for platform in "${PLATFORMS[@]}"; do
    # shellcheck disable=SC2016 # the loop runs inside the container; $@/$n must not expand here
    index="$(in_image "$platform" \
      'apk update >/dev/null && for n in "$@"; do printf "%s %s %s\n" "$n" "$(apk search -e "$n" | head -n1)" "$(apk search -e -a "$n" | tr "\n" " ")"; done' \
      sh "${names[@]}")"
    while read -r queried top rest; do
      [ -n "$queried" ] || continue
      newest["$platform $queried"]="$(entry_version "${top:-}" || true)"
      for e in $rest; do
        v="$(entry_version "$e" || true)"
        [ -z "$v" ] || has["$platform $queried $v"]=1
      done
    done <<<"$index"
  done

  changes=()
  for pin in "${pins[@]}"; do
    name="${pin%%=*}"
    old="${pin#*=}"
    new="" missing="" agree=1 seen="" gone=""
    for platform in "${PLATFORMS[@]}"; do
      v="${newest["$platform $name"]:-}"
      if [ -z "$v" ]; then
        missing="$missing $platform"
        continue
      fi
      seen="$seen, $platform has $v"
      if [ -z "$new" ]; then new="$v"; elif [ "$v" != "$new" ]; then agree=0; fi
      [ -n "${has["$platform $name $old"]:-}" ] || gone="$gone, $platform"
    done
    if [ -n "$missing" ]; then
      echo "WARNING: $file: $name is not in $image's index on${missing}; pin left at $old" >&2
      continue
    fi
    if [ "$agree" -eq 0 ]; then
      if [ -n "$gone" ]; then
        echo "WARNING: $file: $name pin left at $old: Alpine's platforms disagree (${seen#, }) and $old is gone from ${gone#, }; no single pin installs on every platform until the lagging arch catches up" >&2
        echo "$file: $name held at $old: platforms split (${seen#, }); $old is gone from ${gone#, }, so no single pin installs on every platform yet"
      else
        echo "$file: $name pin left at $old: Alpine's platforms disagree (${seen#, }); $old still installs on every platform, waiting for them to agree" >&2
      fi
      continue
    fi
    [ "$new" != "$old" ] || continue
    sed -i "s/\\b$(escape_re "$name")=$(escape_re "$old")\\b/$name=$new/" "$file"
    changes+=("$name $old -> $new")
    echo "$file: $name $old -> $new"
  done
  unset newest has

  if [ "${#changes[@]}" -gt 0 ]; then
    joined="$(printf '%s, ' "${changes[@]}")"
    sed -i "${run_line}i # $TODAY (alpine-pin-bump, automated): ${joined%, }. Alpine pruned the old version from the index on every published platform." "$file"
  fi
done
exit "$status"
