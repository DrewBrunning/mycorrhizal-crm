package com.mycorrhizal.crm.ui.components

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.mycorrhizal.crm.ui.LocalToday
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Issue #2629: the shared "Showing saved data" banner cached screens show after a failed refresh. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SavedDataBannerTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun `shows the saved data message and a retry button that fires once`() {
        var retries = 0
        composeTestRule.setContent {
            MycorrhizalTheme { SavedDataBanner(onRetry = { retries += 1 }) }
        }

        composeTestRule.onNodeWithText("Showing saved data").assertIsDisplayed()
        composeTestRule.onNodeWithText("Retry").performClick()

        assertEquals(1, retries)
    }

    @Test
    fun `shows the last synced line when a timestamp is provided`() {
        composeTestRule.setContent {
            CompositionLocalProvider(LocalToday provides LocalDate.parse("2026-12-20")) {
                MycorrhizalTheme {
                    SavedDataBanner(
                        onRetry = {},
                        lastSyncedAt = "2026-12-18T12:00:00Z"
                    )
                }
            }
        }

        composeTestRule.onNodeWithTag("saved-data-last-synced").assertIsDisplayed()
        composeTestRule.onNodeWithText("Last updated 2 days ago").assertIsDisplayed()
    }

    @Test
    fun `keeps the single-line banner when no timestamp is provided`() {
        composeTestRule.setContent {
            MycorrhizalTheme { SavedDataBanner(onRetry = {}) }
        }

        composeTestRule.onNodeWithText("Showing saved data").assertIsDisplayed()
        composeTestRule.onNodeWithTag("saved-data-last-synced").assertDoesNotExist()
    }

    @Test
    fun `banner is a polite live region so TalkBack announces it`() {
        composeTestRule.setContent {
            MycorrhizalTheme { SavedDataBanner(onRetry = {}) }
        }

        composeTestRule.onNodeWithTag("saved-data-banner").assert(
            androidx.compose.ui.test.SemanticsMatcher.expectValue(
                androidx.compose.ui.semantics.SemanticsProperties.LiveRegion,
                androidx.compose.ui.semantics.LiveRegionMode.Polite
            )
        )
    }

    private fun renderLastSynced(iso: String?) {
        composeTestRule.setContent {
            CompositionLocalProvider(LocalToday provides LocalDate.parse("2026-12-20")) {
                MycorrhizalTheme {
                    SavedDataBanner(onRetry = {}, lastSyncedAt = iso)
                }
            }
        }
    }

    @Test
    fun `last synced line says today`() {
        renderLastSynced("2026-12-20T08:00:00Z")
        composeTestRule.onNodeWithText("Last updated today").assertIsDisplayed()
    }

    @Test
    fun `last synced line says yesterday`() {
        renderLastSynced("2026-12-19T08:00:00Z")
        composeTestRule.onNodeWithText("Last updated yesterday").assertIsDisplayed()
    }

    @Test
    fun `last synced line says days ago`() {
        renderLastSynced("2026-12-17T08:00:00Z")
        composeTestRule.onNodeWithText("Last updated 3 days ago").assertIsDisplayed()
    }

    @Test
    fun `last synced line says weeks ago`() {
        renderLastSynced("2026-12-05T08:00:00Z")
        composeTestRule.onNodeWithText("Last updated 2 weeks ago").assertIsDisplayed()
    }

    @Test
    fun `last synced line says months ago`() {
        renderLastSynced("2026-10-15T08:00:00Z")
        composeTestRule.onNodeWithText("Last updated 2 months ago").assertIsDisplayed()
    }

    @Test
    fun `an unparseable timestamp hides the last synced line`() {
        renderLastSynced("not-a-timestamp")
        composeTestRule.onNodeWithTag("saved-data-last-synced").assertDoesNotExist()
    }
}
