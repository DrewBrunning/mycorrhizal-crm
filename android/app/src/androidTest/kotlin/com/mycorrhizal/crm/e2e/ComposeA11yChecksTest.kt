package com.mycorrhizal.crm.e2e

import android.util.Log
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.apps.common.testing.accessibility.framework.AccessibilityCheckPreset
import com.google.android.apps.common.testing.accessibility.framework.AccessibilityCheckResult.AccessibilityCheckResultType
import com.google.android.apps.common.testing.accessibility.framework.Parameters
import com.google.android.apps.common.testing.accessibility.framework.uielement.AccessibilityHierarchyAndroid
import com.google.android.apps.common.testing.accessibility.framework.utils.contrast.BitmapImage
import java.util.Locale
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * Compose-aware ATF scan (the follow-up to AccessibilitySweepTest).
 *
 * **Coverage (#3112):** the probe runs ATF's hierarchy checks (preset `LATEST`) over the window's
 * accessibility tree from `UiAutomation`, which includes Compose's semantics nodes, on the
 * dashboard, a contact's detail screen and Settings, for three themes. A label check fails the
 * run and names the node (removing the dashboard quick-capture FAB's `contentDescription` fails
 * all three themed runs with `Button testTag=dashboard-quick-capture`). **It does not evaluate
 * contrast:** for nodes built from `AccessibilityNodeInfo` ATF cannot tell a Compose text node is a
 * `TextView`, so `TextContrastCheck`, `ImageContrastCheck` and `TextSizeCheck` are `NOT_RUN`. Theme
 * contrast is verified by `ThemeContrastTest` and the `ThemeGallery` goldens. The earlier Espresso
 * `AccessibilityValidator` and Compose `enableAccessibilityChecks()` path this test used evaluated
 * only the window's `DecorView`, so a green run proved nothing.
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
        // The base setup logs in through the real UI first. E2eBaseTest leaves the
        // dashboard on screen; the sequence scans dashboard -> contact detail ->
        // settings.
        waitForText("Dashboard")
        scan("dashboard")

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
        scan("contact-detail")

        clickBack()
        navigateViaDrawer("Settings")
        waitForText("Account")
        scan("settings")

        if (findings.isNotEmpty()) {
            fail(
                "ATF found ${findings.size} error(s) with the $themeId theme over " +
                    "$scannedElements accessibility node(s):\n" + findings.joinToString("\n")
            )
        }
    }

    private val findings = mutableListOf<String>()
    private var scannedElements = 0

    /**
     * Runs ATF's hierarchy checks (the full LATEST preset) over the window's accessibility tree
     * as the system serves it to an accessibility client (`UiAutomation`), which includes
     * Compose's per-semantics-node children. The `Context`-and-`View` builder, the Espresso
     * `AccessibilityValidator` and Compose's `enableAccessibilityChecks()` all stop at the
     * window's `DecorView` and so evaluate nothing; `rootInActiveWindow` is the path that
     * reaches the nodes. The screenshot the contrast check samples comes from `UiAutomation`
     * too, so nothing here touches a View off the main thread.
     */
    private fun scan(screen: String) {
        compose.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val uiAutomation = instrumentation.uiAutomation
        val screenshot = uiAutomation.takeScreenshot()
        val root = awaitAppRoot(instrumentation, screen)
        val hierarchy = AccessibilityHierarchyAndroid.newBuilder(
            root,
            instrumentation.targetContext
        ).build()

        // Guard against the probe silently going blind again: a Compose screen is dozens of
        // nodes, while the View-only paths yield exactly one.
        val elements = hierarchy.allWindows.sumOf { it.allViews.size }
        assertTrue(
            "[$screen] ATF saw only $elements element(s); it is not reaching the Compose nodes",
            elements >= MIN_ELEMENTS
        )
        scannedElements += elements

        val parameters = Parameters().apply { putScreenCapture(BitmapImage(screenshot)) }
        val checks = AccessibilityCheckPreset.getAccessibilityHierarchyChecksForPreset(
            AccessibilityCheckPreset.LATEST
        )
        for (check in checks) {
            for (result in check.runCheckOnHierarchy(hierarchy, null, parameters)) {
                if (result.type == AccessibilityCheckResultType.ERROR) {
                    findings += "[$screen] ${check.javaClass.simpleName}: ${result.getMessage(
                        Locale.US
                    )} -- $result"
                }
            }
        }
        Log.i(
            "AtfCompose",
            "[$screen] $themeId: $elements element(s), ${findings.size} error(s) so far"
        )
    }

    companion object {
        /**
         * The app's screens measure 43 to 67 elements (dashboard 45, contact detail 67, Settings 50);
         * the View-only ATF paths see one, and another app's dialog about a dozen. 30 sits well
         * under the real screens and well over those.
         */
        const val MIN_ELEMENTS = 30

        /** The default, the high-contrast tier and the greyscale theme (#3112). */
        val THEME_IDS = listOf("mycorrhizal", "high-contrast", "inkcap")

        @JvmStatic
        @Parameterized.Parameters(name = "theme={0}")
        fun themes(): List<Array<Any>> = THEME_IDS.map { arrayOf<Any>(it) }
    }
}
