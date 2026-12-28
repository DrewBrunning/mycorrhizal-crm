package com.mycorrhizal.crm.feature.timeline

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.SavedStateHandle
import com.mycorrhizal.crm.data.share.ShareDraftHolder
import com.mycorrhizal.crm.domain.repository.ActivityRepository
import com.mycorrhizal.crm.domain.repository.ContactRepository
import com.mycorrhizal.crm.domain.repository.NoteRepository
import com.mycorrhizal.crm.model.network.Activity
import com.mycorrhizal.crm.model.network.Note
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import io.mockk.coEvery
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

// #4184 / #4185: the note and activity forms after the record was created but a photo was not.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w480dp-h2000dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PartialPhotoSaveScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val contactRepository = mockk<ContactRepository> {
        coEvery { getContact(any()) } returns Result.failure(RuntimeException("offline"))
    }

    private var saved = 0
    private var backed = 0

    private fun showPartiallySavedNote() {
        val repository = mockk<NoteRepository> {
            coEvery { create(any(), any(), any()) } returns Result.success(Note(id = 12))
            coEvery { uploadImage(any(), any(), any(), any()) } returns
                Result.failure(ApiError.Client(400, "bad image"))
        }
        val viewModel = NoteFormViewModel(
            repository,
            contactRepository,
            ShareDraftHolder(),
            FakeUnsentRepository(notes = repository),
            FakeRecoveryRepository(),
            SavedStateHandle(mapOf("contactId" to 5))
        )
        composeTestRule.setContent {
            MycorrhizalTheme {
                NoteFormScreen(
                    onSaved = { saved++ },
                    onBack = { backed++ },
                    viewModel = viewModel
                )
            }
        }
        composeTestRule.runOnIdle {
            viewModel.onContentChange("Loves climbing")
            viewModel.onDateChange("2026-08-10")
            viewModel.addImages(listOf(PendingNoteImage("a.jpg", "image/jpeg", byteArrayOf(1))))
            viewModel.save()
        }
        composeTestRule.waitForIdle()
    }

    private fun showPartiallySavedActivity() {
        val repository = mockk<ActivityRepository> {
            coEvery { create(any(), any()) } returns Result.success(Activity(id = 12))
            coEvery { uploadImage(any(), any(), any(), any()) } returns
                Result.failure(ApiError.Client(400, "bad image"))
        }
        val viewModel = ActivityFormViewModel(
            repository,
            contactRepository,
            FakeUnsentRepository(activities = repository),
            FakeRecoveryRepository(),
            SavedStateHandle(mapOf("contactId" to 5))
        )
        composeTestRule.setContent {
            MycorrhizalTheme {
                ActivityFormScreen(
                    onSaved = { saved++ },
                    onBack = { backed++ },
                    viewModel = viewModel
                )
            }
        }
        composeTestRule.runOnIdle {
            viewModel.onTitleChange("Trip")
            viewModel.onDateChange("2026-01-01T00:00:00Z")
            viewModel.addImages(
                listOf(PendingActivityImage("a.jpg", "image/jpeg", byteArrayOf(1)))
            )
            viewModel.save()
        }
        composeTestRule.waitForIdle()
    }

    private fun leaveAndDiscard(body: String) {
        composeTestRule.onNodeWithContentDescription("Back").performClick()
        composeTestRule.onNodeWithText(body).assertIsDisplayed()
        composeTestRule.onNodeWithText("Discard").performClick()
        composeTestRule.waitForIdle()
    }

    @Test
    fun `a partly saved note says so and locks everything but the photos`() {
        showPartiallySavedNote()

        composeTestRule.onNodeWithText(
            "The note was saved, but some photos were not uploaded. Save again to upload them."
        ).assertIsDisplayed()
        composeTestRule.onNodeWithText("Loves climbing").assertIsNotEnabled()
        composeTestRule.onNodeWithTag("note-date").assertIsNotEnabled()
        composeTestRule.onNodeWithText("Change").assertIsNotEnabled()
        composeTestRule.onNodeWithText("Clear").assertIsNotEnabled()
        composeTestRule.onNodeWithContentDescription("Add photos").performScrollTo()
            .assertIsEnabled()
    }

    @Test
    fun `leaving a partly saved note asks first and then takes the saved path`() {
        showPartiallySavedNote()

        leaveAndDiscard(
            "The note is saved. Leaving now discards the photos that were not uploaded."
        )

        assertEquals(1, saved)
        assertEquals(0, backed)
    }

    @Test
    fun `a partly saved activity says so and locks everything but the photos`() {
        showPartiallySavedActivity()

        composeTestRule.onNodeWithText(
            "The activity was saved, but some photos were not uploaded. Save again to upload them."
        ).assertIsDisplayed()
        composeTestRule.onNodeWithText("Trip").assertIsNotEnabled()
        composeTestRule.onNodeWithTag("activity-date").assertIsNotEnabled()
        composeTestRule.onNodeWithTag("activity-end-date").assertIsNotEnabled()
        composeTestRule.onNodeWithText("Location").assertIsNotEnabled()
        composeTestRule.onNodeWithText("Description").assertIsNotEnabled()
        composeTestRule.onNodeWithText("#5").assertIsNotEnabled()
        composeTestRule.onNodeWithText("Add participants").assertIsNotEnabled()
        composeTestRule.onNodeWithContentDescription("Add photos").performScrollTo()
            .assertIsEnabled()
    }

    @Test
    fun `leaving a partly saved activity asks first and then takes the saved path`() {
        showPartiallySavedActivity()

        leaveAndDiscard(
            "The activity is saved. Leaving now discards the photos that were not uploaded."
        )

        assertEquals(1, saved)
        assertEquals(0, backed)
    }
}
