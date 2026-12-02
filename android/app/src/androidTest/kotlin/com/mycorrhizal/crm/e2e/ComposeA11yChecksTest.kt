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
import com.mycorrhizal.crm.ui.theme.GeneratedThemes
import com.mycorrhizal.crm.ui.theme.ThemeContrastFloors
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
 * all three themed runs with `Button testTag=dashboard-quick-capture`). For nodes built from
 * `AccessibilityNodeInfo`, ATF cannot tell that a Compose text node is a `TextView`, so its own
 * `TextContrastCheck`, `ImageContrastCheck` and `TextSizeCheck` are `NOT_RUN`. Issue #3169 adds
 * [RenderedTextContrast] instead. It measures every visible, enabled text node in the same
 * screenshot with ATF's foreground/background estimate, and fails below the theme tier's text floor
 * ([ThemeContrastFloors]). Setting a theme's `text.secondary` to its `background.default` fails that
 * theme's run, naming the node. The earlier Espresso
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

        val failures = buildList {
            if (findings.isNotEmpty()) {
                add(
                    "ATF found ${findings.size} error(s) with the $themeId theme over " +
                        "$scannedElements accessibility node(s):\n" + findings.joinToString("\n")
                )
            }
            if (contrastFindings.isNotEmpty()) {
                add(
                    "${contrastFindings.size} of $measuredTextNodes text node(s) are below the " +
                        "$themeId theme's $textFloor:1 text floor:\n" +
                        contrastFindings.joinToString("\n")
                )
            }
        }
        if (failures.isNotEmpty()) fail(failures.joinToString("\n\n"))
    }

    private val findings = mutableListOf<String>()
    private val contrastFindings = mutableListOf<String>()
    private var scannedElements = 0
    private var measuredTextNodes = 0

    /** The theme tier's text floor (#3169), from the same table `ThemeContrastTest` checks. */
    private val textFloor: Double by lazy {
        val palette = checkNotNull(GeneratedThemes[themeId]) { "no generated theme '$themeId'" }
        ThemeContrastFloors.forTier(palette.tier).text
    }

    /**
     * Runs ATF's hierarchy checks (the full LATEST preset) over the window's accessibility tree
     * as the system serves it to an accessibility client (`UiAutomation`), which includes
     * Compose's per-semantics-node children. The `Context`-and-`View` builder, the Espresso
     * `AccessibilityValidator` and Compose's `enableAccessibilityChecks()` all stop at the
     * window's `DecorView` and so evaluate nothing; `rootInActiveWindow` is the path that
     * reaches the nodes. The screenshot comes from `UiAutomation` too, taken once the app's window
     * is in front, so nothing here touches a View off the main thread, and the pixels and the
     * node bounds describe the same frame.
     */
    private fun scan(screen: String) {
        compose.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val uiAutomation = instrumentation.uiAutomation
        val root = awaitAppRoot(instrumentation, screen)
        val screenshot = checkNotNull(uiAutomation.takeScreenshot()) { "[$screen] no screenshot" }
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
        val contrast = RenderedTextContrast(screenshot, textFloor)
        contrastFindings += contrast.findings(root, screen, themeId)
        assertTrue(
            "[$screen] the text-contrast pass measured no text nodes; it is not reaching the text",
            contrast.measured > 0
        )
        measuredTextNodes += contrast.measured
        Log.i(
            "AtfCompose",
            "[$screen] $themeId: $elements element(s), ${findings.size} error(s) so far; " +
                "${contrast.measured} text node(s) measured, ${contrastFindings.size} below " +
                "$textFloor:1 so far; lowest ${contrast.lowest?.let { (ratio, text) ->
                    "%.2f:1 (\"%s\")".format(Locale.US, ratio, text)
                }}"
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
