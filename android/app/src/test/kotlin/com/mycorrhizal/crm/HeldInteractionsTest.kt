package com.mycorrhizal.crm

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.mycorrhizal.crm.data.session.SessionManager
import com.mycorrhizal.crm.domain.repository.HeldInteractions
import com.mycorrhizal.crm.testing.MainDispatcherRule
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Issue #4316: "Is this the same server?" */
@OptIn(ExperimentalCoroutinesApi::class)
class HeldInteractionsViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val flow = MutableStateFlow<HeldInteractions?>(null)
    private val session = mockk<SessionManager>(relaxed = true) {
        every { observeHeldInteractions() } returns flow
    }

    @Test
    fun `the question follows the session and each answer is passed on`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = HeldInteractionsViewModel(session)
            advanceUntilIdle()
            assertNull(vm.held.value)

            val held = HeldInteractions(2, "https://a.example", "https://b.example")
            flow.value = held
            advanceUntilIdle()
            assertEquals(held, vm.held.value)

            vm.onSameServer()
            vm.onDiscard()
            vm.onLater()
            advanceUntilIdle()
            coVerify(exactly = 1) { session.resolveHeldInteractions(true) }
            coVerify(exactly = 1) { session.resolveHeldInteractions(false) }
            coVerify(exactly = 1) { session.dismissHeldInteractions() }
        }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HeldInteractionsDialogTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val answers = mutableListOf<String>()

    private fun show(held: HeldInteractions) = composeTestRule.setContent {
        MycorrhizalTheme {
            HeldInteractionsDialog(
                held = held,
                onSameServer = { answers += "same" },
                onDiscard = { answers += "discard" },
                onLater = { answers += "later" }
            )
        }
    }

    @Test
    fun `it names both addresses and the count, and offers three answers`() {
        show(HeldInteractions(2, "https://a.example", "https://b.example"))

        composeTestRule.onNodeWithText("Is this the same server?").assertIsDisplayed()
        composeTestRule.onNodeWithText(
            "2 calls and texts were saved for https://a.example. You are now signed in to " +
                "https://b.example. If this is a different server, sending them could add them " +
                "to the wrong contacts."
        ).assertIsDisplayed()

        composeTestRule.onNodeWithTag("held-same-server").performClick()
        composeTestRule.onNodeWithTag("held-discard").performClick()
        composeTestRule.onNodeWithTag("held-later").performClick()
        assertEquals(listOf("same", "discard", "later"), answers)
    }

    @Test
    fun `an unknown old address is described, not shown as blank`() {
        show(HeldInteractions(1, null, "https://b.example"))

        composeTestRule.onNodeWithText(
            "1 call or text was saved for an earlier server address. You are now signed in to " +
                "https://b.example. If this is a different server, sending it could add it to " +
                "the wrong contact."
        ).assertIsDisplayed()
    }

    @Test
    fun `a double tap answers once, and the next group only after a moment`() {
        var held by mutableStateOf(HeldInteractions(2, "https://a.example", "https://c.example"))
        composeTestRule.setContent {
            MycorrhizalTheme {
                HeldInteractionsQuestion(
                    held = held,
                    onSameServer = { answers += "same" },
                    onDiscard = { answers += "discard" },
                    onLater = { answers += "later" }
                )
            }
        }

        composeTestRule.onNodeWithTag("held-same-server").performClick()
        composeTestRule.onNodeWithTag("held-discard").performClick()
        assertEquals(listOf("same"), answers)

        composeTestRule.mainClock.autoAdvance = false
        held = HeldInteractions(1, null, "https://c.example")
        composeTestRule.mainClock.advanceTimeByFrame()
        composeTestRule.onNodeWithTag("held-discard").performClick()
        assertEquals(listOf("same"), answers)

        composeTestRule.mainClock.advanceTimeBy(HELD_ANSWER_DELAY_MS * 2)
        composeTestRule.onNodeWithTag("held-discard").performClick()
        composeTestRule.mainClock.advanceTimeByFrame()
        assertEquals(listOf("same", "discard"), answers)
    }

    @Test
    fun `the prompt shows only while there is a question, and answers it`() {
        val flow = MutableStateFlow<HeldInteractions?>(null)
        val session = mockk<SessionManager>(relaxed = true) {
            every { observeHeldInteractions() } returns flow
        }
        val viewModel = HeldInteractionsViewModel(session)
        composeTestRule.setContent {
            MycorrhizalTheme { HeldInteractionsPrompt(viewModel) }
        }
        composeTestRule.onNodeWithTag("held-later").assertDoesNotExist()

        flow.value = HeldInteractions(1, null, "https://b.example")
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("held-same-server").performClick()
        composeTestRule.waitForIdle()

        coVerify(exactly = 1) { session.resolveHeldInteractions(true) }
    }
}
