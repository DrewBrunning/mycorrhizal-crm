package com.mycorrhizal.crm.feature.timeline

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.SavedStateHandle
import com.mycorrhizal.crm.data.share.ShareDraftHolder
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import io.mockk.mockk
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** ADR 0052 "Save again": the create forms warn when the entry may already be saved. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "h1200dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RecoveryFormScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val recovery = FakeRecoveryRepository(
        lostNote("maybe", ann, text = "Sent once", mayHaveBeenSent = true),
        lostNote("never", ann, text = "Never sent"),
        lostCall("call", ann)
    )

    private fun handle(id: String) = SavedStateHandle(mapOf("contactId" to 5, "recoveryId" to id))

    private fun noteForm(id: String) {
        val model = NoteFormViewModel(
            mockk(),
            mockk(),
            ShareDraftHolder(),
            FakeUnsentRepository(),
            recovery,
            handle(id)
        )
        composeTestRule.setContent {
            MycorrhizalTheme {
                NoteFormScreen(onSaved = {}, onBack = {}, viewModel = model)
            }
        }
        composeTestRule.waitForIdle()
    }

    private fun warning() = composeTestRule.onNodeWithTag("recovery-duplicate-warning")

    @Test
    fun `a note that may have been sent shows the warning`() {
        noteForm("maybe")

        composeTestRule.onNodeWithText("Sent once").assertExists()
        composeTestRule.onNodeWithText(
            "This may already be saved. Saving again can create a duplicate."
        ).assertExists()
    }

    @Test
    fun `a note that was never sent has no warning`() {
        noteForm("never")

        composeTestRule.onNodeWithText("Never sent").assertExists()
        warning().assertDoesNotExist()
    }

    @Test
    fun `an activity from a lost call shows the warning`() {
        val model = ActivityFormViewModel(
            mockk(),
            mockk(),
            FakeUnsentRepository(),
            recovery,
            handle("call")
        )
        composeTestRule.setContent {
            MycorrhizalTheme {
                ActivityFormScreen(onSaved = {}, onBack = {}, viewModel = model)
            }
        }
        composeTestRule.waitForIdle()

        warning().assertExists()
    }
}
