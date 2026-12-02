package com.mycorrhizal.crm.e2e

import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.filters.SdkSuppress
import com.google.android.apps.common.testing.accessibility.framework.AccessibilityViewCheckResult
import com.google.android.apps.common.testing.accessibility.framework.checks.SpeakableTextPresentCheck
import com.google.android.apps.common.testing.accessibility.framework.integrations.espresso.AccessibilityValidator
import kotlinx.coroutines.runBlocking
import org.hamcrest.BaseMatcher
import org.hamcrest.Description
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * Compose-aware ATF re-evaluation (the follow-up to AccessibilitySweepTest).
 *
 * Compose 1.8+ exposes `enableAccessibilityChecks()`: the framework runs the
 * Google Accessibility Test Framework's checks from the Compose semantics tree
 * before each action, instead of reading the View hierarchy — which is why the
 * older hierarchy probe returned NOT_RUN for almost every Compose node.
 *
 * This is still an on-demand probe, not a PR gate. It is annotated with
 * [OnDemandA11yScan] so the instrumented android-e2e job excludes it, and only
 * `android-tests.yml`'s manual `run_a11y_scan` dispatch runs it. Its output is
 * the triage input; promote it to a gate once a clean run is achieved.
 *
 * Issue #3112: the scan runs once per theme in [THEME_IDS] — the default, the high-contrast tier
 * and the greyscale `inkcap` (the issue's "graphite", renamed in #3139) — so ATF's contrast checks
 * see more than the default palette. The theme is written to the app DataStore (`theme_id`)
 * before the base setup logs in, and the previous id is written back afterwards. Writing it back
 * marks the theme as chosen, which turns off the automatic high-contrast follow (#3111) on that
 * device; this on-demand probe accepts that rather than reaching into `:core:data` internals.
 *
 * Requires API 34+ (the Compose accessibility API is not available below U).
 */
@SdkSuppress(minSdkVersion = 34)
@RunWith(Parameterized::class)
@OnDemandA11yScan
class ComposeA11yChecksTest(private val themeId: String) : E2eBaseTest() {

    private var previousThemeId: String? = null

    override fun e2eSetUp() {
        val settings = compose.activity.appSettings
        previousThemeId = settings.currentThemeId()
        runBlocking { settings.setThemeId(themeId) }
        assertEquals("theme_id was not stored", themeId, settings.currentThemeId())
        super.e2eSetUp()
    }

    override fun e2eTearDown() {
        try {
            super.e2eTearDown()
        } finally {
            val settings = compose.activity.appSettings
            previousThemeId?.let { id -> runBlocking { settings.setThemeId(id) } }
        }
    }

    @Test
    fun scanMainScreensWithComposeAccessibilityChecks() {
        // The base setup logs in through the real UI first; enable checks for
        // the authenticated screens this probe covers.
        compose.enableAccessibilityChecks(
            AccessibilityValidator()
                .setRunChecksFromRootView(true)
                .setSuppressingResultMatcher(ComposeRootViewHasNoLabel)
        )

        // E2eBaseTest leaves the dashboard on screen. Each action below checks
        // the screen it is about to leave, so the sequence scans dashboard ->
        // contacts -> contact detail -> contacts -> settings.
        waitForText("Dashboard")

        val given = uniqueName("ComposeA11y")
        val displayName = "$given Scan"
        createTestContact(given, "Scan")

        navigateViaDrawer("Contacts")
        waitForText("Search contacts")

        searchFor(given)
        waitForText(displayName)
        compose.onNodeWithText(displayName).performClick()
        waitForText(displayName)
        waitForContentDescription("Edit contact")

        clickBack()
        navigateViaDrawer("Settings")
        waitForText("Account")

        // Leaving settings triggers the check on the settings screen.
        navigateViaDrawer("Dashboard")
        waitForText("Dashboard")
    }

    /**
     * `AndroidComposeView`, the host view of every Compose screen, is focusable so the framework
     * can route focus into the semantics tree, and has no label of its own: the labelled nodes are
     * inside it. ATF reports it as `SpeakableTextPresentCheck` on every action, in every theme,
     * which ended the scan on the first dashboard action before it reached any content. Only that
     * one result is suppressed, so every check on the Compose nodes still runs.
     */
    // AccessibilityViewCheckResult is deprecated, but it is what the validator's matcher API takes.
    @Suppress("DEPRECATION")
    private object ComposeRootViewHasNoLabel : BaseMatcher<AccessibilityViewCheckResult>() {
        override fun matches(item: Any?): Boolean = item is AccessibilityViewCheckResult &&
            item.sourceCheckClass == SpeakableTextPresentCheck::class.java &&
            item.view is ViewRootForTest

        override fun describeTo(description: Description) {
            description.appendText("SpeakableTextPresentCheck on the Compose host view")
        }
    }

    companion object {
        /** The default, the high-contrast tier and the greyscale theme (#3112). */
        val THEME_IDS = listOf("mycorrhizal", "high-contrast", "inkcap")

        @JvmStatic
        @Parameterized.Parameters(name = "theme={0}")
        fun themes(): List<Array<Any>> = THEME_IDS.map { arrayOf<Any>(it) }
    }
}
