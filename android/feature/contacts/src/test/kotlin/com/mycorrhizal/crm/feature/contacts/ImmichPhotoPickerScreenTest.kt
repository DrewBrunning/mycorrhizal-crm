package com.mycorrhizal.crm.feature.contacts

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.mycorrhizal.crm.model.network.ImmichAssetSummary
import com.mycorrhizal.crm.model.network.ImmichPerson
import com.mycorrhizal.crm.ui.LocalServerUrl
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ImmichPhotoPickerScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun setContent(
        isLinked: Boolean = false,
        people: List<ImmichPerson> = emptyList(),
        peopleLoading: Boolean = false,
        assets: List<ImmichAssetSummary> = emptyList(),
        assetsLoading: Boolean = false,
        onLoadPeople: () -> Unit = {},
        onLinkPerson: (ImmichPerson) -> Unit = {},
        onPick: (String?) -> Unit = {},
        onDismiss: () -> Unit = {}
    ) {
        composeTestRule.setContent {
            CompositionLocalProvider(LocalServerUrl provides "https://crm.example.com") {
                MycorrhizalTheme {
                    ImmichPhotoPickerDialog(
                        contactUid = "u1",
                        isLinked = isLinked,
                        people = people,
                        peopleLoading = peopleLoading,
                        assets = assets,
                        assetsLoading = assetsLoading,
                        onLoadPeople = onLoadPeople,
                        onLinkPerson = onLinkPerson,
                        onLoadAssets = {},
                        onPick = onPick,
                        onDismiss = onDismiss
                    )
                }
            }
        }
    }

    @Test
    fun `unlinked picker loads people on open and shows the search step`() {
        var loaded = 0
        setContent(
            people = listOf(ImmichPerson(id = "p1", name = "Ada")),
            onLoadPeople = { loaded++ }
        )

        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Link an Immich person").assertIsDisplayed()
        composeTestRule.onNodeWithText("Search by name").assertIsDisplayed()
        composeTestRule.onNodeWithText("Ada").assertIsDisplayed()
        assertTrue(loaded >= 1)
    }

    @Test
    fun `searching filters the people list client-side`() {
        setContent(
            people = listOf(
                ImmichPerson(id = "p1", name = "Ada"),
                ImmichPerson(id = "p2", name = "Grace")
            )
        )

        composeTestRule.onNodeWithText("Search by name").performTextInput("Gra")

        composeTestRule.onNodeWithText("Grace").assertIsDisplayed()
        composeTestRule.onNodeWithText("Ada").assertDoesNotExist()
    }

    @Test
    fun `selecting a person links it`() {
        var linked: ImmichPerson? = null
        setContent(
            people = listOf(ImmichPerson(id = "p1", name = "Ada")),
            onLinkPerson = { linked = it }
        )

        composeTestRule.onNodeWithText("Ada").performClick()

        assertEquals("p1", linked?.id)
    }

    @Test
    fun `an empty people list explains there are no matches`() {
        setContent()

        composeTestRule.onNodeWithText("No matching people").assertIsDisplayed()
    }

    @Test
    fun `linked picker shows the asset grid empty state`() {
        setContent(isLinked = true)

        composeTestRule.onNodeWithText("Choose from Immich").assertIsDisplayed()
        composeTestRule.onNodeWithText("No recent photos").assertIsDisplayed()
    }

    @Test
    fun `the linked person's primary photo is pickable`() {
        var picked = "unset"
        setContent(
            isLinked = true,
            assets = listOf(ImmichAssetSummary(id = "a1")),
            onPick = { picked = it ?: "primary" }
        )

        composeTestRule.onNodeWithContentDescription("Primary photo").performClick()

        assertEquals("primary", picked)
    }
}
