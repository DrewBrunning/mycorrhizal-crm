package com.mycorrhizal.crm.feature.settings

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Issue #3876: the synced link types and the device-only link actions are two distinct rows. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GroupSettingsScreensTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    /** Each row's texts (title, then second line), from top to bottom. */
    private fun rows(): List<List<String>> =
        composeTestRule.onAllNodes(hasClickAction() and hasText("", substring = true))
            .fetchSemanticsNodes()
            .sortedBy { it.positionInRoot.y }
            .map { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
            .map { texts -> texts.map { it.text } }

    @Test
    fun `TC1 Link types is directly above Device link actions, each with its own second line`() {
        composeTestRule.setContent {
            MycorrhizalTheme { ContactsFieldsSettingsContent() }
        }

        val rows = rows()
        val linkTypes = rows.indexOfFirst { it.firstOrNull() == "Link types" }
        assertEquals(
            listOf(
                listOf(
                    "Link types",
                    "Services offered for social and messaging handles (synced with the web app)"
                ),
                listOf("Device link actions", "Actions on this phone only, not synced")
            ),
            rows.drop(maxOf(linkTypes, 0)).take(2)
        )
        composeTestRule.onNodeWithText("Custom link actions").assertDoesNotExist()
    }

    @Test
    fun `TC1 each of the two rows opens its own screen`() {
        val opened = mutableListOf<String>()
        composeTestRule.setContent {
            MycorrhizalTheme {
                ContactsFieldsSettingsScreen(
                    onBack = {},
                    onLinkTypes = { opened += "link types" },
                    onCustomLinks = { opened += "device link actions" }
                )
            }
        }

        composeTestRule.onNodeWithText("Link types").performClick()
        assertEquals(listOf("link types"), opened)
        composeTestRule.onNodeWithText("Device link actions").performClick()
        assertEquals(listOf("link types", "device link actions"), opened)
    }
}
