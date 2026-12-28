package com.mycorrhizal.crm.feature.timeline

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.mycorrhizal.crm.domain.repository.UnsentItem
import com.mycorrhizal.crm.model.network.Activity
import com.mycorrhizal.crm.model.network.Note
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "h900dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class UnsentScreensTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val note = listOf(unsentNote("n", ann, text = "queued text"))
    private val activity = listOf(unsentActivity("a", ann, title = "queued lunch"))
    private val offline = ApiError.Network(java.io.IOException("offline"))

    private fun show(content: @Composable () -> Unit) =
        composeTestRule.setContent { MycorrhizalTheme { content() } }

    private fun queuedRow(text: String) =
        composeTestRule.onNodeWithContentDescription(text, substring = true)

    private fun assertAbsent(text: String) =
        composeTestRule.onNodeWithText(text).assertDoesNotExist()

    private fun assertPresent(text: String) =
        composeTestRule.onNodeWithText(text).assertIsDisplayed()

    @Test
    fun `notes with only a queued note show it and no empty state`() {
        show { NotesScreenContent(NotesUiState(contactId = 5, unsent = note)) }

        assertPresent("Not sent yet")
        queuedRow("queued text").assertIsDisplayed()
        assertAbsent("No notes yet")
    }

    @Test
    fun `notes show the queued note above server notes`() {
        show {
            NotesScreenContent(
                NotesUiState(
                    contactId = 5,
                    notes = listOf(Note(id = 1, content = "server text")),
                    unsent = note,
                    showingSavedData = true
                )
            )
        }

        val queued = queuedRow("queued text").fetchSemanticsNode().positionInRoot.y
        val server = composeTestRule.onNodeWithText("server text")
            .fetchSemanticsNode().positionInRoot.y
        assertTrue(queued < server)
    }

    @Test
    fun `notes that fail to load keep the queued note, the error and Retry`() {
        var retried = 0
        show {
            NotesScreenContent(
                NotesUiState(contactId = 5, unsent = note, error = offline),
                onRefresh = { retried++ }
            )
        }

        queuedRow("queued text").assertIsDisplayed()
        composeTestRule.onNodeWithText("Retry").performClick()
        assertEquals(1, retried)
    }

    @Test
    fun `a searched notes list hides the queued note`() {
        show { NotesScreenContent(NotesUiState(contactId = 5, unsent = note, searchQuery = "z")) }

        assertAbsent("Not sent yet")
    }

    @Test
    fun `the notes inbox shows contact names, without the empty state`() {
        show { NotesInboxScreenContent(NotesInboxUiState(unsent = note)) }

        queuedRow("Ann").assertIsDisplayed()
        assertAbsent("No notes yet")
    }

    @Test
    fun `the notes inbox keeps the queued note beside an error`() {
        show { NotesInboxScreenContent(NotesInboxUiState(unsent = note, error = offline)) }

        queuedRow("queued text").assertIsDisplayed()
        assertPresent("Retry")
    }

    @Test
    fun `the notes inbox shows the group above server notes`() {
        show {
            NotesInboxScreenContent(
                NotesInboxUiState(notes = listOf(Note(id = 1, content = "server")), unsent = note)
            )
        }

        assertPresent("Not sent yet")
    }

    @Test
    fun `activities show the queued activity without the empty state`() {
        show { ActivitiesScreenContent(ActivitiesUiState(contactId = 5, unsent = activity)) }

        queuedRow("queued lunch").assertIsDisplayed()
        assertAbsent("No activities yet")
    }

    @Test
    fun `activities keep the queued activity beside an error and Retry`() {
        show {
            ActivitiesScreenContent(
                ActivitiesUiState(contactId = 5, unsent = activity, error = offline)
            )
        }

        queuedRow("queued lunch").assertIsDisplayed()
        assertPresent("Retry")
    }

    @Test
    fun `activities show the group above server activities`() {
        show {
            ActivitiesScreenContent(
                ActivitiesUiState(
                    contactId = 5,
                    activities = listOf(Activity(id = 1, title = "server")),
                    unsent = activity
                )
            )
        }

        assertPresent("Not sent yet")
    }

    @Test
    fun `the activities inbox names contacts and keeps the error and Retry`() {
        show {
            ActivitiesInboxScreenContent(
                ActivitiesInboxUiState(unsent = activity, error = offline)
            )
        }

        queuedRow("Ann").assertIsDisplayed()
        assertPresent("Retry")
        assertAbsent("No activities yet")
    }

    @Test
    fun `the activities inbox shows the group above server activities`() {
        show {
            ActivitiesInboxScreenContent(
                ActivitiesInboxUiState(
                    activities = listOf(Activity(id = 1, title = "server")),
                    unsent = activity
                )
            )
        }

        assertPresent("Not sent yet")
    }

    @Test
    fun `the explorer shows queued items without its empty state`() {
        show { TimelineExplorerContent(TimelineExplorerUiState(contactId = 5, unsent = note)) }

        queuedRow("queued text").assertIsDisplayed()
        assertAbsent("No events match these filters")
    }

    @Test
    fun `the explorer keeps queued items beside an error and Retry`() {
        show {
            TimelineExplorerContent(
                TimelineExplorerUiState(contactId = 5, unsent = note, error = offline)
            )
        }

        queuedRow("queued text").assertIsDisplayed()
        assertPresent("Retry")
    }

    @Test
    fun `the explorer shows the group above server events`() {
        show {
            TimelineExplorerContent(
                TimelineExplorerUiState(
                    contactId = 5,
                    items = listOf(TimelineItem.NoteItem(Note(id = 1, content = "server"))),
                    unsent = note
                )
            )
        }

        assertPresent("Not sent yet")
    }

    @Test
    fun `an item queued while the list rests at the top appears in view`() {
        var state by mutableStateOf(
            NotesScreenState(
                (1..30).map { Note(id = it, content = "server $it") }
            )
        )
        show {
            NotesScreenContent(
                NotesUiState(contactId = 5, notes = state.notes, unsent = state.unsent)
            )
        }
        composeTestRule.onNodeWithText("server 1").assertIsDisplayed()

        state = state.copy(unsent = note)

        queuedRow("queued text").assertIsDisplayed()
    }

    private data class NotesScreenState(
        val notes: List<Note>,
        val unsent: List<UnsentItem> = emptyList()
    )
}
