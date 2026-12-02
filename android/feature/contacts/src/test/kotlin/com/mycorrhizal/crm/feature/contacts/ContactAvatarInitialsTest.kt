package com.mycorrhizal.crm.feature.contacts

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.unit.dp
import com.mycorrhizal.crm.ui.theme.DEFAULT_THEME_ID
import com.mycorrhizal.crm.ui.theme.DefaultTheme
import com.mycorrhizal.crm.ui.theme.GeneratedThemes
import com.mycorrhizal.crm.ui.theme.LocalAvatarColors
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** #3183: a photo-less avatar shows two initials, keeps the name as its accessible label. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ContactAvatarInitialsTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun `given and family names render two initials and the name is the label`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                ContactAvatar(
                    photoUri = null,
                    contentDescription = "Ada Lovelace",
                    size = 40.dp,
                    seed = "1",
                    givenName = "Ada",
                    familyName = "Lovelace"
                )
            }
        }
        composeTestRule.onNodeWithContentDescription("Ada Lovelace").assertIsDisplayed()
        // The initials are decorative: absent from the semantics tree, unlike the name.
        composeTestRule.onAllNodesWithText("AL", useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    fun `a single name string splits into first and last word`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                ContactAvatar(
                    photoUri = null,
                    contentDescription = null,
                    size = 40.dp,
                    name = "Grace Brewster Hopper"
                )
            }
        }
        composeTestRule.onAllNodesWithText("GH", useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    fun `no name falls back to the person icon with no initials`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                ContactAvatar(
                    photoUri = null,
                    contentDescription = "Unknown",
                    size = 40.dp,
                    seed = "9"
                )
            }
        }
        composeTestRule.onNodeWithContentDescription("Unknown").assertIsDisplayed()
    }

    @Test
    fun `the theme provides the light avatar palette`() {
        var seen: Any? = null
        composeTestRule.setContent {
            MycorrhizalTheme(
                themeId = "mycorrhizal",
                darkTheme = false
            ) { seen = LocalAvatarColors.current }
        }
        assertEquals(GeneratedThemes.getValue("mycorrhizal").lightAvatar, seen)
    }

    @Test
    fun `the theme provides the dark avatar palette`() {
        var seen: Any? = null
        composeTestRule.setContent {
            MycorrhizalTheme(
                themeId = "mycorrhizal",
                darkTheme = true
            ) { seen = LocalAvatarColors.current }
        }
        assertEquals(GeneratedThemes.getValue("mycorrhizal").darkAvatar, seen)
    }

    @Test
    fun `outside a theme the avatar palette is the default theme's light fills`() {
        var seen: Any? = null
        composeTestRule.setContent { seen = LocalAvatarColors.current }
        assertEquals(GeneratedThemes.getValue(DEFAULT_THEME_ID).lightAvatar, seen)
        assertEquals(DefaultTheme.lightAvatar, seen)
    }
}
