package com.mycorrhizal.crm.e2e

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import com.mycorrhizal.crm.MainActivity
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule

/**
 * Issue #238: the shared harness for the instrumented E2E suite. Each test:
 *
 *  1. registers the shared seed account against the docker-compose.test.yml
 *     backend (idempotent — a 409 from a prior run is fine),
 *  2. sweeps up contacts a crashed previous run left behind,
 *  3. clears the app's persisted session through the app's real SessionManager
 *     (accessed via MainActivity's injected field — the app then flips to the
 *     login screen on its own), and
 *  4. logs in through the real login UI.
 *
 * Because the session is cleared before every test, the login screen — and
 * therefore the login flow itself — is exercised on every single test, and no
 * test can depend on the order the others ran in.
 *
 * The suite talks to a real backend, so Compose's idle detection never knows
 * when a network round-trip is done — every server-data-dependent assertion
 * polls via the wait* helpers below instead of asserting on the current frame.
 */
@OptIn(ExperimentalTestApi::class)
abstract class E2eBaseTest {

    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    protected val backend = E2eBackend()

    private val createdContactIds = mutableListOf<Long>()

    /** The activity's intent before the first [deliverToRunningActivity]; see [restoreLaunchIntent]. */
    private var launchIntent: android.content.Intent? = null

    @Before
    open fun e2eSetUp() {
        backend.registerSeedUser()
        backend.login()
        backend.cleanupTestContacts()
        clearSession()
        loginViaUi()
    }

    @After
    open fun e2eTearDown() {
        createdContactIds.forEach { id -> runCatching { backend.deleteContact(id) } }
        createdContactIds.clear()
        runCatching { clearSession() }
        restoreLaunchIntent()
    }

    // --- data helpers --------------------------------------------------------

    /** A collision-resistant test contact name, prefixed for the leftover sweep. */
    protected fun uniqueName(label: String): String {
        val token = UUID.randomUUID().toString().replace("-", "").take(8)
        return "${E2eConfig.TEST_CONTACT_PREFIX} $label $token"
    }

    /** Creates a contact via the API and tracks it for teardown. */
    protected fun createTestContact(givenName: String, surname: String): E2eBackend.SeedContact {
        val contact = backend.createContact(givenName, surname)
        createdContactIds += contact.id
        return contact
    }

    // --- UI wait/click helpers -----------------------------------------------

    /**
     * Polls until a node matches [matcher].
     *
     * Not `compose.waitUntilAtLeastOneExists`: after [deliverToRunningActivity] (or any
     * relaunch) there can be a frame with no compose root, and that helper lets the
     * "No compose hierarchies found in the app" `IllegalStateException` escape on its
     * first evaluation instead of retrying (nightly 47028902610, ShareToCrmE2eTest;
     * same class as #1438 in CrossTaskIntentE2eTest). Report `false` and keep polling;
     * a hierarchy that never returns still times out with the real wait error.
     */
    protected fun waitFor(matcher: SemanticsMatcher, timeoutMs: Long = DEFAULT_TIMEOUT_MS) {
        compose.waitUntil(timeoutMs) {
            try {
                compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
            } catch (_: IllegalStateException) {
                false
            }
        }
    }

    protected fun waitForText(text: String, timeoutMs: Long = DEFAULT_TIMEOUT_MS) =
        waitFor(hasText(text), timeoutMs)

    protected fun waitForContentDescription(cd: String, timeoutMs: Long = DEFAULT_TIMEOUT_MS) =
        waitFor(hasContentDescription(cd), timeoutMs)

    protected fun waitForTag(tag: String, timeoutMs: Long = DEFAULT_TIMEOUT_MS) =
        waitFor(hasTestTag(tag), timeoutMs)

    /** Polls until the text is gone. Callers must first wait for the reload
     *  that should remove it (a transient loading state can mask it). */
    protected fun waitForTextGone(text: String, timeoutMs: Long = DEFAULT_TIMEOUT_MS) {
        compose.waitUntil(timeoutMs) {
            compose.onAllNodesWithText(text).fetchSemanticsNodes().isEmpty()
        }
    }

    /** Polls until no node carries [tag]. Same reload caveat as [waitForTextGone]. */
    protected fun waitForTagGone(tag: String, timeoutMs: Long = DEFAULT_TIMEOUT_MS) {
        compose.waitUntil(timeoutMs) {
            compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isEmpty()
        }
    }

    /** Types [text] into the editable node labeled [label], replacing what was
     *  there (the label node is the field's own semantics node — the
     *  LoginScreenTest/ContactListScreenTest idiom). */
    protected fun replaceTextInField(label: String, text: String) {
        waitForText(label)
        val field = compose.onNodeWithText(label)
        field.performTextClearance()
        field.performTextInput(text)
    }

    /** Clicks the node with [text], retrying if it vanishes mid-recomposition. */
    protected fun clickTextWhenStable(text: String, timeoutMs: Long = DEFAULT_TIMEOUT_MS) {
        waitForText(text, timeoutMs)
        compose.waitUntil(timeoutMs) {
            runCatching { compose.onNodeWithText(text).performClick() }.isSuccess
        }
    }

    /** Clicks the control labelled [text] and re-clicks until [expected] appears.
     *
     *  [clickTextWhenStable] only proves the tap was *injected*: on Android
     *  `performClick` is a touch gesture, so a tap that lands on stale bounds
     *  is swallowed without throwing. On a cold emulator (the first test of a
     *  nightly run) a click that lands while the search results are still
     *  settling can be swallowed without navigating (nightly #2515: "Contact
     *  actions" never appeared); a save tap that lands while the pinned bar is
     *  still moving above the IME leaves the form open while its own typed
     *  value still satisfies the test's next `waitForText` (nightly #3278).
     *  Each attempt waits a short window for the destination, then clicks
     *  again. */
    protected fun clickTextUntil(
        text: String,
        expected: SemanticsMatcher,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        attemptMs: Long = 5_000L
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            clickTextWhenStable(text, timeoutMs)
            val remaining = deadline - System.currentTimeMillis()
            val wait = minOf(attemptMs, remaining).coerceAtLeast(1L)
            val arrived = runCatching { waitFor(expected, wait) }.isSuccess
            if (arrived) return
            if (remaining <= attemptMs) waitFor(expected, 1_000L) // throws the real timeout
        }
    }

    /** Scrolls the lazy list tagged [listTag] to the descendant matching [matcher],
     *  retrying while the screen is not ready yet.
     *
     *  A detail screen reloads on ON_RESUME, and during that reload its body is
     *  swapped for a loading skeleton (the retained record keeps the top bar's
     *  title visible, so waiting on the title can pass before the list exists).
     *  Retrying here covers both the pre-reload and post-reload frames, and the
     *  node's brief absence while the list is being replaced. */
    protected fun scrollToNodeWhenStable(
        listTag: String,
        matcher: SemanticsMatcher,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS
    ) {
        compose.waitUntil(timeoutMs) {
            runCatching {
                compose.onNodeWithTag(listTag).performScrollToNode(matcher)
            }.isSuccess
        }
    }

    protected fun clickContentDescription(cd: String, timeoutMs: Long = DEFAULT_TIMEOUT_MS) {
        waitForContentDescription(cd, timeoutMs)
        compose.onNodeWithContentDescription(cd).performClick()
    }

    /** The first node matching [text] — for lists where a contact legitimately
     *  appears in two sections (dashboard Favorites + Random). */
    protected fun onFirstText(text: String): SemanticsNodeInteraction {
        val all = compose.onAllNodesWithText(text)
        check(all.fetchSemanticsNodes().isNotEmpty()) { "expected a node with text '$text'" }
        return all.get(0)
    }

    /** The last node matching [text] — for drawer items and dialog confirm
     *  buttons, which render after (on top of) the screen content. */
    protected fun onLastText(text: String): SemanticsNodeInteraction {
        val all = compose.onAllNodesWithText(text)
        val size = all.fetchSemanticsNodes().size
        check(size > 0) { "expected a node with text '$text'" }
        return all.get(size - 1)
    }

    /**
     * Delivers [intent] to the already-running singleTask [MainActivity] the way
     * the system does for a foreground app: started from the activity itself,
     * with no new-task flag, so it lands in onNewIntent of the rule's own instance.
     *
     * Starting it from the application context with the new-task flag instead
     * routes it through a different task, leaving the rule's activity PAUSED forever — every assertion passes, then ActivityScenarioRule's
     * teardown fails with "Activity never becomes requested state [DESTROYED]"
     * (nightly 36556357772: DeepLinkE2eTest + ShareToCrmE2eTest, API 26 and 35).
     */
    protected fun deliverToRunningActivity(intent: android.content.Intent) {
        val activity = compose.activity
        if (launchIntent == null) launchIntent = android.content.Intent(activity.intent)
        intent.setClass(activity, MainActivity::class.java)
        compose.runOnUiThread { activity.startActivity(intent) }
    }

    /**
     * Issue #1372: puts the activity's intent back to the one the scenario launched it with.
     *
     * MainActivity does `setIntent(newIntent)` in onNewIntent (and strips the consumed
     * link from it), which is correct app behavior — but `ActivityScenario` matches the
     * lifecycle events it waits on by `activity.intent.filterEquals(startActivityIntent)`.
     * After a delivery the two no longer match, so the scenario logs "Activity lifecycle
     * changed event received but ignored because the intent does not match", never sees
     * DESTROYED, and its `close()` (the rule's teardown) fails with `Activity never becomes
     * requested state "[DESTROYED]" (last lifecycle transition = "PAUSED")` after the test
     * body passed. Restoring the launch intent in teardown lets `close()` see the events.
     * Runs for every test; a no-op unless [deliverToRunningActivity] was used.
     */
    private fun restoreLaunchIntent() {
        val original = launchIntent ?: return
        launchIntent = null
        val activity = compose.activity
        compose.runOnUiThread { activity.intent = original }
    }

    /**
     * Arms the app-lock gate with a zero grace period and drives it to Locked.
     *
     * The controller collects the preference flows asynchronously, so a background →
     * foreground cycle issued right after the `set*` calls can still see the old (non-zero)
     * grace period and not lock — an intermittent failure on a fast device (#1372). Cycle
     * until the gate reports Locked instead of assuming the settings have propagated.
     */
    protected fun armAppLock() {
        val activity = compose.activity
        runBlocking {
            activity.localAuthSettings.setAutoLockDelay(
                com.mycorrhizal.crm.domain.repository.AutoLockDelay.IMMEDIATELY
            )
            activity.localAuthSettings.setRequireLocalAuth(true)
        }
        compose.waitUntil(DEFAULT_TIMEOUT_MS) {
            activity.appLockController.onAppBackgrounded()
            activity.appLockController.onAppForegrounded()
            activity.appLockController.state.value ==
                com.mycorrhizal.crm.data.session.AppLockState.Locked
        }
    }

    /**
     * Opens the test's own seeded contact from the contact list (issue #3470).
     * Searches by the unique given name first so a shared seed account with
     * other rows can never make the click ambiguous.
     */
    protected fun openContactDetail(givenName: String, displayName: String) {
        waitForText("Dashboard")
        navigateViaDrawer("Contacts")
        waitForText("Search contacts")
        searchFor(givenName)
        waitForText(displayName)
        clickTextWhenStable(displayName)
        waitForTag("contact-detail-list")
    }

    /** Scrolls the contact detail list to a drill-down row and opens it. */
    protected fun openContactSection(label: String) {
        // A drill-down row renders "<label> · <count>" (contact_drilldown_count), so the bare
        // label never equals its text.
        val row = hasText(label) or hasText("$label · ", substring = true)
        scrollToNodeWhenStable("contact-detail-list", row)
        compose.waitUntil(DEFAULT_TIMEOUT_MS) {
            runCatching { compose.onNode(row).performClick() }.isSuccess
        }
    }

    // --- app-state helpers ---------------------------------------------------

    /** Drops the app's persisted session via the real SessionManager; the app
     *  recomposes to the login screen on its own (no UI logout navigation). */
    protected fun clearSession() {
        val session = compose.activity.sessionManager
        runBlocking {
            // The startup hydration (DefaultSessionManager.init) is async; wait
            // for it so a stale logged-in state can't be published after we
            // clear (it reads the already-cleared prefs and stays logged out).
            session.awaitHydrated()
            session.clearSession()
        }
        waitForText("Sign in")
    }

    /** Drives the real login screen. [serverUrl] defaults to the suite's
     *  configured backend; a targeted test (e.g. the issue #528 force-update
     *  suite) can point a login at a different backend instance.
     *
     *  Delegates to the shared login helper in `E2eLogin.kt` so the suites that
     *  cannot extend this class use the same submit/retry loop
     *  (nightly #3248/#3263). */
    protected fun loginViaUi(
        serverUrl: String = E2eConfig.serverUrl,
        username: String = E2eConfig.SEED_USERNAME,
        password: String = E2eConfig.SEED_PASSWORD,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS
    ) {
        compose.loginViaUi(serverUrl, username, password, timeoutMs)
    }

    /** Opens the app drawer from the current screen and navigates to a
     *  destination by its drawer label.
     *
     *  performScrollTo (issue #1430): the drawer is a fixed-height scrolling
     *  column (#1402/#1419), so a trailing destination — Settings is the last —
     *  can sit below the visible sheet on a phone. A click on an off-screen
     *  node lands on the scrim and merely dismisses the drawer, which reads as
     *  "navigation happened" to the caller and then times out on the
     *  destination's content. Scrolling first makes every entry reachable
     *  regardless of how many the drawer holds. */
    protected fun navigateViaDrawer(label: String) {
        clickContentDescription("Menu")
        waitForText(label)
        // The drawer renders on top, so its item is the last match when the
        // label also appears in the screen behind it.
        val item = onLastText(label)
        // Issue #1758: Settings is pinned below the scrolling list, so it has no scroll container
        // to scroll in (performScrollTo throws there); it is on screen already.
        runCatching { item.performScrollTo() }
        item.performClick()
        compose.waitForIdle()
    }

    /**
     * Backs out of pushed screens (a detail page, a Settings sub-screen) until a drawer
     * destination with the Menu icon is showing, so [navigateViaDrawer] works from any screen.
     * A screen with neither Menu nor Back is left as-is.
     */
    protected fun backToDrawerRoot() {
        repeat(5) {
            val hasMenu = compose.onAllNodes(hasContentDescription("Menu"))
                .fetchSemanticsNodes().isNotEmpty()
            if (hasMenu) return
            val hasBack = compose.onAllNodes(hasContentDescription("Back"))
                .fetchSemanticsNodes().isNotEmpty()
            if (!hasBack) return
            clickBack()
            compose.waitForIdle()
        }
    }

    /** Opens one of the Settings root's groups (issue #1759), e.g. "Account", from the Settings screen. */
    protected fun openSettingsGroup(label: String) {
        waitForText(label)
        compose.onNodeWithText(label).performScrollTo().performClick()
        compose.waitForIdle()
    }

    /** Clears and refills the contact-list search field. */
    protected fun searchFor(query: String) {
        replaceTextInField("Search contacts", query)
    }

    /**
     * Navigates back via the screen's top-bar back arrow. Not Espresso.pressBack:
     * Espresso's event injection uses InputManager.getInstance(), which was
     * removed on API 36+ — a real device/emulator at or above that level would
     * fail here (none of CI's are: android-tests.yml pins its emulators to API
     * 24/26/35), and every destination this suite backs out of has a real Back
     * button anyway.
     */
    protected fun clickBack() {
        clickContentDescription("Back")
    }

    /**
     * Back for a full-screen dialog opened over a screen that has its own Back arrow (the contact
     * detail's custom-field group): both arrows are in the semantics tree, and the dialog's window
     * is the last one, so tap that.
     */
    protected fun clickTopmostBack() {
        waitForContentDescription("Back")
        compose.onAllNodesWithContentDescription("Back").onLast().performClick()
    }

    /**
     * The system Back gesture, for a drawer destination (issue #1758: those show the Menu icon,
     * not a Back arrow, and Back from them returns to the Dashboard). Dispatched through the
     * activity's OnBackPressedDispatcher rather than Espresso.pressBack for the API 36+ reason above.
     */
    protected fun systemBack() {
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
    }

    private companion object {
        /** Generous default: a full login + first-load against the docker stack. */
        const val DEFAULT_TIMEOUT_MS = 30_000L
    }
}
