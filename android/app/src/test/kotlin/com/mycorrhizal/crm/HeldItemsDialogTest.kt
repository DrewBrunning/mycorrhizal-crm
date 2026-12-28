package com.mycorrhizal.crm

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.mycorrhizal.crm.domain.repository.HeldGroup
import com.mycorrhizal.crm.domain.repository.HeldRepository
import com.mycorrhizal.crm.testing.MainDispatcherRule
import com.mycorrhizal.crm.ui.components.HELD_ANSWER_DELAY_MS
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

private fun group(old: String?, interactions: Int) =
    HeldGroup(old, "https://b.example", interactions = interactions)

private fun repository(question: MutableStateFlow<HeldGroup?>) =
    mockk<HeldRepository>(relaxed = true) {
        every { observeQuestion() } returns question
    }

/** Issues #4316 and #4327: "Is this the same server?" */
@OptIn(ExperimentalCoroutinesApi::class)
class HeldItemsViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val flow = MutableStateFlow<HeldGroup?>(null)
    private val held = repository(flow)

    @Test
    fun `the question follows the repository and each answer is passed on`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = HeldItemsViewModel(held)
            advanceUntilIdle()
            assertNull(vm.question.value)
            vm.onSameServer()
            advanceUntilIdle()
            coVerify(exactly = 0) { held.sameServer(any()) }

            val question = group("https://a.example", 2)
            flow.value = question
            advanceUntilIdle()
            assertEquals(question, vm.question.value)

            vm.onSameServer()
            vm.onNotTheSame()
            advanceUntilIdle()
            coVerify(exactly = 1) { held.sameServer(question) }
            coVerify(exactly = 1) { held.notTheSame() }
        }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HeldItemsDialogTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val answers = mutableListOf<String>()

    private fun show(held: HeldGroup) = composeTestRule.setContent {
        MycorrhizalTheme {
            HeldItemsDialog(
                held = held,
                onSameServer = { answers += "same" },
                onNotTheSame = { answers += "not" }
            )
        }
    }

    @Test
    fun `it names both addresses and the combined count, and offers two answers`() {
        show(group("https://a.example", 3))

        composeTestRule.onNodeWithText("Is this the same server?").assertIsDisplayed()
        composeTestRule.onNodeWithText(
            "3 unsent items were written for https://a.example. You are now signed in to " +
                "https://b.example. If this is a different server, they could be saved on the " +
                "wrong contacts."
        ).assertIsDisplayed()

        composeTestRule.onNodeWithTag("held-same-server").performClick()
        composeTestRule.onNodeWithTag("held-not-same").performClick()
        assertEquals(listOf("same", "not"), answers)
    }

    @Test
    fun `an unknown old address is described, not shown as blank`() {
        show(group(null, 1))

        composeTestRule.onNodeWithText(
            "1 unsent item was written for an earlier server address. You are now signed in " +
                "to https://b.example. If this is a different server, it could be saved on the " +
                "wrong contact."
        ).assertIsDisplayed()
    }

    @Test
    fun `a double tap answers once, and the next group only after a moment`() {
        var held by mutableStateOf(group("https://a.example", 2))
        composeTestRule.setContent {
            MycorrhizalTheme {
                HeldItemsQuestion(
                    held = held,
                    onSameServer = { answers += "same" },
                    onNotTheSame = { answers += "not" }
                )
            }
        }

        composeTestRule.onNodeWithTag("held-same-server").performClick()
        composeTestRule.onNodeWithTag("held-not-same").performClick()
        assertEquals(listOf("same"), answers)

        composeTestRule.mainClock.autoAdvance = false
        held = group(null, 1)
        composeTestRule.mainClock.advanceTimeByFrame()
        composeTestRule.onNodeWithTag("held-not-same").performClick()
        assertEquals(listOf("same"), answers)

        composeTestRule.mainClock.advanceTimeBy(HELD_ANSWER_DELAY_MS * 2)
        composeTestRule.onNodeWithTag("held-not-same").performClick()
        composeTestRule.mainClock.advanceTimeByFrame()
        assertEquals(listOf("same", "not"), answers)
    }

    @Test
    fun `once answered not the same, the prompt stays away`() {
        val flow = MutableStateFlow<HeldGroup?>(null)
        val held = repository(flow)
        val viewModel = HeldItemsViewModel(held)
        composeTestRule.setContent { MycorrhizalTheme { HeldItemsPrompt(viewModel) } }
        composeTestRule.onNodeWithTag("held-not-same").assertDoesNotExist()

        flow.value = group("https://a.example", 1)
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("held-not-same").performClick()
        composeTestRule.waitForIdle()
        coVerify(exactly = 1) { held.notTheSame() }

        // The repository withdraws the question for the rest of the sign-in.
        flow.value = null
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("held-not-same").assertDoesNotExist()
    }
}
