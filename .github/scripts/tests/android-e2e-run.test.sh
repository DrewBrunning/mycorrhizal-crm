#!/usr/bin/env bash
#
# Tests for ../android-e2e-run.sh (issue #3697).
#
# What these pin: the Gradle exit status is preserved (a failing suite still
# fails the step), the emulator is shut down even when Gradle fails, a wedged
# qemu gets a bounded grace period and then SIGKILL so the step can finish,
# and the Gradle arguments reach `./gradlew` verbatim. `./gradlew`, `adb`,
# `pgrep`, `pkill` and `sleep` are stubs in a scratch directory; `adb emu kill`
# clears the qemu marker unless `ADB_KILLS_QEMU=0`, and `pkill` clears it too.

set -u

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SCRIPT="$SCRIPT_DIR/../android-e2e-run.sh"

indent() { printf "    | %s\n" "${1//$'\n'/$'\n    | '}"; }

pass=0
fail=0

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
mkdir -p "$work/repo" "$work/bin"

cat > "$work/repo/gradlew" <<'STUB'
#!/usr/bin/env bash
printf '%s\n' "$*" >> "$GRADLE_LOG"
exit "${GRADLE_RC:-0}"
STUB

cat > "$work/bin/adb" <<'STUB'
#!/usr/bin/env bash
printf 'adb %s\n' "$*" >> "$TOOL_LOG"
if [ "${ADB_KILLS_QEMU:-1}" = 1 ] && [[ "$*" == *"emu kill"* ]]; then
	rm -f "$QEMU_MARKER"
fi
exit 0
STUB

cat > "$work/bin/pgrep" <<'STUB'
#!/usr/bin/env bash
[ -f "$QEMU_MARKER" ]
STUB

cat > "$work/bin/pkill" <<'STUB'
#!/usr/bin/env bash
printf 'pkill %s\n' "$*" >> "$TOOL_LOG"
rm -f "$QEMU_MARKER"
exit 0
STUB

cat > "$work/bin/sleep" <<'STUB'
#!/usr/bin/env bash
printf 'sleep %s\n' "$*" >> "$SLEEP_LOG"
STUB

chmod +x "$work/repo/gradlew" "$work/bin/adb" "$work/bin/pgrep" "$work/bin/pkill" "$work/bin/sleep"

# scenario NAME WANT_RC GRADLE_RC QEMU_ALIVE ADB_KILLS_QEMU WANT_SLEEPS WANT_PKILL
scenario() {
	local name="$1" want_rc="$2" gradle_rc="$3" qemu_alive="$4" adb_kills="$5" want_sleeps="$6" want_pkill="$7"
	: > "$work/tool.log"
	: > "$work/sleep.log"
	: > "$work/gradle.log"
	if [ "$qemu_alive" = 1 ]; then
		: > "$work/qemu.marker"
	else
		rm -f "$work/qemu.marker"
	fi

	local out rc sleeps pkills
	out="$(cd "$work/repo" &&
		PATH="$work/bin:$PATH" \
			GRADLE_LOG="$work/gradle.log" \
			TOOL_LOG="$work/tool.log" \
			SLEEP_LOG="$work/sleep.log" \
			QEMU_MARKER="$work/qemu.marker" \
			GRADLE_RC="$gradle_rc" \
			ADB_KILLS_QEMU="$adb_kills" \
			bash "$SCRIPT" --warning-mode=fail :app:connectedObtainiumDebugAndroidTest -Pfoo=bar 2>&1)"
	rc=$?
	sleeps="$(grep -c '^sleep ' "$work/sleep.log" || true)"
	pkills="$(grep -c '^pkill ' "$work/tool.log" || true)"

	if [ "$rc" -eq "$want_rc" ] &&
		[ "$sleeps" -eq "$want_sleeps" ] &&
		[ "$pkills" -eq "$want_pkill" ] &&
		grep -qxF 'adb -s emulator-5554 emu kill' "$work/tool.log"; then
		pass=$((pass + 1))
		echo "PASS: $name"
	else
		fail=$((fail + 1))
		echo "FAIL: $name (rc=$rc want=$want_rc, sleeps=$sleeps want=$want_sleeps, pkill=$pkills want=$want_pkill)"
		indent "$out"
		indent "$(cat "$work/tool.log")"
	fi
}

scenario "a green suite exits 0 and kills the emulator" 0 0 1 1 0 1
scenario "nothing alive needs no grace period" 0 0 0 1 0 1
scenario "a wedged qemu gets the full bounded grace period" 0 0 1 0 30 1
scenario "a failing suite still fails and still shuts the emulator down" 1 1 1 0 30 1
scenario "a failing suite with a cooperative emulator still exits 1" 1 1 1 1 0 1

# Arguments must reach Gradle unchanged, including the long instrumentation
# property values the workflow passes.
if grep -qxF -- '--warning-mode=fail :app:connectedObtainiumDebugAndroidTest -Pfoo=bar' "$work/gradle.log" &&
	[ "$(grep -c '^pkill -9 -f qemu-system-x86_64$' "$work/tool.log" || true)" -eq 1 ]; then
	pass=$((pass + 1))
	echo "PASS: Gradle arguments pass through verbatim and qemu is SIGKILLed"
else
	fail=$((fail + 1))
	echo "FAIL: Gradle arguments or the SIGKILL fallback are wrong"
	indent "$(cat "$work/gradle.log")"
	indent "$(cat "$work/tool.log")"
fi

echo
echo "passed: $pass, failed: $fail"
[ "$fail" -eq 0 ]
