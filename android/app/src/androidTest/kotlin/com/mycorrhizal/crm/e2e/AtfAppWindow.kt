package com.mycorrhizal.crm.e2e

import android.app.Instrumentation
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
 */
internal fun awaitAppRoot(instrumentation: Instrumentation, screen: String): AccessibilityNodeInfo {
    val appPackage = instrumentation.targetContext.packageName
    val automation = instrumentation.uiAutomation

    fun appRoot(): AccessibilityNodeInfo? =
        automation.rootInActiveWindow?.takeIf { it.packageName?.toString() == appPackage }

    appRoot()?.let { return it }

    // A window-focus change arrives as an accessibility event. Wait for one
    // naming the app's package instead of sleeping a fixed interval; the
    // timeout is the only wall-clock bound.
    val focusArrived = CountDownLatch(1)
    automation.setOnAccessibilityEventListener { event ->
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            event.packageName?.toString() == appPackage
        ) {
            focusArrived.countDown()
        }
    }
    try {
        focusArrived.await(APP_ROOT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
    } finally {
        automation.setOnAccessibilityEventListener(null)
    }

    appRoot()?.let { return it }
    val focused = automation.rootInActiveWindow?.packageName?.toString()
    fail(
        "[$screen] ATF needs the app's window in front, but ${focused ?: "no window"} has focus " +
            "(expected $appPackage)"
    )
    error("unreachable")
}

private const val APP_ROOT_TIMEOUT_MS = 5_000L
