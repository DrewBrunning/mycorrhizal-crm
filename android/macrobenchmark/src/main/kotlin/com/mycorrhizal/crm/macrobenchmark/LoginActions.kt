package com.mycorrhizal.crm.macrobenchmark

import androidx.test.uiautomator.By
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until

/**
 * Drives the real login screen far enough to land on the dashboard (issue
 * #263). UiAutomator, not Compose test APIs — a macrobenchmark runs against a
 * separately-built, minified `benchmark` APK it cannot instrument in-process.
 *
 * Issue #3866: the server is configured through the drill-in picker (the login
 * screen no longer has an inline Server URL field), so after the picker work
 * the credentials form exposes exactly two `android.widget.EditText` nodes,
 * top-to-bottom: username/email, password.
 */
internal object LoginActions {

    private const val EDIT_TEXT = "android.widget.EditText"
    private const val SIGN_IN = "Sign in"
    private const val SERVER_ROW = "Server"
    private const val CHOOSE_SERVER = "Choose a server"
    private const val ADD_SERVER = "Add a server"
    private const val ADD = "Add"
    private const val FIELD_ATTEMPTS = 3

    private const val LOGIN_SCREEN_TIMEOUT_MS = 20_000L
    private const val DASHBOARD_TIMEOUT_MS = 45_000L
    private const val DASHBOARD_FEED_TIMEOUT_MS = 45_000L
    private const val PICKER_TIMEOUT_MS = 10_000L

    /**
     * No-op if the dashboard is already showing (later benchmark iterations
     * reuse the persisted session); otherwise fills and submits the login form
     * and waits for the dashboard. Throws with a specific message on any step
     * that does not materialise, so a harness break is obvious in the log.
     */
    fun ensureOnDashboard(device: UiDevice) {
        if (device.wait(Until.hasObject(By.text(BenchmarkConfig.DASHBOARD_TITLE)), 3_000) == true) {
            waitForFeed(device)
            return
        }

        check(device.wait(Until.hasObject(By.text(SIGN_IN)), LOGIN_SCREEN_TIMEOUT_MS) == true) {
            "login screen ('$SIGN_IN') never appeared"
        }

        ensureServerSelected(device)

        val fields = device.findObjects(By.clazz(EDIT_TEXT))
        check(fields.size >= 2) {
            "expected 2 login fields (username, password), found ${fields.size}"
        }
        // Re-resolve each field right before editing it: the accessibility tree
        // can go stale during recomposition/IME transitions.
        replaceFieldText(device, 0, BenchmarkConfig.SEED_USERNAME)
        replaceFieldText(device, 1, BenchmarkConfig.SEED_PASSWORD)

        // Dismiss the IME so it cannot cover the button, then submit. Wait for
        // the button rather than a single `findObject`: the accessibility tree
        // is briefly unstable while the IME window is torn down, and a
        // no-retry lookup there is exactly the "'Sign in' button vanished"
        // flake this replaced.
        // Only when the IME is actually up: `setText` does not always raise it, and a Back with no
        // keyboard to dismiss leaves the login screen (and the app), so "Sign in" never returns.
        if (isImeShown(device)) device.pressBack()
        val signIn = checkNotNull(
            device.wait(Until.findObject(By.text(SIGN_IN)), LOGIN_SCREEN_TIMEOUT_MS),
        ) { "'$SIGN_IN' button did not reappear after dismissing the keyboard" }
        // Let the IME-dismissal relayout settle before tapping coordinates.
        device.waitForIdle()
        signIn.click()

        check(
            device.wait(
                Until.hasObject(By.text(BenchmarkConfig.DASHBOARD_TITLE)),
                DASHBOARD_TIMEOUT_MS,
            ) == true,
        ) {
            "dashboard ('${BenchmarkConfig.DASHBOARD_TITLE}') did not load within " +
                "${DASHBOARD_TIMEOUT_MS}ms of sign-in"
        }
        device.waitForIdle()
        waitForFeed(device)
    }

    /**
     * Issue #3866: the active server row already shows [BenchmarkConfig.serverUrl]'s
     * host when a profile is configured; otherwise traverse the picker to select a
     * matching remembered row or add the URL.
     */
    private fun ensureServerSelected(device: UiDevice) {
        val host = hostOf(BenchmarkConfig.serverUrl)
        if (device.findObject(By.textContains(host)) != null) return

        val row = checkNotNull(
            device.wait(Until.findObject(By.textContains(SERVER_ROW)), PICKER_TIMEOUT_MS),
        ) { "server row ('$SERVER_ROW') not found" }
        row.click()
        check(device.wait(Until.hasObject(By.text(CHOOSE_SERVER)), PICKER_TIMEOUT_MS) == true) {
            "server picker never opened"
        }
        val remembered = device.findObject(By.text(host))
        if (remembered != null) {
            remembered.click()
            check(
                device.wait(Until.hasObject(By.textContains(host)), PICKER_TIMEOUT_MS) == true
            ) {
                "selecting a remembered server did not activate it on login"
            }
            return
        }
        val addServer = checkNotNull(
            device.wait(Until.findObject(By.text(ADD_SERVER)), PICKER_TIMEOUT_MS),
        ) { "picker missing '$ADD_SERVER'" }
        addServer.click()
        val field = checkNotNull(
            device.wait(Until.findObject(By.clazz(EDIT_TEXT)), PICKER_TIMEOUT_MS),
        ) { "add-server URL field not found" }
        field.text = BenchmarkConfig.serverUrl
        val add = checkNotNull(
            device.wait(Until.findObject(By.text(ADD)), PICKER_TIMEOUT_MS),
        ) { "add-server confirm button not found" }
        add.click()
        check(
            device.wait(Until.hasObject(By.textContains(host)), PICKER_TIMEOUT_MS) == true
        ) {
            "adding a server did not activate it on login"
        }
    }

    private fun hostOf(url: String): String = url
        .substringAfter("://", url)
        .substringBefore('/')
        .substringBefore('?')
        .substringBefore('#')
        .ifBlank { url }

    /**
     * Blocks until the dashboard's feed is actually scrollable. The app-bar
     * title goes up as soon as the dashboard screen composes, while the widgets
     * are still the loading skeleton (which is not a scroll container) — so
     * `DashboardActions.scrollFeed`'s own 5s lookup used to race the load. The
     * seeded feed (see [SeedBackend]) overflows the viewport, so the single
     * dashboard `LazyColumn` reports scrollable once it renders.
     */
    private fun waitForFeed(device: UiDevice) {
        checkNotNull(device.wait(Until.findObject(By.scrollable(true)), DASHBOARD_FEED_TIMEOUT_MS)) {
            "dashboard feed did not render within ${DASHBOARD_FEED_TIMEOUT_MS}ms"
        }
    }

    private fun replaceFieldText(device: UiDevice, index: Int, value: String) {
        var lastError: StaleObjectException? = null
        repeat(FIELD_ATTEMPTS) {
            try {
                val fields = device.findObjects(By.clazz(EDIT_TEXT))
                check(fields.size > index) { "login field #$index vanished (${fields.size} left)" }
                fields[index].replaceText(value)
                return
            } catch (e: StaleObjectException) {
                lastError = e
                device.waitForIdle()
            }
        }
        throw checkNotNull(lastError)
    }

    private fun isImeShown(device: UiDevice): Boolean =
        device.executeShellCommand("dumpsys input_method").contains("mInputShown=true")

    private fun UiObject2.replaceText(value: String) {
        // No click(): focusing a field raises the IME, which shrinks the viewport until the lower
        // login fields scroll out of the accessibility tree. ACTION_SET_TEXT needs no focus.
        // UiAutomator's setText replaces existing content; clear() first guards
        // against a field the app pre-populated (e.g. a remembered server URL).
        clear()
        text = value
    }
}
