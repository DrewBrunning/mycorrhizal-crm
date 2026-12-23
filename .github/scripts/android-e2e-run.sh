#!/usr/bin/env bash
#
# Issue #3697: run an instrumented E2E Gradle task and stop the emulator
# before handing control back to `android-emulator-runner`.
#
# The action launches qemu with the step's stdout/stderr inherited, so GitHub
# keeps the step open until every holder of those pipes exits. On 2026-12-12
# the action's own `adb emu kill` returned while qemu stayed alive: the retry
# step was killed by its 20-minute timeout roughly six minutes AFTER the suite
# had passed (BUILD SUCCESSFUL, then 79/79 tests in the JUnit XML), turning a
# green run red. Doing the kill here -- with a bounded wait and a SIGKILL
# fallback -- closes those pipes even when qemu wedges.
#
# Usage (from android/, the same place the action runs its `script`):
#   bash "$GITHUB_WORKSPACE/.github/scripts/android-e2e-run.sh" <gradle args...>
set -uo pipefail

status=0
./gradlew "$@" || status=$?

# The action exports EMULATOR_PORT to each script line. Its own teardown
# catches "device not found", so killing it here first is safe and makes the
# no-op path cheap.
emulator_port="${EMULATOR_PORT:-5554}"
adb -s "emulator-${emulator_port}" emu kill >/dev/null 2>&1 || true
for _ in {1..30}; do
	if ! pgrep -f 'qemu-system-x86_64' >/dev/null 2>&1; then
		break
	fi
	sleep 1
done
pkill -9 -f 'qemu-system-x86_64' >/dev/null 2>&1 || true

exit "$status"
