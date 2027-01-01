package com.mycorrhizal.crm.feature.timeline

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import com.mycorrhizal.crm.model.AppVersion
import com.mycorrhizal.crm.model.network.ActivityImage
import com.mycorrhizal.crm.model.network.ContactFlat
import com.mycorrhizal.crm.model.network.ContactSummary
import com.mycorrhizal.crm.ui.LocalServerVersion
import com.mycorrhizal.crm.ui.components.FormScaffold
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

// M19: the activity form's multi-participant picker, driving the real
// ActivityFormContent — chips render and remove, the debounced search feeds
// results, and picking a result adds the participant.
// Text fields scroll too, so the form is the scrollable node that is not one of them.
private val formScroll =
    hasScrollAction() and SemanticsMatcher.keyNotDefined(SemanticsProperties.EditableText)

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w480dp-h2000dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ActivityFormScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun setContent(
        state: ActivityFormState,
        onSearchChange: (String) -> Unit = {},
        onAddParticipant: (ContactSummary) -> Unit = {},
        onRemoveParticipant: (Int) -> Unit = {},
        onAddImages: () -> Unit = {},
        onDeleteImage: (Int) -> Unit = {},
        onDateChange: (String) -> Unit = {},
        onSave: () -> Unit = {},
        onShare: ((String) -> Unit)? = null,
        serverVersion: AppVersion? = null
    ) {
        composeTestRule.setContent {
            CompositionLocalProvider(LocalServerVersion provides serverVersion) {
                MycorrhizalTheme {
                    FormScaffold(
                        title = "Form",
                        onBack = {},
                        saveLabel = if (state.isEdit) "Save changes" else "Create activity",
                        isSaving = state.isSaving,
                        onSave = onSave,
                        snackbarHostState = remember { SnackbarHostState() }
                    ) { padding ->
                        ActivityFormContent(
                            state = state,
                            onTitleChange = {},
                            onTypeChange = {},
                            onDateChange = onDateChange,
                            onEndDateChange = {},
                            onDescriptionChange = {},
                            onLocationChange = {},
                            onContactSearchChange = onSearchChange,
                            onAddParticipant = onAddParticipant,
                            onRemoveParticipant = onRemoveParticipant,
                            onAddImages = onAddImages,
                            onDeleteImage = onDeleteImage,
                            onShare = onShare,
                            modifier = Modifier.padding(padding)
                        )
                    }
                }
            }
        }
    }

    @Test
    fun `participant chips render and tapping one removes it`() {
        var removed: Int? = null
        setContent(
            ActivityFormState(
                contactId = 5,
                participants = listOf(
                    ContactFlat(id = 5, firstname = "Dana"),
                    ContactFlat(id = 9, firstname = "Bob")
                )
            ),
            onRemoveParticipant = { removed = it }
        )
        composeTestRule.onNodeWithText("Dana").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Bob").performScrollTo().assertIsDisplayed()

        composeTestRule.onNodeWithText("Dana").performScrollTo().performClick()
        assertEquals(5, removed)
    }

    @Test
    fun `typing in the search field invokes the contact search`() {
        var query = ""
        setContent(
            ActivityFormState(contactId = 5),
            onSearchChange = { query = it }
        )
        composeTestRule.onNodeWithText(
            "Add participants"
        ).performScrollTo().performTextInput("dana")
        assertEquals("dana", query)
    }

    @Test
    fun `tapping a search result adds the participant`() {
        var added: ContactSummary? = null
        setContent(
            ActivityFormState(
                contactId = 5,
                contactSearchQuery = "dana",
                contactSearchResults = listOf(
                    ContactSummary(id = 9, firstname = "Dana", lastname = "Lee")
                )
            ),
            onAddParticipant = { added = it }
        )
        composeTestRule.onNodeWithText("Dana Lee").performScrollTo().performClick()
        assertEquals(9, added?.id)
    }

    @Test
    fun `save button invokes the save callback`() {
        var saved = false
        setContent(
            ActivityFormState(contactId = 5, title = "Lunch"),
            onSave = { saved = true }
        )
        composeTestRule.onNodeWithText("Create activity").performClick()
        assertEquals(true, saved)
    }

    // Issue #1404: the primary action is pinned in the Scaffold's bottomBar, so it
    // is on screen without scrolling and stays there as the form scrolls.
    @Test
    @Config(qualifiers = "w360dp-h400dp")
    fun `save button stays displayed without scrolling and while the form scrolls`() {
        var saved = false
        setContent(ActivityFormState(contactId = 5, title = "Lunch"), onSave = { saved = true })

        composeTestRule.onNodeWithText("Create activity").assertIsDisplayed()
        composeTestRule.onNode(formScroll).performTouchInput { swipeUp() }
        composeTestRule.onNodeWithText("Create activity").assertIsDisplayed()
        composeTestRule.onNode(formScroll).performTouchInput {
            swipeDown()
            swipeDown()
        }
        composeTestRule.onNodeWithText("Create activity").assertIsDisplayed()
        composeTestRule.onNodeWithText("Create activity").performClick()
        assertEquals(true, saved)
    }

    // Issue #1726: the activity date is a read-only picker, not an ISO text
    // field. A date-only pick round-trips as the UTC-midnight calendar day,
    // and the date dialog offers the optional time action.
    @Test
    fun `the activity date is a picker and a date-only pick round-trips`() {
        var picked: String? = null
        setContent(
            ActivityFormState(contactId = 5, title = "Lunch", date = "2026-08-10"),
            onDateChange = { picked = it }
        )

        composeTestRule.onNodeWithText("10.08.2026").assertIsDisplayed()
        composeTestRule.onNodeWithTag("activity-date-picker-open").performClick()
        composeTestRule.onNodeWithText("Add time").assertIsDisplayed()
        composeTestRule.onNodeWithText("Confirm").performClick()

        assertEquals("2026-08-10T00:00:00Z", picked)
    }

    @Test
    fun `images render and can be added or removed`() {
        var added = false
        var removed: Int? = null
        setContent(
            ActivityFormState(
                contactId = 5,
                images = listOf(
                    ActivityImage(id = 9, activityId = 5, thumbnailUrl = "/t", fileUrl = "/f")
                )
            ),
            onAddImages = { added = true },
            onDeleteImage = { removed = it }
        )
        composeTestRule.onNodeWithContentDescription(
            "Delete photo"
        ).performScrollTo().performClick()
        assertEquals(9, removed)
        composeTestRule.onNodeWithContentDescription("Add photos").performScrollTo().performClick()
        assertTrue(added)
    }

    @Test
    fun `pending create images are reported`() {
        setContent(
            ActivityFormState(
                contactId = 5,
                pendingImages = listOf(
                    PendingActivityImage("a.jpg", "image/jpeg", byteArrayOf(1))
                )
            )
        )
        composeTestRule.onNodeWithText("Photos to upload: 1").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `empty image section offers add`() {
        var added = false
        setContent(
            ActivityFormState(contactId = 5),
            onAddImages = { added = true }
        )
        composeTestRule.onNodeWithContentDescription("Add photos").performScrollTo().performClick()
        assertTrue(added)
    }

    @Test
    fun `pending images and a busy pipeline render without losing the count`() {
        setContent(
            ActivityFormState(
                contactId = 5,
                pendingImages = listOf(PendingActivityImage("a", "image/jpeg", byteArrayOf(1))),
                imagesBusy = true
            )
        )
        composeTestRule.onNodeWithText("Photos to upload: 1").assertIsDisplayed()
    }

    @Test
    fun `tapping a thumbnail opens the lightbox`() {
        setContent(
            ActivityFormState(
                contactId = 5,
                images = listOf(
                    ActivityImage(
                        id = 9,
                        activityId = 5,
                        thumbnailUrl = "/t",
                        fileUrl = "/f"
                    )
                )
            )
        )
        composeTestRule.onNodeWithContentDescription(
            "Activity photo"
        ).performScrollTo().performClick()
        composeTestRule.onAllNodesWithContentDescription("Activity photo").assertCountEquals(2)
    }

    // Issue #2518: a saved activity can be shared as a standing grant (keyed by its uuid).
    @Test
    fun `an existing activity offers a standing share`() {
        var shared: String? = null
        setContent(
            ActivityFormState(contactId = 5, activityId = 3, uuid = "a-uuid"),
            onShare = { shared = it }
        )
        composeTestRule.onNodeWithText(
            "Share This Activity"
        ).performScrollTo().assertIsDisplayed().performClick()
        assertEquals("a-uuid", shared)
    }

    @Test
    fun `a activity that is not saved yet offers no standing share`() {
        setContent(ActivityFormState(contactId = 5), onShare = {})
        composeTestRule.onNodeWithText("Share This Activity").assertDoesNotExist()
    }

    @Test
    fun `no share callback means no standing share entry`() {
        setContent(ActivityFormState(contactId = 5, activityId = 3, uuid = "a-uuid"))
        composeTestRule.onNodeWithText("Share This Activity").assertDoesNotExist()
    }

    // Issue #2527: Share grants shipped after v1.6.0 (floor v1.7.0), so the entry is hidden on
    // an older server and fails open when the version is unknown.
    private val savedState = ActivityFormState(contactId = 5, activityId = 3, uuid = "x-uuid")

    @Test
    fun `a v1_6_0 server hides the standing share entry`() {
        setContent(savedState, onShare = {}, serverVersion = AppVersion(1, 6, 0))
        composeTestRule.onNodeWithText("Share This Activity").assertDoesNotExist()
    }

    @Test
    fun `a v1_7_0 server shows the standing share entry`() {
        setContent(savedState, onShare = {}, serverVersion = AppVersion(1, 7, 0))
        composeTestRule.onNodeWithText("Share This Activity").performScrollTo().assertIsDisplayed()
    }
}
