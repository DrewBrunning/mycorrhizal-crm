package com.mycorrhizal.crm.feature.contacts

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.mycorrhizal.crm.model.network.ContactFieldVisibility
import com.mycorrhizal.crm.model.network.ContactFieldVisibilityInput
import com.mycorrhizal.crm.model.network.ResolvedFieldVisibility
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w480dp-h2000dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ContactFieldVisibilityDialogTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val visibility = ContactFieldVisibility(
        overrides = mapOf("emails" to "hide"),
        hideEmpty = "show",
        defaults = ResolvedFieldVisibility(
            fields = mapOf("emails" to true),
            hideEmpty = true
        ),
        resolved = ResolvedFieldVisibility(
            fields = mapOf("emails" to false),
            hideEmpty = false
        )
    )

    @Test
    fun `saving sends the seeded overrides and hide-empty state`() {
        var saved: ContactFieldVisibilityInput? = null
        composeTestRule.setContent {
            MycorrhizalTheme {
                ContactFieldVisibilityDialog(
                    visibility = visibility,
                    saving = false,
                    error = null,
                    onDismiss = {},
                    onSave = { saved = it },
                    onReset = {}
                )
            }
        }

        composeTestRule.onNodeWithText("Customise fields for this contact").assertIsDisplayed()
        composeTestRule.onNodeWithText("Save").performClick()

        assertEquals("hide", saved?.overrides?.get("emails"))
        assertEquals("show", saved?.hideEmpty)
    }

    @Test
    fun `reset fires the reset callback`() {
        var resets = 0
        composeTestRule.setContent {
            MycorrhizalTheme {
                ContactFieldVisibilityDialog(
                    visibility = visibility,
                    saving = false,
                    error = null,
                    onDismiss = {},
                    onSave = {},
                    onReset = { resets += 1 }
                )
            }
        }

        composeTestRule.onNodeWithText("Reset to default").performClick()

        assertEquals(1, resets)
    }

    @Test
    fun `a save error is shown in the dialog`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                ContactFieldVisibilityDialog(
                    visibility = visibility,
                    saving = false,
                    error = "Unable to save",
                    onDismiss = {},
                    onSave = {},
                    onReset = {}
                )
            }
        }

        composeTestRule.onNodeWithText("Unable to save").assertIsDisplayed()
    }

    @Test
    fun `nothing can be saved or reset before the visibility has loaded`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                ContactFieldVisibilityDialog(
                    visibility = null,
                    saving = false,
                    error = null,
                    onDismiss = {},
                    onSave = {},
                    onReset = {}
                )
            }
        }

        composeTestRule.onNodeWithText("Save").assertDoesNotExist()
        composeTestRule.onNodeWithText("Reset to default").assertDoesNotExist()
        composeTestRule.onNodeWithText("Show").assertDoesNotExist()
        composeTestRule.onNodeWithText("Cancel").assertIsDisplayed()
    }

    @Test
    fun `a new visibility answer does not discard an unsaved change`() {
        var current by mutableStateOf(visibility)
        var saved: ContactFieldVisibilityInput? = null
        composeTestRule.setContent {
            MycorrhizalTheme {
                ContactFieldVisibilityDialog(
                    visibility = current,
                    saving = false,
                    error = null,
                    onDismiss = {},
                    onSave = { saved = it },
                    onReset = {}
                )
            }
        }

        // The hide-empty row is the first set of chips; change it from "show" to "hide".
        composeTestRule.onAllNodesWithText("Hide")[0].performClick()
        current = visibility.copy(overrides = mapOf("emails" to "show"))
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Save").performClick()

        assertEquals("hide", saved?.hideEmpty)
    }

    @Test
    fun `a failed load shows the error with Retry`() {
        var retries = 0
        composeTestRule.setContent {
            MycorrhizalTheme {
                ContactFieldVisibilityDialog(
                    visibility = null,
                    saving = false,
                    error = null,
                    onDismiss = {},
                    onSave = {},
                    onReset = {},
                    loadError = "Unable to load",
                    onRetry = { retries += 1 }
                )
            }
        }

        composeTestRule.onNodeWithText("Unable to load").assertIsDisplayed()
        composeTestRule.onNodeWithText("Retry").performClick()
        composeTestRule.onNodeWithText("Save").assertDoesNotExist()

        assertEquals(1, retries)
    }

    @Test
    fun `cancel dismisses the dialog`() {
        var dismissals = 0
        composeTestRule.setContent {
            MycorrhizalTheme {
                ContactFieldVisibilityDialog(
                    visibility = visibility,
                    saving = false,
                    error = null,
                    onDismiss = { dismissals += 1 },
                    onSave = {},
                    onReset = {}
                )
            }
        }

        composeTestRule.onNodeWithText("Cancel").performClick()

        assertEquals(1, dismissals)
    }

    @Test
    fun `nothing can be pressed while a save is in flight`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                ContactFieldVisibilityDialog(
                    visibility = visibility,
                    saving = true,
                    error = null,
                    onDismiss = {},
                    onSave = {},
                    onReset = {}
                )
            }
        }

        composeTestRule.onNodeWithText("Save").assertIsNotEnabled()
        composeTestRule.onNodeWithText("Cancel").assertIsNotEnabled()
        composeTestRule.onNodeWithText("Reset to default").assertIsNotEnabled()
    }
}
