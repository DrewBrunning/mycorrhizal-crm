package com.mycorrhizal.crm.feature.settings

import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsToggleable
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.mycorrhizal.crm.model.network.ContactFieldKey
import com.mycorrhizal.crm.model.network.DEFAULT_ENABLED_CONTACT_FIELDS
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ContactFieldSettingsScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun `a default-enabled field shows its switch on`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                ContactFieldSettingsContent(
                    state = ContactFieldSettingsUiState(
                        isLoading = false,
                        loaded = true,
                        enabled = DEFAULT_ENABLED_CONTACT_FIELDS
                    )
                )
            }
        }

        composeTestRule.onNodeWithText("Email").performScrollTo().assertIsToggleable().assertIsOn()
    }

    @Test
    fun `an opt-in field not yet enabled shows its switch off`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                ContactFieldSettingsContent(
                    state = ContactFieldSettingsUiState(
                        isLoading = false,
                        loaded = true,
                        enabled = DEFAULT_ENABLED_CONTACT_FIELDS
                    )
                )
            }
        }

        composeTestRule.onNodeWithText(
            "Keywords"
        ).performScrollTo().assertIsToggleable().assertIsOff()
    }

    @Test
    fun `tapping a field's row invokes onToggle with that key`() {
        var toggled: ContactFieldKey? = null
        composeTestRule.setContent {
            MycorrhizalTheme {
                ContactFieldSettingsContent(
                    state = ContactFieldSettingsUiState(
                        isLoading = false,
                        loaded = true,
                        enabled = DEFAULT_ENABLED_CONTACT_FIELDS
                    ),
                    onToggle = { toggled = it }
                )
            }
        }

        composeTestRule.onNodeWithText("Keywords").performScrollTo().performClick()
        assertEquals(ContactFieldKey.KEYWORDS, toggled)
    }

    @Test
    fun `group headers are shown`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                ContactFieldSettingsContent(
                    state = ContactFieldSettingsUiState(isLoading = false, loaded = true)
                )
            }
        }

        composeTestRule.onNodeWithText("Communication").assertIsDisplayed()
        composeTestRule.onNodeWithText("Personal").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `every switch is disabled while a save is in flight`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                ContactFieldSettingsContent(
                    state = ContactFieldSettingsUiState(
                        isLoading = false,
                        loaded = true,
                        enabled = DEFAULT_ENABLED_CONTACT_FIELDS,
                        savingKey = ContactFieldKey.EMAILS
                    )
                )
            }
        }

        composeTestRule.onNodeWithText("Keywords").performScrollTo().assertIsToggleable()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Disabled, Unit))
    }

    @Test
    fun `save error is announced as an assertive live region`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                ContactFieldSettingsContent(
                    state = ContactFieldSettingsUiState(
                        isLoading = false,
                        loaded = true,
                        saveError = ApiError.Client(400, "Could not save")
                    )
                )
            }
        }

        composeTestRule.onNodeWithText("Could not save")
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.LiveRegion,
                    LiveRegionMode.Assertive
                )
            )
    }

    @Test
    fun `loading state shows no field rows`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                ContactFieldSettingsContent(state = ContactFieldSettingsUiState(isLoading = true))
            }
        }

        composeTestRule.onNodeWithText("Email").assertDoesNotExist()
    }

    @Test
    fun `the former Mycorrhizal group is renamed to Relationship notes`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                ContactFieldSettingsContent(
                    state = ContactFieldSettingsUiState(isLoading = false, loaded = true)
                )
            }
        }

        composeTestRule.onNodeWithText("Relationship notes").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Mycorrhizal").assertDoesNotExist()
    }

    @Test
    fun `ambiguous pairs carry one-line descriptions`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                ContactFieldSettingsContent(
                    state = ContactFieldSettingsUiState(isLoading = false, loaded = true)
                )
            }
        }

        composeTestRule.onNodeWithText(
            "A single date, such as a wedding or the first time you met."
        ).performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText(
            "A list of dates you want to remember, each with its own type."
        ).performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText(
            "The language this contact card is written in, not a language the person speaks."
        ).performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText(
            "The languages this person speaks."
        ).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `jargon labels match the form wording`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                ContactFieldSettingsContent(
                    state = ContactFieldSettingsUiState(isLoading = false, loaded = true)
                )
            }
        }

        composeTestRule.onNodeWithText("Kind").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Instant messaging").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Preferred languages").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `the hide-empty row reflects and toggles the account default`() {
        var toggled = 0
        composeTestRule.setContent {
            MycorrhizalTheme {
                ContactFieldSettingsContent(
                    state = ContactFieldSettingsUiState(
                        isLoading = false,
                        loaded = true,
                        hideEmpty = true
                    ),
                    onToggleHideEmpty = { toggled += 1 }
                )
            }
        }

        composeTestRule.onNodeWithText("Hide empty fields")
            .performScrollTo()
            .assertIsToggleable()
            .assertIsOn()
            .performClick()
        assertEquals(1, toggled)
    }

    @Test
    fun `a hide-empty save error is announced as an assertive live region`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                ContactFieldSettingsContent(
                    state = ContactFieldSettingsUiState(
                        isLoading = false,
                        loaded = true,
                        hideEmptyError = ApiError.Client(400, "Could not save hide-empty")
                    )
                )
            }
        }

        composeTestRule.onNodeWithText("Could not save hide-empty")
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.LiveRegion,
                    LiveRegionMode.Assertive
                )
            )
    }

    @Test
    fun `a load error offers Retry and no switches`() {
        var retried = 0
        composeTestRule.setContent {
            MycorrhizalTheme {
                ContactFieldSettingsContent(
                    state = ContactFieldSettingsUiState(
                        isLoading = false,
                        loadError = ApiError.Client(400, "Could not load")
                    ),
                    onRetry = { retried += 1 }
                )
            }
        }

        composeTestRule.onNodeWithText("Could not load").assertIsDisplayed()
        composeTestRule.onAllNodes(isToggleable()).assertCountEquals(0)
        composeTestRule.onNodeWithText("Retry").assertIsDisplayed().performClick()
        assertEquals(1, retried)
    }
}
