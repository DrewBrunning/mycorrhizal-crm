package com.mycorrhizal.crm.feature.timeline

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.SavedStateHandle
import com.mycorrhizal.crm.data.share.ShareDraftHolder
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "h1200dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class QueuedFormScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private var saved = 0
    private var back = 0

    private fun handle() = SavedStateHandle(mapOf("contactId" to 0, "queuedId" to "q"))

    private fun noteForm(repository: FakeUnsentRepository) {
        val vm = NoteFormViewModel(
            mockk(),
            mockk(),
            ShareDraftHolder(),
            repository,
            FakeRecoveryRepository(),
            handle()
        )
        composeTestRule.setContent {
            MycorrhizalTheme {
                NoteFormScreen(onSaved = { saved++ }, onBack = { back++ }, viewModel = vm)
            }
        }
    }

    private fun activityForm(repository: FakeUnsentRepository) {
        val vm = ActivityFormViewModel(
            mockk(),
            mockk(),
            repository,
            FakeRecoveryRepository(),
            handle()
        )
        composeTestRule.setContent {
            MycorrhizalTheme {
                ActivityFormScreen(onSaved = { saved++ }, onBack = { back++ }, viewModel = vm)
            }
        }
    }

    @Test
    fun `a queued note is edited without photos`() {
        noteForm(FakeUnsentRepository(unsentNote("q", ann, text = "Old text")))

        composeTestRule.onNodeWithText("Old text").assertExists()
        composeTestRule.onNodeWithText("Edit Note").assertExists()
        composeTestRule.onNodeWithText("Add photos").assertDoesNotExist()
    }

    @Test
    fun `a queued activity is edited without photos`() {
        activityForm(FakeUnsentRepository(unsentActivity("q", ann, title = "Lunch")))

        composeTestRule.onNodeWithText("Lunch").assertExists()
        composeTestRule.onNodeWithText("Add photos").assertDoesNotExist()
    }

    @Test
    fun `a note that left the queue goes back`() {
        noteForm(FakeUnsentRepository())
        composeTestRule.waitForIdle()

        assertEquals(1 to 0, back to saved)
    }

    @Test
    fun `an activity that left the queue goes back`() {
        activityForm(FakeUnsentRepository())
        composeTestRule.waitForIdle()

        assertEquals(1 to 0, back to saved)
    }
}
