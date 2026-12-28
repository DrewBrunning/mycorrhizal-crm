package com.mycorrhizal.crm.feature.timeline

import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.mycorrhizal.crm.domain.repository.HeldGroup
import com.mycorrhizal.crm.domain.repository.LostItem
import com.mycorrhizal.crm.domain.repository.UnsentItem
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h2000dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class UnsentScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val unsent = FakeUnsentRepository()
    private var recovery = FakeRecoveryRepository()
    private val held = FakeHeldRepository()
    private val opened = mutableListOf<Int>()
    private val saved = mutableListOf<LostItem>()
    private val edited = mutableListOf<UnsentItem>()
    private var backs = 0

    private fun show(vararg losses: LostItem, dropped: Int = 0) {
        recovery = FakeRecoveryRepository(*losses)
        recovery.losses.value = recovery.losses.value.copy(dropped = dropped)
        display()
    }

    private fun display() {
        val viewModel = UnsentViewModel(unsent, recovery, held)
        val sheet = UnsentSheetViewModel(unsent)
        composeTestRule.setContent {
            MycorrhizalTheme {
                UnsentScreen(
                    onBack = { backs++ },
                    onEditUnsent = { edited += it },
                    onOpenContact = { opened += it },
                    onSaveAgain = { saved += it },
                    viewModel = viewModel,
                    sheetModel = { sheet }
                )
            }
        }
        composeTestRule.waitForIdle()
    }

    /** Taps a list entry or button by part of its text. */
    private fun press(text: String) {
        composeTestRule.onNodeWithText(text, substring = true).performScrollTo().performClick()
        composeTestRule.waitForIdle()
    }

    private fun tap(text: String) {
        composeTestRule.onNodeWithText(text).performClick()
        composeTestRule.waitForIdle()
    }

    private fun shows(text: String) =
        composeTestRule.onAllNodesWithText(text, substring = true)[0].assertExists()

    private fun hidden(text: String) =
        composeTestRule.onNodeWithText(text, substring = true).assertDoesNotExist()

    @Test
    fun `with nothing at all it says so and offers no menu`() {
        show()

        shows("Unsent items")
        shows("Not sent yet")
        shows("Nothing is waiting to be sent.")
        shows("Possible losses")
        shows("without confirmation from the server")
        composeTestRule.onNodeWithContentDescription("More options").assertDoesNotExist()
        composeTestRule.onNodeWithContentDescription("Back").performClick()
        assertEquals(1, backs)
    }

    @Test
    fun `unsent items are listed with their contacts and open the sheet`() {
        unsent.items.value = listOf(unsentNote("a", ann, text = "Call her"))
        show()

        hidden("Nothing is waiting")
        shows("Ann")
        composeTestRule.onNodeWithText("Call her", substring = true).performClick()
        composeTestRule.waitForIdle()
        tap("Edit")

        assertEquals(listOf("a"), edited.map { it.localId })
    }

    @Test
    fun `each kind of loss says what it was and why it is here`() {
        show(
            lostNote("n", ann, text = "Her new address", mayHaveBeenSent = true),
            lostActivity("a", ben),
            lostCall("c"),
            unreadable("u"),
            dropped = 2
        )

        shows("Her new address")
        shows("Ann")
        shows("You discarded it on 05.11.2026")
        shows("It may already be on the server.")
        shows("Lunch")
        shows("Utrecht")
        shows("Missed call")
        shows("+4912345")
        shows("Removed on 05.11.2026 because too many were waiting")
        shows("{raw u")
        shows("Could not be read after an app update")
        shows("2 older calls and texts were dropped from this list.")
    }

    @Test
    fun `an evicted call says who it was with and why it is here`() {
        show(lostCall("c", ann))

        shows("Missed call")
        shows("+4912345")
        shows("Ann")
        shows("Removed on 05.11.2026 because too many were waiting")
        shows("It may already be on the server.")
    }

    @Test
    fun `an evicted call without a contact shows its number`() {
        show(lostCall("c"))

        shows("Missed call")
        shows("+4912345")
        hidden("Ann")
        shows("Removed on 05.11.2026 because too many were waiting")
    }

    @Test
    fun `an evicted message says who it was with and why it is here`() {
        show(lostMessage("m", ann))

        shows("Message")
        shows("+4967890")
        shows("Ann")
        shows("Removed on 05.11.2026 because too many were waiting")
    }

    @Test
    fun `an evicted message without a contact shows its number`() {
        show(lostMessage("m"))

        shows("+4967890")
        hidden("Ann")
        shows("Removed on 05.11.2026 because too many were waiting")
    }

    @Test
    fun `opening the screen marks the losses seen`() {
        show(lostNote("n", seen = false))

        assertEquals(listOf("markSeen"), recovery.calls)
    }

    @Test
    fun `copy text puts a sensitive clip on the clipboard`() {
        show(lostActivity("a", ann))

        press("Lunch")
        tap("Copy text")

        val clip = ApplicationProvider.getApplicationContext<Context>()
            .getSystemService(ClipboardManager::class.java).primaryClip!!
        assertEquals("Lunch\nUtrecht\nabout the trip", clip.getItemAt(0).text.toString())
        assertEquals(
            true,
            clip.description.extras.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE)
        )
    }

    @Test
    fun `open contact has a row for each contact`() {
        show(lostActivity("a", ann, ben))

        press("Lunch")
        composeTestRule.onNodeWithText("Open Ann").assertExists()
        tap("Open Ben")

        assertEquals(listOf(ben.id), opened)
    }

    @Test
    fun `without a contact there is nothing to open`() {
        show(lostCall("c"))

        press("Missed call")

        composeTestRule.onNodeWithText("Open", substring = true).assertDoesNotExist()
        composeTestRule.onNodeWithText("Save again").assertExists()
    }

    @Test
    fun `save again hands over the entry and keeps it`() {
        show(lostNote("n", ann))

        press("lost n")
        tap("Save again")

        assertEquals(listOf("n"), saved.map { it.id })
        assertEquals(emptyList<String>(), recovery.calls)
        composeTestRule.onNodeWithText("Copy text").assertDoesNotExist()
    }

    @Test
    fun `an unreadable entry offers only copy and remove`() {
        show(unreadable("u"))

        press("{raw u")

        composeTestRule.onNodeWithText("Copy text").assertExists()
        composeTestRule.onNodeWithText("Remove").assertExists()
        composeTestRule.onNodeWithText("Save again").assertDoesNotExist()
    }

    @Test
    fun `remove asks first`() {
        show(lostNote("n"))
        press("lost n")

        tap("Remove")
        tap("Cancel")
        assertEquals(emptyList<String>(), recovery.calls)

        tap("Remove")
        composeTestRule.onNodeWithText("Remove this entry?").assertExists()
        composeTestRule.onAllNodesWithText("Remove")[1].performClick()
        composeTestRule.waitForIdle()

        assertEquals(listOf("remove:n"), recovery.calls)
        hidden("lost n")
    }

    @Test
    fun `remove all asks first and names the count`() {
        show(lostNote("a"), lostNote("b"))

        composeTestRule.onNodeWithContentDescription("More options").performClick()
        tap("Remove all")
        shows("2 possible losses will be permanently deleted")
        tap("Cancel")
        assertEquals(emptyList<String>(), recovery.calls)

        composeTestRule.onNodeWithContentDescription("More options").performClick()
        tap("Remove all")
        composeTestRule.onAllNodesWithText("Remove all")[1].performClick()
        composeTestRule.waitForIdle()

        assertEquals(listOf("removeAll"), recovery.calls)
    }

    @Test
    fun `an unopenable database explains itself and deletes only after a yes`() {
        recovery.available.value = false
        display()

        shows("Unsent items could not be opened on this phone.")
        hidden("Possible losses")
        press("Try again")
        press("Delete unsent items")
        shows("They will be permanently deleted. This cannot be undone.")
        tap("Cancel")
        assertEquals(listOf("retryOpen"), recovery.calls)

        press("Delete unsent items")
        composeTestRule.onAllNodesWithText("Delete unsent items")[2].performClick()
        composeTestRule.waitForIdle()

        assertEquals(listOf("retryOpen", "deleteUnreadable"), recovery.calls)
        shows("Nothing is waiting to be sent.")
    }

    // --- Issue #4327: items held for another server address ----------------------

    private fun holdNote(vararg interactions: Int) {
        held.group.value = HeldGroup(
            oldServerUrl = "https://a.example",
            newServerUrl = "https://b.example",
            items = listOf(unsentNote("h", ann, text = "Her new address")),
            interactions = interactions.sum()
        )
    }

    @Test
    fun `held items bring the question to the top of the screen`() {
        holdNote()
        show()

        shows("Is this the same server?")
        shows(
            "1 unsent item was written for https://a.example. You are now signed in to " +
                "https://b.example."
        )
        hidden("Nothing is waiting to be sent.")
        tap("Same server, new address")
        assertEquals(listOf("same:https://a.example"), held.calls)
    }

    @Test
    fun `a held item offers only copy and discard, and discard asks first`() {
        holdNote()
        show()

        shows("Her new address")
        shows("Ann")
        hidden("Waiting to send")
        composeTestRule.onNodeWithText("Edit").assertDoesNotExist()
        composeTestRule.onNodeWithText("Try again").assertDoesNotExist()
        composeTestRule.onNodeWithText("Send again").assertDoesNotExist()
        press("Her new address")
        composeTestRule.onNodeWithText("Edit").assertDoesNotExist()

        tap("Copy text")
        assertEquals("Her new address", clipboardText())

        tap("Discard")
        shows("Discard this note?")
        tap("Cancel")
        assertEquals(emptyList<String>(), unsent.calls)
        tap("Discard")
        composeTestRule.onNode(hasText("Discard") and hasAnyAncestor(isDialog())).performClick()
        composeTestRule.waitForIdle()
        assertEquals(listOf("discardHeld:h"), unsent.calls)
    }

    @Test
    fun `discard all asks first`() {
        holdNote(2)
        show()

        shows("3 unsent items were written for https://a.example.")
        shows("Includes 2 calls or texts")
        tap("Discard all")
        shows("Discard all held items?")
        shows("Calls and texts are removed from the queue and stay under Possible losses.")
        tap("Cancel")
        assertEquals(emptyList<String>(), held.calls)

        tap("Discard all")
        composeTestRule.onNode(hasText("Discard all") and hasAnyAncestor(isDialog()))
            .performClick()
        composeTestRule.waitForIdle()
        assertEquals(listOf("discardAll:https://a.example"), held.calls)
    }

    @Test
    fun `an unknown old address is described, not shown as blank`() {
        held.group.value = HeldGroup(null, "https://b.example", interactions = 1)
        show()

        shows("1 unsent item was written for an earlier server address.")
    }

    private fun clipboardText(): String? = ApplicationProvider.getApplicationContext<Context>()
        .getSystemService(ClipboardManager::class.java)
        .primaryClip?.getItemAt(0)?.text?.toString()
}
