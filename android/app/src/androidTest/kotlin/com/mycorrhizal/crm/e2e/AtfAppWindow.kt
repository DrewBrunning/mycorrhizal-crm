package com.mycorrhizal.crm.e2e

import android.app.Instrumentation
import android.view.accessibility.AccessibilityNodeInfo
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
 */
internal fun awaitAppRoot(instrumentation: Instrumentation, screen: String): AccessibilityNodeInfo {
    val appPackage = instrumentation.targetContext.packageName
    var focused: String? = null
    repeat(APP_ROOT_ATTEMPTS) {
        val root = instrumentation.uiAutomation.rootInActiveWindow
        focused = root?.packageName?.toString()
        if (root != null && focused == appPackage) return root
        Thread.sleep(APP_ROOT_POLL_MS)
    }
    fail(
        "[$screen] ATF needs the app's window in front, but ${focused ?: "no window"} has focus " +
            "(expected $appPackage)"
    )
    error("unreachable")
}

private const val APP_ROOT_ATTEMPTS = 20
private const val APP_ROOT_POLL_MS = 250L
