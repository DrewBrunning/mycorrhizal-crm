#!/usr/bin/env bash
# COMPAT-02 (issue #473): assert that a device one API level BELOW the app's
# declared minSdk (26) refuses to install the debug APK outright, and does so
# with the comprehensible INSTALL_FAILED_OLDER_SDK error rather than some
# opaque failure. Proves the minSdk declaration reaches the merged manifest and
# is enforced by PackageManager -- not that Android itself works.
#
# Invoked from android-tests.yml's `android-below-min-sdk` job, inside the
# reactivecircus/android-emulator-runner `script:`. That action runs each
# physical line of an inline script in its own shell, so a multi-line inline
# script cannot share `$apk` or a `set +e` across lines -- hence a real script
# file here, where `set -e`, the APK lookup and the control flow all live in
# one process.
set -euo pipefail

# Issue #1133: AGP nests APK outputs as apk/<flavor>/<buildType>/; the job
# assembles the gold-standard obtainium debug variant.
apk_dir="${GITHUB_WORKSPACE:-.}/android/app/build/outputs/apk/obtainium/debug"
apk="$(find "$apk_dir" -name '*.apk' | head -n1)"
if [ -z "$apk" ]; then
  echo "::error::no debug APK under $apk_dir -- did :app:assembleObtainiumDebug run?"
  exit 1
fi
echo "Installing $apk on an API 24 (below minSdk 26) emulator..."

# Issue #3335: `adb install` against a wedged emulator can block forever. The
# job's 30-minute timeout then marks the whole release rehearsal `cancelled`
# with no useful failure. Bound the install so a wedged device fails the job
# quickly and names the real cause.
install_timeout="${ADB_INSTALL_TIMEOUT_SECONDS:-180}"
set +e
output="$(timeout --signal=KILL "$install_timeout" adb install "$apk" 2>&1)"
status=$?
set -e
echo "$output"

if [ "$status" -eq 124 ] || [ "$status" -eq 137 ]; then
  echo "::error::adb install did not return within ${install_timeout}s -- the API 24 emulator is unresponsive, not a minSdk verdict"
  exit 1
fi
if [ "$status" -eq 0 ]; then
  echo "::error::apk installed successfully on API 24 -- minSdk 26 is no longer enforced, or this job stopped testing it"
  exit 1
fi
if ! printf '%s\n' "$output" | grep -qi 'OLDER_SDK'; then
  echo "::error::install failed as expected but not with the comprehensible INSTALL_FAILED_OLDER_SDK error: $output"
  exit 1
fi
echo "OK: install failed clearly (INSTALL_FAILED_OLDER_SDK)."
