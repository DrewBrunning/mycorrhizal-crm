package com.mycorrhizal.crm.e2e

import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import org.junit.Test
import org.junit.runner.RunWith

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
 * Requires API 34+ (the Compose accessibility API is not available below U).
 */
@SdkSuppress(minSdkVersion = 34)
@RunWith(AndroidJUnit4::class)
@OnDemandA11yScan
class ComposeA11yChecksTest : E2eBaseTest() {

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
}
