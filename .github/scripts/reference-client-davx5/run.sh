#!/usr/bin/env bash
# Issue #917: the automated leg of the reference-client interop matrix for
# DAVx5 — "the closest to scriptable" client per
# docs/development/reference-client-matrix.md. Drives a REAL DAVx5 APK
# (sideloaded, not our own instrumented code) through account setup against
# our REAL server via adb + uiautomator, then asserts synced data actually
# landed in Android's real ContactsContract — the same surface a human tester
# would eyeball.
#
# DAVx5 is a Jetpack Compose app with no resource-ids exposed to the
# accessibility tree, so every UI step below locates elements by exact text
# or content-desc via uiautomator's dump, not hardcoded pixel coordinates —
# resilient to minor layout shifts across DAVx5 releases (a version bump
# still requires re-verifying this script, the same way any pinned-version
# bump in this repo does).
#
# Requires: adb on PATH, a booted+unlocked emulator/device already selected
# by adb (this script does not boot one — the caller, typically
# reactivecircus/android-emulator-runner, does that).
#
# Usage:
#   SERVER_URL=http://127.0.0.1:7300 USERNAME=pentest PASSWORD=... \
#     ./run.sh /path/to/davx5.apk
set -euo pipefail

APK_PATH="${1:?usage: run.sh <path-to-davx5.apk>}"
SERVER_URL="${SERVER_URL:-http://127.0.0.1:7300}"
USERNAME="${USERNAME:?USERNAME env var required}"
PASSWORD="${PASSWORD:?PASSWORD env var required}"
PACKAGE="at.bitfire.davdroid"
# Fixed (not mktemp) so a CI step can find and upload this directory as a
# failure-diagnostics artifact after this script exits.
WORKDIR="${DAVX5_WORKDIR:-$(mktemp -d)}"
mkdir -p "$WORKDIR"
DUMP_XML="$WORKDIR/dump.xml"

# Screenshot + UI dump + the app's own logcat, for postmortem diagnosis of a
# step that fails with no single missing element to blame (a slow carousel,
# an unexpected system dialog, a crash). Safe to call multiple times; each
# call overwrites, callers pass a distinct $1 tag to keep multiple failures
# in one run.
capture_failure_diagnostics() {
	local tag="$1"
	adb exec-out screencap -p >"$WORKDIR/failure-$tag.png" 2>/dev/null || true
	cp "$DUMP_XML" "$WORKDIR/failure-dump-$tag.xml" 2>/dev/null || true
	# `-s "$PACKAGE:*"` filters logcat by TAG, but $PACKAGE
	# ("at.bitfire.davdroid") is a package name, not a logcat tag — this
	# always matched nothing and silently produced a 0-byte file (confirmed
	# on a real CI failure, where it left this diagnostic empty for exactly
	# the run that needed it). Dump the tail of the full unfiltered buffer
	# instead: the signal this script actually needs (ANR entries from
	# system_server/ActivityManager, per dismiss_anr_if_present's own
	# comment) doesn't come from the app's own tag anyway.
	adb logcat -d -t 2000 >"$WORKDIR/failure-logcat-$tag.txt" 2>/dev/null || true
}

log() { echo "[davx5-interop] $*" >&2; }

dump_ui() {
	# Best-effort and never fatal. `uiautomator dump` transiently fails right
	# after an app launch on a contended emulator ("could not get idle state";
	# the device was still coming back from `device offline` at boot in the
	# run that exposed this) and `adb pull` can fail on the same flake. Under
	# `set -e` a bare failure here aborted the whole script *before* any
	# caller's poll could exhaust its budget or its own `log ERROR` /
	# capture_failure_diagnostics path ran — observed in run 37920512094:
	# exit ~3.5s into the intro carousel, no `[davx5-interop] ERROR:` line, and
	# an empty /tmp/davx5-diag/ because the diagnostics step found nothing.
	# Retry a couple of times, and always return success so the polling loops
	# (tap_until_visible / wait_for / wait_for_login_fields) keep their
	# wall-clock budget; a dump that is genuinely absent leaves the previous
	# $DUMP_XML in place (or none), which those loops treat as "not found yet".
	local attempt
	for attempt in 1 2 3; do
		if adb shell uiautomator dump /sdcard/dump.xml >/dev/null 2>&1 \
			&& adb pull /sdcard/dump.xml "$DUMP_XML" >/dev/null 2>&1; then
			return 0
		fi
		sleep 1
	done
	return 0
}

# Prints "x y" (tap-able center) for the first node whose text or
# content-desc exactly matches $1, or nothing if not found.
find_center() {
	python3 - "$DUMP_XML" "$1" <<'PY'
import sys, re
import xml.etree.ElementTree as ET

path, target = sys.argv[1], sys.argv[2]
try:
    tree = ET.parse(path)
except (ET.ParseError, FileNotFoundError, OSError):
    # A missing/partial dump (a transient adb/uiautomator failure that
    # dump_ui swallowed) means "not found yet", not a script abort.
    sys.exit(0)
for node in tree.iter("node"):
    if node.get("text") == target or node.get("content-desc") == target:
        b = node.get("bounds")
        x0, y0, x1, y1 = map(int, re.findall(r"-?\d+", b))
        print(f"{(x0 + x1) // 2} {(y0 + y1) // 2}")
        break
PY
}

# Prints "<button><TAB><title>" for how to clear the ANR dialog currently in
# $DUMP_XML, or nothing when there is no ANR dialog. Pure (reads only the
# dump) so the decision is unit-testable without an emulator — see
# .github/scripts/tests/reference-client-davx5.test.sh.
#
# The dialog's title names the wedged process. For an app other than the one
# under test — in practice "Pixel Launcher isn't responding", the recurring
# CI failure under the runner's CPU contention — tapping "Wait" does NOT let
# it recover: a process that is genuinely starved re-ANRs within seconds, so
# every subsequent tap lands on the dialog again and the login-form loop burns
# its whole budget (observed: all 8 attempts, with "Sending oneway calls to
# frozen process" in logcat throughout). "Close app" kills the wedged process
# instead, which clears the dialog for good; the system restarts the component
# if anything still needs it, and DAVx5 — the foreground activity, a different
# process — is unaffected. Reserve "Wait" for DAVx5's own ANR, where closing
# would kill the app under test.
anr_dialog_decision() {
	python3 - "$DUMP_XML" <<'PY'
import sys
import xml.etree.ElementTree as ET

try:
    tree = ET.parse(sys.argv[1])
except (ET.ParseError, FileNotFoundError, OSError):
    # A dump that never landed (or landed partial) means "no dialog", not an
    # abort: anr_dialog_decision is called from an assignment under `set -e`.
    sys.exit(0)
title = ""
has_wait = has_close = False
for node in tree.iter("node"):
    if node.get("resource-id") == "android:id/alertTitle":
        title = node.get("text") or ""
    text = node.get("text") or ""
    if text == "Wait":
        has_wait = True
    elif text == "Close app":
        has_close = True
if "isn't responding" not in title:
    sys.exit(0)
if "DAVx" in title and has_wait:
    print(f"Wait\t{title}")
elif has_close:
    print(f"Close app\t{title}")
elif has_wait:
    print(f"Wait\t{title}")
PY
}

# Diagnostic capture from a real CI failure: an "isn't responding" ANR
# dialog for **Pixel Launcher itself** (not DAVx5), with "Close app" / "Wait"
# buttons, showed up mid-carousel under a resource-starved emulator — pure
# OS-level contention, unrelated to anything DAVx5 or our server does. It
# blocks all input to the app under test until dismissed, so every tap in
# the calling loop silently lands on the dialog instead of the intended
# target. Call after dump_ui in a polling loop; anr_dialog_decision picks the
# button that actually clears the dialog (see its comment).
dismiss_anr_if_present() {
	local decision button title coords
	decision="$(anr_dialog_decision)"
	[ -n "$decision" ] || return 0
	button="${decision%%$'\t'*}"
	title="${decision#*$'\t'}"
	coords="$(find_center "$button")"
	[ -n "$coords" ] || return 0
	log "WARNING: ANR dialog ($title), tapping '$button' to clear it"
	# shellcheck disable=SC2086 # $coords is "x y", split into two adb arguments
	adb shell input tap $coords
	sleep 2
	dump_ui
}

# Taps the element whose text/content-desc exactly matches $1. Fails loudly
# if it isn't on screen — a silent miss (e.g. from a coordinate guess) is
# exactly the class of bug this script exists to avoid.
tap() {
	dump_ui
	dismiss_anr_if_present
	local coords
	coords="$(find_center "$1")"
	if [ -z "$coords" ]; then
		log "ERROR: could not find tappable element with text/content-desc '$1'"
		capture_failure_diagnostics "tap-$1"
		return 1
	fi
	# shellcheck disable=SC2086 # $coords is "x y", split into two adb arguments
	adb shell input tap $coords
	sleep 1
}

# Taps $1 repeatedly until $2 is found on screen (bounded by $3 attempts,
# 1s apart), for the multi-page DAVx5 intro carousel whose page count varies
# with permission/notification state. Does nothing if $2 is already present.
tap_until_visible() {
	local tap_target="$1" wait_for="$2" max_attempts="${3:-10}" attempts=0
	while [ "$attempts" -lt "$max_attempts" ]; do
		dump_ui
		dismiss_anr_if_present
		if [ -n "$(find_center "$wait_for")" ]; then
			return 0
		fi
		local coords
		coords="$(find_center "$tap_target")"
		if [ -n "$coords" ]; then
			# shellcheck disable=SC2086 # $coords is "x y", split into two adb arguments
			adb shell input tap $coords
		fi
		sleep 1
		attempts=$((attempts + 1))
	done
	log "ERROR: '$wait_for' never appeared after tapping '$tap_target' $attempts times"
	capture_failure_diagnostics "tap-until-visible-$wait_for"
	return 1
}

# Polls (no tapping) until $1 is found on screen, bounded by $2 SECONDS of
# wall clock, for waiting out async work (service detection, sync) with no
# button to press in the meantime. The budget is wall-clock, not an attempt
# count: each attempt's own dump_ui (two adb round trips) balloons under the
# emulator contention documented throughout this file, so an attempt-counted
# "80" was really anywhere from 80s to 130s+ and the failure mode was
# unpredictable (see the collection-row comment near the end of this file).
# $3, if set, is a command run once every $4 seconds (default 20) while
# waiting — a nudge (re-tap a tab, refresh the list) for UI that can get
# stuck rather than merely slow. The nudge's own failure is ignored.
wait_for() {
	local wait_for="$1" budget="${2:-20}" nudge="${3:-}" nudge_every="${4:-20}"
	local deadline=$((SECONDS + budget)) next_nudge=$((SECONDS + nudge_every))
	while [ "$SECONDS" -lt "$deadline" ]; do
		dump_ui
		dismiss_anr_if_present
		if [ -n "$(find_center "$wait_for")" ]; then
			return 0
		fi
		if [ -n "$nudge" ] && [ "$SECONDS" -ge "$next_nudge" ]; then
			log "'$wait_for' not on screen yet, nudging: $nudge"
			"$nudge" || true
			next_nudge=$((SECONDS + nudge_every))
		fi
		sleep 1
	done
	log "ERROR: '$wait_for' never appeared after ${budget}s"
	capture_failure_diagnostics "wait-for-$wait_for"
	return 1
}

# tap() for a target that can be briefly absent right after a transition
# (a dump taken just after the previous tap can still show the old screen, or
# an ANR dialog can have covered it). Waits up to $2 seconds (default 30) for
# the element before tapping, instead of failing on the first miss.
tap_when_visible() {
	wait_for "$1" "${2:-30}"
	tap "$1"
}

# Prints one "x y" line per android.widget.EditText node in $DUMP_XML, in
# document order (Base URL, User name, Password on the login screen).
find_edit_text_fields() {
	python3 - "$DUMP_XML" <<'PY'
import sys, re
import xml.etree.ElementTree as ET

try:
    tree = ET.parse(sys.argv[1])
except (ET.ParseError, FileNotFoundError, OSError):
    sys.exit(0)
for node in tree.iter("node"):
    if node.get("class") == "android.widget.EditText":
        b = node.get("bounds")
        x0, y0, x1, y1 = map(int, re.findall(r"-?\d+", b))
        print(f"{(x0 + x1) // 2} {(y0 + y1) // 2}")
PY
}

# Prints the current `text` value of the Nth (0-based, document order)
# android.widget.EditText node in $DUMP_XML, or nothing if there is no such
# node. Used to verify a value actually landed in the field it was meant
# for, not merely that some typing happened somewhere.
edit_text_value_at() {
	python3 - "$DUMP_XML" "$1" <<'PY'
import sys
import xml.etree.ElementTree as ET

path, index = sys.argv[1], int(sys.argv[2])
try:
    tree = ET.parse(path)
except (ET.ParseError, FileNotFoundError, OSError):
    sys.exit(0)
fields = [n for n in tree.iter("node") if n.get("class") == "android.widget.EditText"]
if index < len(fields):
    print(fields[index].get("text") or "")
PY
}

# Polls (no tapping, like wait_for) until 3 EditText fields are on screen,
# bounded by $1 attempts, 1s apart. Diagnostic capture from a real CI
# failure: the login screen's own dump_ui was a single unretried call with
# no dismiss_anr_if_present — an ANR dialog (observed: "Pixel Launcher isn't
# responding", stacked on top of the login form after the carousel/Continue
# taps above already dismissed two others under the same load) hid every
# EditText node from the accessibility tree, and the script failed
# immediately reading a dump it never gave a chance to recover from.
wait_for_login_fields() {
	local max_attempts="${1:-20}" attempts=0
	while [ "$attempts" -lt "$max_attempts" ]; do
		dump_ui
		dismiss_anr_if_present
		mapfile -t FIELD_COORDS < <(find_edit_text_fields)
		if [ "${#FIELD_COORDS[@]}" -ge 3 ]; then
			return 0
		fi
		sleep 1
		attempts=$((attempts + 1))
	done
	log "ERROR: expected 3 login EditText fields (base URL, user name, password), found ${#FIELD_COORDS[@]} after ${attempts}s"
	capture_failure_diagnostics "login-fields"
	return 1
}

# Clears whatever is already in the EditText at document-order index $1 (0 =
# Base URL, 1 = User name, 2 = Password) and types $2 into it. Re-dumps and
# dismisses any ANR dialog immediately before locating the field — every
# other interaction in this script does the same before acting, but the
# three field-fill calls this replaces used to reuse coordinates captured
# once, before any of the three taps. Diagnostic capture from a real CI
# failure: an ANR dialog interposed between two of those blind taps, so the
# password ended up typed into the Base URL field while User name and
# Password were left empty — login was never actually attempted, and the
# script spent its whole budget waiting for a "Finish" screen that could
# never appear. Clears the field first (move to end, then backspace past any
# plausible existing content) so a retry from fill_login_form's outer loop
# can't append onto stray text a previous failed attempt left behind.
type_login_field() {
	local field_index="$1" text="$2"
	dump_ui
	dismiss_anr_if_present
	local coords
	coords="$(find_edit_text_fields | sed -n "$((field_index + 1))p")"
	if [ -z "$coords" ]; then
		log "WARNING: login field #$field_index not on screen"
		return 0
	fi
	# shellcheck disable=SC2086 # $coords is "x y", split into two adb arguments
	adb shell input tap $coords
	sleep 1
	adb shell input keyevent KEYCODE_MOVE_END
	# shellcheck disable=SC2046 # every KEYCODE_DEL is a separate adb argument
	adb shell input keyevent $(printf 'KEYCODE_DEL %.0s' $(seq 1 80))
	adb shell input text "$text"
	sleep 1
}

# Fills the three login EditText fields and verifies the values actually
# landed in the fields they were meant for before returning — Base URL and
# User name are checked for an exact match (both are plain-text fields, so
# this is exactly the check that would have caught the real failure
# described on type_login_field above); Password is only checked for
# non-emptiness since DAVx5 may or may not expose a masked field's real
# value to the accessibility tree. Retries the whole sequence (bounded by
# $1, default 8) rather than a single field, since the failure this guards
# against is cross-field contamination — a per-field check can't detect its
# own value ending up in the WRONG field, only that the intended field looks
# right in isolation.
#
# Diagnostic capture from a real CI failure (run 35148449853, the very first
# run of the verify-and-retry logic above): every one of 4 attempts hit an
# ANR dialog, exhausting a budget of 4 — the captured logcat showed
# "Sending oneway calls to frozen process" throughout, i.e. the emulator's
# app-freezer under sustained resource pressure, not a one-off blip. Doubled
# to 8 to match this file's existing doubling convention for exactly this
# failure mode (see "Next"/"Add account" and "synchronize this collection"
# above).
fill_login_form() {
	local max_attempts="${1:-8}" attempt=0
	while [ "$attempt" -lt "$max_attempts" ]; do
		wait_for_login_fields 20

		type_login_field 0 "$SERVER_URL"
		type_login_field 1 "$USERNAME"
		type_login_field 2 "$PASSWORD"

		# Re-check for an ANR dialog before reading the field values back: a
		# dialog that appeared during the three fills hides every EditText
		# from the accessibility tree, so the verification below would read
		# empty values and fail the attempt even though the text did land.
		# (This was the shape of the 2026-09-26 nightly failure.)
		dump_ui
		dismiss_anr_if_present
		if [ "$(edit_text_value_at 0)" = "$SERVER_URL" ] \
			&& [ "$(edit_text_value_at 1)" = "$USERNAME" ] \
			&& [ -n "$(edit_text_value_at 2)" ]; then
			return 0
		fi
		attempt=$((attempt + 1))
		log "WARNING: login fields did not contain the expected values after filling (attempt $attempt/$max_attempts), retrying"
	done
	log "ERROR: could not fill the login form correctly after $max_attempts attempts"
	capture_failure_diagnostics "fill-login-form"
	return 1
}

log "Installing DAVx5 from $APK_PATH"
adb install -r "$APK_PATH"

log "Granting contacts/calendar/notification permissions up front (skips the in-app permission wizard)"
for perm in READ_CONTACTS WRITE_CONTACTS READ_CALENDAR WRITE_CALENDAR GET_ACCOUNTS POST_NOTIFICATIONS; do
	adb shell pm grant "$PACKAGE" "android.permission.$perm" || true
done

log "Launching DAVx5"
adb shell monkey -p "$PACKAGE" -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1
sleep 3

log "Walking the intro carousel to the account list"
# 15 attempts (each attempt is a full uiautomator dump + pull + a 1s sleep,
# so meaningfully more than 15s of wall clock) was tight enough that this
# step failed 3/3 times on push:main's much larger concurrent CI load while
# passing 3/3 on the lighter-weight pull_request/workflow_dispatch triggers
# — the same emulator, same pinned APK, just slower under load. Doubled to
# match the budget "Finish" below already uses for the same reason.
tap_until_visible "Next" "Add account" 30

log "Starting 'Add account'"
tap_when_visible "Add account"

log "Selecting 'Login with URL and user name' and continuing"
# The tap above only fires the transition; under CI resource contention
# (same class of flake already hardened for the intro carousel and the
# post-account-creation "Finish" step above/below — see their comments) the
# next screen can take longer than tap()'s fixed 1s sleep to render, so a
# dump taken immediately after still shows the previous screen. Wait for the
# target screen first, same pattern as those other steps. Already the
# default-selected radio option once this screen is up, but tap it
# explicitly so this script doesn't depend on that default surviving a
# DAVx5 update.
# 60 attempts, not 20: the intro carousel and this screen arrive slowly on an
# emulator that is itself competing for a busy host (the RC2 flake was a Pixel
# Launcher ANR here -- issue #1174). wait_for dismisses the ANR and keeps
# polling, so the extra headroom is free on a healthy run.
wait_for "Login with URL and user name" 60
tap "Login with URL and user name"
tap_when_visible "Continue"

log "Filling in server URL / username / password"
# The three EditText fields are located by their bounds order (Base URL,
# User name, Password) since Compose text fields carry no stable
# text/content-desc before they're filled in. fill_login_form re-locates and
# re-checks for an ANR dialog before every individual field (not just once
# up front) and verifies the values actually landed correctly — see its own
# comment and type_login_field's for the real CI failure this fixes.
fill_login_form 8

log "Dismissing keyboard and logging in"
adb shell input keyevent KEYCODE_BACK
sleep 1
tap_when_visible "Login"

log "Waiting for service detection to finish"
wait_for "Finish" 30
tap "Finish"

log "Account created. Enabling CardDAV + CalDAV collection sync"
# Diagnostic capture from a real CI failure: switching tabs kicks off an
# async collection-discovery PROPFIND against our server, and the very next
# tap used to fire before that finished — the captured UI dump showed the
# CardDAV tab active with no collection row on screen yet, just the account
# chrome (Synchronize now / Refresh list / Options menu). wait_for is this
# script's existing tool for exactly this ("waiting out async work... with
# no button to press in the meantime") — it just wasn't used here.
#
# 20 attempts wasn't enough under load: a second real CI failure (this one
# past that first race) showed the server-side PROPFIND chain completing
# (every request 207, confirmed from the server's own request log) over a
# minute before the client's collection row ever rendered — each wait_for
# attempt's own dump_ui (two adb round trips) got slow enough under the same
# emulator contention documented elsewhere in this file that 20 attempts
# used up far more than 20 wall-clock seconds and still wasn't enough.
# Doubled to 40 to match this file's existing doubling convention for this
# exact failure mode (see "Next"/"Add account" above).
#
# 40 wasn't enough either: a third real CI failure (issue #1279's sibling
# run, 36408087937) timed out here with the CardDAV tab showing only the
# account chrome, no collection row, ~127s elapsed for a nominal 40s budget
# — the same "dump_ui itself got slow" shape as the second failure, just
# worse. Reproduced the exact PROPFIND chain this step waits on (well-known
# redirect, principal, addressbook-home-set, then a Depth:1 PROPFIND on the
# home-set) by hand against a freshly `pentestseed`-seeded server: it
# returns the "Contacts" address book correctly every time, so this is not a
# server regression -- the client/emulator side is still the bottleneck.
# Doubled again to 80.
# Wall-clock budget with a recovery nudge: if the row hasn't rendered after
# 20s the tab is most likely stuck on a discovery that already finished
# server-side (the server log showed every PROPFIND 207 well before the
# client rendered anything), so bounce to the other tab and back and tap
# "Refresh list" if it's on screen, then keep waiting. Replaces blind budget
# doubling (20 -> 40 -> 80) that never addressed a stuck, as opposed to slow,
# UI. 240s overall; a healthy run returns on the first poll.
COLLECTION_WAIT_SECONDS=240
current_tab=""
nudge_collection_list() {
	local other="CalDAV"
	[ "$current_tab" = "CalDAV" ] && other="CardDAV"
	tap "$other" || true
	tap "$current_tab" || true
	dump_ui
	local refresh
	refresh="$(find_center "Refresh list")"
	# shellcheck disable=SC2086 # $refresh is "x y", split into two adb arguments
	[ -z "$refresh" ] || adb shell input tap $refresh
}
for current_tab in CardDAV CalDAV; do
	tap_when_visible "$current_tab"
	wait_for "synchronize this collection" "$COLLECTION_WAIT_SECONDS" nudge_collection_list 20
	tap "synchronize this collection"
done

log "Triggering a manual sync"
tap "Synchronize now"

log "Verifying synced contacts landed in the real Android ContactsContract"
# Poll rather than a fixed sleep: a real nightly run (issue #2341) counted
# 1 row after 20s while DAVx5 was still mid-sync on a contended emulator.
# Wall-clock budget; a healthy run returns within a few polls.
SYNC_WAIT_SECONDS=180
SYNC_DEADLINE=$((SECONDS + SYNC_WAIT_SECONDS))
while :; do
	CONTACT_COUNT="$(adb shell content query --uri content://com.android.contacts/contacts --projection display_name 2>/dev/null | wc -l)"
	[ "$CONTACT_COUNT" -ge 5 ] && break
	[ "$SECONDS" -ge "$SYNC_DEADLINE" ] && break
	sleep 5
done
log "ContactsContract row count: $CONTACT_COUNT"
if [ "$CONTACT_COUNT" -lt 5 ]; then
	log "ERROR: expected at least 5 synced contacts, found $CONTACT_COUNT — sync did not deliver data to the provider"
	adb exec-out screencap -p >"$WORKDIR/failure-final.png" || true
	exit 1
fi

# Non-ASCII names from the canonical pathological fixture (issue #430) —
# a stronger assertion than a bare row count: proves vCard N/FN round-trip
# through a real client's parser and Android's provider without mangling
# multi-byte / RTL text, not just that "some rows" arrived.
MISSING=0
for name in "王芳" "佐藤直樹" "יעל כהן"; do
	if ! adb shell content query --uri content://com.android.contacts/contacts --projection display_name 2>/dev/null | grep -qF "$name"; then
		log "ERROR: expected contact '$name' not found in ContactsContract after sync"
		MISSING=1
	fi
done
if [ "$MISSING" -ne 0 ]; then
	adb exec-out screencap -p >"$WORKDIR/failure-final.png" || true
	exit 1
fi

# ---------------------------------------------------------------------------
# Write direction (issue #3465 item 5). Everything above proves DAVx5 pulls our
# cards into ContactsContract; this proves an edit and a create made in the
# real Android provider are pushed back and land in our API exactly once.
# ---------------------------------------------------------------------------
API_COOKIE="$WORKDIR/api-cookies.txt"
LOGIN_JSON="$(python3 -c 'import json,sys; print(json.dumps({"identifier": sys.argv[1], "password": sys.argv[2]}))' "$USERNAME" "$PASSWORD")"
api_login() {
	curl -fsS -c "$API_COOKIE" -H 'Content-Type: application/json' -d "$LOGIN_JSON" \
		"$SERVER_URL/api/v1/login" >/dev/null
}
api_get() {
	curl -fsS -b "$API_COOKIE" "$SERVER_URL$1"
}

NEW_PHONE="+493099993465"
NEW_CONTACT_NAME="DAVx5 Write Path"
log "Logging in to our API to verify the write direction"
api_login

# Locate the DAVx5-backed raw contact for Bob Smith, then one of its phone
# data rows. The canonical fixture's Bob has multiple phones, so updating the
# first is unambiguous.
# adb shell joins its arguments and re-parses them on the device, so a --where
# containing spaces must be wrapped in an extra layer of quotes or the device
# shell splits it ("display_name=Bob Smith" -> SQLite syntax error).
query_field() { # <uri> <projection> <where> <field>
	adb shell content query --uri "$1" --projection "$2" --where "\"$3\"" 2>/dev/null \
		| sed -n "s/.*$4=\\([^,}]*\\).*/\\1/p" | head -1
}
BOB_RAW_ID="$(query_field content://com.android.contacts/raw_contacts _id "display_name='Bob Smith'" _id)"
if [ -z "$BOB_RAW_ID" ]; then
	log "ERROR: could not find Bob Smith's raw contact before the write-direction check"
	capture_failure_diagnostics "write-bob-missing"
	exit 1
fi
# Bob's fixture primary phone is +49 30 901820; target that data row so the
# server's primary_phone projection is the one the edit changes.
BOB_PHONE_ROW="$(query_field content://com.android.contacts/data _id "raw_contact_id=$BOB_RAW_ID AND mimetype='vnd.android.cursor.item/phone_v2' AND data1 LIKE '%901820%'" _id)"
if [ -z "$BOB_PHONE_ROW" ]; then
	log "ERROR: could not find a phone data row for Bob Smith"
	capture_failure_diagnostics "write-bob-phone-missing"
	exit 1
fi
log "Updating Bob Smith's phone in ContactsContract to $NEW_PHONE"
adb shell content update --uri "content://com.android.contacts/data/$BOB_PHONE_ROW" \
	--bind "data1:s:$NEW_PHONE" >/dev/null

# Create a brand-new contact in the same DAVx5 account. Android stores a
# contact as a raw_contacts row plus one data row per field, so this inserts
# three rows (raw contact, structured name, phone).
# content query separates projection columns with ":" (a "," is rejected by the
# provider SqlChecker: "Non-token detected", #3640).
ACCOUNT_ROW="$(adb shell content query --uri content://com.android.contacts/raw_contacts \
	--projection account_type:account_name --where "_id=$BOB_RAW_ID" 2>/dev/null | head -1)"
ACCOUNT_TYPE="$(printf '%s' "$ACCOUNT_ROW" | sed -n 's/.*account_type=\([^,}]*\).*/\1/p')"
ACCOUNT_NAME="$(printf '%s' "$ACCOUNT_ROW" | sed -n 's/.*account_name=\([^,}]*\).*/\1/p')"
if [ -z "$ACCOUNT_TYPE" ] || [ -z "$ACCOUNT_NAME" ]; then
	log "ERROR: could not read DAVx5 account from Bob Smith's raw contact: $ACCOUNT_ROW"
	capture_failure_diagnostics "write-account-missing"
	exit 1
fi
log "Inserting '$NEW_CONTACT_NAME' into ContactsContract account $ACCOUNT_TYPE/$ACCOUNT_NAME"
# adb shell re-parses its arguments on the device, so a bind value containing
# spaces must be wrapped in an extra layer of quotes or the device shell splits
# it. Both the account name ("Contacts (pentest) #2", whose parenthesis is a
# syntax error to /system/bin/sh) and the new contact's display name ("DAVx5
# Write Path") carry spaces (#3702, the same class as the --where fix above).
adb shell content insert --uri content://com.android.contacts/raw_contacts \
	--bind "account_type:s:$ACCOUNT_TYPE" --bind "account_name:s:'$ACCOUNT_NAME'" >/dev/null
NEW_RAW_ID="$(adb shell content query --uri content://com.android.contacts/raw_contacts \
	--projection _id --where "\"account_type='$ACCOUNT_TYPE' AND account_name='$ACCOUNT_NAME'\"" 2>/dev/null \
	| sed -n 's/.*_id=\([0-9]*\).*/\1/p' | sort -n | tail -1)"
if [ -z "$NEW_RAW_ID" ] || [ "$NEW_RAW_ID" = "$BOB_RAW_ID" ]; then
	log "ERROR: could not find the new raw contact after insert"
	capture_failure_diagnostics "write-insert-raw-missing"
	exit 1
fi
adb shell content insert --uri content://com.android.contacts/data \
	--bind "raw_contact_id:i:$NEW_RAW_ID" --bind "mimetype:s:vnd.android.cursor.item/name" \
	--bind "data1:s:'$NEW_CONTACT_NAME'" --bind "data2:s:Write" --bind "data3:s:Path" >/dev/null
adb shell content insert --uri content://com.android.contacts/data \
	--bind "raw_contact_id:i:$NEW_RAW_ID" --bind "mimetype:s:vnd.android.cursor.item/phone_v2" \
	--bind "data1:s:$NEW_PHONE" --bind "data2:i:2" >/dev/null

log "Triggering a sync to push the local edit and insert"
tap "Synchronize now"

# Poll our API (not the device) until both writes are visible. The API detail
# response carries the neutral Card, so this is the same read-back a web or
# Android client sees.
WRITE_WAIT_SECONDS=180
WRITE_DEADLINE=$((SECONDS + WRITE_WAIT_SECONDS))
WRITE_OK=0
while [ "$SECONDS" -lt "$WRITE_DEADLINE" ]; do
	if api_get "/api/v1/contacts?vcard_uid=10000000-0000-4000-8000-000000000002" \
		| NEW_PHONE="$NEW_PHONE" python3 -c '
import json, os, sys
try:
    payload = json.load(sys.stdin)
except Exception:
    sys.exit(1)
contacts = payload.get("contacts") or []
if len(contacts) != 1:
    sys.exit(1)
phone = contacts[0].get("primary_phone") or ""
sys.exit(0 if phone == os.environ["NEW_PHONE"] else 1)
' 2>/dev/null; then
		WRITE_OK=$((WRITE_OK + 1))
		break
	fi
	sleep 5
done
if [ "$WRITE_OK" -ne 1 ]; then
	log "ERROR: Bob Smith's edited phone ($NEW_PHONE) never landed in our API — DAVx5 did not push the local edit"
	capture_failure_diagnostics "write-phone-not-pushed"
	exit 1
fi

# The inserted contact must appear exactly once. The list uses cursor paging;
# the fixture is small enough that one 200-row page covers it.
if ! api_get "/api/v1/contacts?limit=200" | NEW_CONTACT_NAME="$NEW_CONTACT_NAME" python3 -c '
import json, os, sys
try:
    payload = json.load(sys.stdin)
except Exception:
    sys.exit(1)
name = os.environ["NEW_CONTACT_NAME"]
matches = [c for c in (payload.get("contacts") or []) if (c.get("fn") or "") == name or (c.get("firstname") or "") in name]
sys.exit(0 if len(matches) == 1 else 1)
' 2>/dev/null; then
	log "ERROR: the locally inserted contact '$NEW_CONTACT_NAME' was not found exactly once in our API"
	capture_failure_diagnostics "write-insert-not-pushed"
	exit 1
fi

# One row each: the update must not have duplicated Bob, and the insert must
# not have created a second copy of the new contact.
BOB_ROWS="$(api_get "/api/v1/contacts?vcard_uid=10000000-0000-4000-8000-000000000002" \
	| python3 -c 'import json,sys; print(len((json.load(sys.stdin).get("contacts") or [])))')"
if [ "$BOB_ROWS" -ne 1 ]; then
	log "ERROR: expected one row for Bob Smith after the phone update, found $BOB_ROWS"
	exit 1
fi

# Multi-valued fields survived the round trip: Ada's second EMAIL is on the
# device as its own data row (a single-valued importer would have dropped it).
# Same device-side re-parse as the helper above: without the extra layer of
# quotes /system/bin/sh strips the SQL string literal and the query matches
# nothing (#3702).
if ! adb shell content query --uri content://com.android.contacts/data \
	--projection data1 --where "\"mimetype='vnd.android.cursor.item/email_v2'\"" 2>/dev/null \
	| grep -qF "augusta@babbage.example"; then
	log "ERROR: Ada's second EMAIL (augusta@babbage.example) is not present in ContactsContract"
	capture_failure_diagnostics "write-second-email-missing"
	exit 1
fi

log "PASS: DAVx5 discovered, synced, and Android's contacts provider has the expected pathological-fixture data"
log "PASS: DAVx5 pushed a local phone edit and a new contact back to our API exactly once"
