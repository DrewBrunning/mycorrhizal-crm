package com.mycorrhizal.crm.e2e

import android.app.Instrumentation
import android.app.UiAutomation
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.fail

/**
 * The root of the app's own window, from `UiAutomation` (#3112).
 *
 * `rootInActiveWindow` is whichever window has focus. On a cold emulator that can be a "System UI
 * isn't responding" dialog or another app, with a dozen nodes and nothing of ours in it, and an
 * ATF scan of that passes without ever looking at the app. So this polls until the active window
 * is the app's package, and fails naming the package that actually has focus. It does not pick the
 * app's window out of `UiAutomation.windows`: the screenshot the contrast check samples is of
 * whatever is on screen, so a scan with another window in front should refuse to run, not pass on
 * a window nobody can see.
 *
 * One system window is not a reason to give up, though: a contended cold emulator raises
 * "Pixel Launcher isn't responding" / "System UI isn't responding" over an app that is otherwise
 * running fine (the DAVx5 reference-client leg clears the same dialog before every step). Its
 * dialog belongs to the framework package, so the active root names `android` and the probe would
 * go red before scanning a single node (#3701). [dismissFrameworkAnrDialog] answers it and this
 * keeps polling; a window that is not an ANR dialog still fails the run.
 */
internal fun awaitAppRoot(instrumentation: Instrumentation, screen: String): AccessibilityNodeInfo {
    val appPackage = instrumentation.targetContext.packageName
    val automation = instrumentation.uiAutomation

    fun appRoot(): AccessibilityNodeInfo? =
        automation.rootInActiveWindow?.takeIf { it.packageName?.toString() == appPackage }

    appRoot()?.let { return it }

    // A window-focus change arrives as an accessibility event. Wait for one
    // naming the app's package instead of sleeping a fixed interval; the
    // timeout is the only wall-clock bound. The wait is sliced so an ANR
    // dialog can be dismissed while it is up.
    val focusArrived = CountDownLatch(1)
    automation.setOnAccessibilityEventListener { event ->
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            event.packageName?.toString() == appPackage
        ) {
            focusArrived.countDown()
        }
    }
    try {
        val deadline = SystemClock.uptimeMillis() + APP_ROOT_TIMEOUT_MS
        while (SystemClock.uptimeMillis() < deadline) {
            appRoot()?.let { return it }
            if (dismissFrameworkAnrDialog(instrumentation, automation)) continue
            focusArrived.await(APP_ROOT_POLL_MS, TimeUnit.MILLISECONDS)
        }
    } finally {
        automation.setOnAccessibilityEventListener(null)
    }

    appRoot()?.let { return it }
    val focusedRoot = automation.rootInActiveWindow
    val focused = focusedRoot?.packageName?.toString()
    val className = focusedRoot?.className?.toString()
    fail(
        "[$screen] ATF needs the app's window in front, but ${focused ?: "no window"}" +
            (className?.let { " ($it)" } ?: "") + " has focus (expected $appPackage)"
    )
    error("unreachable")
}

/**
 * Answers the framework's "... isn't responding" ANR dialog when it is the active window, and
 * reports whether it found one. Mirrors `.github/scripts/reference-client-davx5/run.sh`'s
 * `dismiss_anr_if_present`: an ANR in another process (the launcher, System UI) is closed so the
 * probe can see the app again, while our own app is left to recover ("Wait") rather than killed
 * out from under the instrumentation.
 *
 * The dialog is owned by `system_server`, so it reaches the probe as the `android` package. Another
 * framework dialog can present the same package, so matching on its title text first keeps an
 * unrelated window from being clicked blindly.
 */
private fun dismissFrameworkAnrDialog(
    instrumentation: Instrumentation,
    automation: UiAutomation
): Boolean {
    val root = automation.rootInActiveWindow ?: return false
    if (root.packageName?.toString() != "android") return false
    val title = root.findAccessibilityNodeInfosByText("isn't responding")
        .firstOrNull()
        ?.text
        ?.toString()
        ?: return false

    // An ANR naming the app under test must not be force-closed: closing it kills the test process.
    // Everything else is stealing focus and is safe to close (the launcher/system UI restarts).
    val ownLabel = instrumentation.targetContext.applicationInfo
        .loadLabel(instrumentation.targetContext.packageManager)
        .toString()
    val buttons = if (title.contains(ownLabel, ignoreCase = true)) {
        listOf("Wait")
    } else {
        listOf("Close app", "Wait")
    }
    for (label in buttons) {
        val node = root.findAccessibilityNodeInfosByText(label)
            .firstOrNull { it.isClickable || it.parent?.isClickable == true }
            ?: continue
        val target = if (node.isClickable) node else node.parent
        if (target?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) return true
    }
    return false
}

private const val APP_ROOT_TIMEOUT_MS = 5_000L
private const val APP_ROOT_POLL_MS = 250L
