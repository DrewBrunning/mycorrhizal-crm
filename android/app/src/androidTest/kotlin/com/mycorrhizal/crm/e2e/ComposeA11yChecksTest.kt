package com.mycorrhizal.crm.e2e

import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.filters.SdkSuppress
import kotlinx.coroutines.runBlocking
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
 * **Known limitation (#3112): this probe does not evaluate any Compose node.** With ATF 4.1.1 (the
 * version the Compose validator is built against) each validator call evaluates one element, the
 * window's `DecorView`, and every check on it is `NOT_RUN`; with the earlier ATF 3.1.2 it saw only
 * host Views. Removing the dashboard quick-capture FAB's `contentDescription` does not fail the scan
 * under either version, so a green run says nothing about label or contrast findings on Compose
 * content. The explicit `onRoot().tryPerformAccessibilityChecks()`, a validator that is not
 * rooted at the window, and a direct `AccessibilityValidator.check` on the `AndroidComposeView`
 * all return the same single `DecorView` result. The themed rendering is verified by the `ThemeGallery` goldens and `ThemeContrastTest`
 * instead; making ATF see Compose nodes is tracked as a follow-up.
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
        compose.enableAccessibilityChecks()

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

    companion object {
        /** The default, the high-contrast tier and the greyscale theme (#3112). */
        val THEME_IDS = listOf("mycorrhizal", "high-contrast", "inkcap")

        @JvmStatic
        @Parameterized.Parameters(name = "theme={0}")
        fun themes(): List<Array<Any>> = THEME_IDS.map { arrayOf<Any>(it) }
    }
}
