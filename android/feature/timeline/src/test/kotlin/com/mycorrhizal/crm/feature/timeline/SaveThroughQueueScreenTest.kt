package com.mycorrhizal.crm.feature.timeline

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.SavedStateHandle
import com.mycorrhizal.crm.data.share.ShareDraftHolder
import com.mycorrhizal.crm.domain.repository.ContactRepository
import com.mycorrhizal.crm.domain.repository.NoteRepository
import com.mycorrhizal.crm.domain.repository.SaveOutcome
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import io.mockk.coEvery
import io.mockk.mockk
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

/** Issue #4328: what the create forms show for a queued save and for photos offline. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SaveThroughQueueScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val contacts = mockk<ContactRepository> {
        coEvery { getContact(any()) } returns Result.failure(RuntimeException("offline"))
    }
    private val unsent = FakeUnsentRepository()
    private val notes = mockk<NoteRepository>()
    private var saved = 0

    private val toast = "Saved on this phone. It will be sent when the server can be reached."

    private fun noteForm(): NoteFormViewModel = NoteFormViewModel(
        notes,
        contacts,
        ShareDraftHolder(),
        unsent,
        FakeRecoveryRepository(),
        SavedStateHandle(mapOf("contactId" to 5))
    )

    @Test
    fun `a queued note closes the form with a toast`() {
        unsent.noteOutcome = { SaveOutcome.Queued("q1") }
        val viewModel = noteForm()
        composeTestRule.setContent {
            MycorrhizalTheme {
                NoteFormScreen(onSaved = { saved++ }, onBack = {}, viewModel = viewModel)
            }
        }

        composeTestRule.runOnIdle {
            viewModel.onContentChange("hello")
            viewModel.onDateChange("2026-08-10")
            viewModel.save()
        }
        composeTestRule.waitForIdle()

        assertEquals(1, saved)
        assertEquals(toast, ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun `a queued activity closes the form with a toast`() {
        unsent.activityOutcome = { SaveOutcome.Queued("q1") }
        val viewModel = ActivityFormViewModel(
            mockk(),
            contacts,
            unsent,
            FakeRecoveryRepository(),
            SavedStateHandle(mapOf("contactId" to 5))
        )
        composeTestRule.setContent {
            MycorrhizalTheme {
                ActivityFormScreen(onSaved = { saved++ }, onBack = {}, viewModel = viewModel)
            }
        }

        composeTestRule.runOnIdle {
            viewModel.onTitleChange("Coffee")
            viewModel.onDateChange("2026-08-10T00:00:00Z")
            viewModel.save()
        }
        composeTestRule.waitForIdle()

        assertEquals(1, saved)
        assertEquals(toast, ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun `photos without a connection are explained beside the network error`() {
        coEvery { notes.create(any(), any(), any()) } returns
            Result.failure(ApiError.Network(IOException("offline")))
        val viewModel = noteForm()
        composeTestRule.setContent {
            MycorrhizalTheme {
                NoteFormScreen(onSaved = { saved++ }, onBack = {}, viewModel = viewModel)
            }
        }

        composeTestRule.runOnIdle {
            viewModel.onContentChange("hello")
            viewModel.onDateChange("2026-08-10")
            viewModel.addImages(listOf(PendingNoteImage("a.jpg", "image/jpeg", byteArrayOf(1))))
            viewModel.save()
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText(
            "Entries with photos need a connection. Remove the photos to save it on this phone.",
            substring = true
        ).assertExists()
        assertEquals(0, saved)
    }
}
