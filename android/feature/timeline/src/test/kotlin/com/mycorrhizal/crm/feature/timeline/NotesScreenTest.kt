package com.mycorrhizal.crm.feature.timeline

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.SavedStateHandle
import com.mycorrhizal.crm.domain.repository.ContactNotesPage
import com.mycorrhizal.crm.domain.repository.NoteRepository
import com.mycorrhizal.crm.model.network.Note
import com.mycorrhizal.crm.model.network.NoteImage
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import io.mockk.coEvery
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

// M19: the per-contact notes list's search/date filters, load-more, and
// delete-confirmation (M17's rule), driving the real NotesScreenContent.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w480dp-h1200dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NotesScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun setContent(
        state: NotesUiState,
        onEditNote: (Int) -> Unit = {},
        onDelete: (Int) -> Unit = {},
        onSearchChange: (String) -> Unit = {},
        onFromDateChange: (String) -> Unit = {},
        onToDateChange: (String) -> Unit = {},
        onLoadMore: () -> Unit = {},
        onRefresh: () -> Unit = {}
    ) {
        composeTestRule.setContent {
            MycorrhizalTheme {
                NotesScreenContent(
                    uiState = state,
                    onRefresh = onRefresh,
                    onEditNote = onEditNote,
                    onSearchChange = onSearchChange,
                    onFromDateChange = onFromDateChange,
                    onToDateChange = onToDateChange,
                    onLoadMore = onLoadMore,
                    onDelete = onDelete
                )
            }
        }
    }

    @Test
    fun `an error over a populated list is shown as a localized snackbar`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                NotesScreenContent(
                    uiState = NotesUiState(
                        isLoading = false,
                        notes = listOf(Note(id = 1, content = "Buy milk")),
                        error = ApiError.Client(404, "gone")
                    ),
                    onEditNote = {},
                    onSearchChange = {},
                    onFromDateChange = {},
                    onToDateChange = {},
                    onLoadMore = {},
                    onDelete = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Not found").assertIsDisplayed()
    }

    @Test
    fun `shows empty state when no notes`() {
        setContent(NotesUiState(contactId = 5, notes = emptyList()))
        composeTestRule.onNodeWithText("No notes yet").assertIsDisplayed()
    }

    @Test
    fun `a note with images renders its thumbnails`() {
        setContent(
            NotesUiState(
                contactId = 5,
                notes = listOf(Note(id = 3, content = "Loves climbing")),
                imagesByNote = mapOf(
                    3 to listOf(NoteImage(id = 9, noteId = 3, thumbnailUrl = "/thumb"))
                )
            )
        )
        composeTestRule.onNodeWithContentDescription("Note photo").assertExists()
    }

    // Issue #1760: the unfiltered empty state carries the create action; a
    // filtered "no results" does not (creating would not fix the filter).
    @Test
    fun `empty state offers the create-note action`() {
        var created = 0
        composeTestRule.setContent {
            MycorrhizalTheme {
                NotesScreenContent(
                    uiState = NotesUiState(contactId = 5, notes = emptyList()),
                    onCreateNote = { created += 1 }
                )
            }
        }
        composeTestRule.onNodeWithText(
            "Notes capture what you want to remember about someone."
        ).assertIsDisplayed()
        composeTestRule.onNodeWithText("New note").performClick()
        assertEquals(1, created)
    }

    @Test
    fun `filtered no-results state offers no create action`() {
        setContent(NotesUiState(contactId = 5, notes = emptyList(), searchQuery = "zzz"))
        composeTestRule.onNodeWithText("New note").assertDoesNotExist()
    }

    @Test
    fun `shows a no-results message when filters are active`() {
        setContent(NotesUiState(contactId = 5, notes = emptyList(), searchQuery = "zzz"))
        composeTestRule.onNodeWithText("No notes match your filters").assertIsDisplayed()
    }

    @Test
    fun `shows the missing-id message when the contact id did not resolve`() {
        // Regression: the missing-contact-id state sets errorRes with
        // error == null. If the generic empty branch is ordered first it wins
        // and hides the real cause behind "No notes yet".
        setContent(
            NotesUiState(
                contactId = 0,
                notes = emptyList(),
                errorRes = R.string.note_error_missing_id
            )
        )
        composeTestRule.onNodeWithText("Missing contact id").assertIsDisplayed()
        composeTestRule.onNodeWithText("No notes yet").assertDoesNotExist()
    }

    @Test
    fun `shows note list items`() {
        setContent(
            NotesUiState(
                contactId = 5,
                notes = listOf(
                    Note(id = 3, content = "Loves climbing"),
                    Note(id = 4, content = "Met at conference")
                )
            )
        )
        composeTestRule.onNodeWithText("Loves climbing").assertIsDisplayed()
        composeTestRule.onNodeWithText("Met at conference").assertIsDisplayed()
    }

    @Test
    fun `tapping a note invokes the edit callback`() {
        var editedId: Int? = null
        setContent(
            NotesUiState(contactId = 5, notes = listOf(Note(id = 3, content = "Loves climbing"))),
            onEditNote = { editedId = it }
        )
        composeTestRule.onNodeWithText("Loves climbing").performClick()
        assertEquals(3, editedId)
    }

    @Test
    fun `typing in the search field invokes onSearchChange`() {
        var query = ""
        setContent(
            NotesUiState(contactId = 5, notes = emptyList()),
            onSearchChange = { query = it }
        )
        composeTestRule.onNodeWithText("Search notes").performTextInput("climb")
        assertEquals("climb", query)
    }

    @Test
    fun `picking a from date invokes the callback`() {
        var from = ""
        setContent(
            NotesUiState(contactId = 5, notes = emptyList(), fromDate = "2026-08-01"),
            onFromDateChange = { from = it }
        )
        composeTestRule.onNodeWithTag("timeline-from-date-picker-open").performClick()
        composeTestRule.onNodeWithText("Confirm").performClick()
        assertEquals("2026-08-01", from)
    }

    @Test
    fun `picking a to date invokes the callback`() {
        var to = ""
        setContent(
            NotesUiState(contactId = 5, notes = emptyList(), toDate = "2026-08-10"),
            onToDateChange = { to = it }
        )
        composeTestRule.onNodeWithTag("timeline-to-date-picker-open").performClick()
        composeTestRule.onNodeWithText("Confirm").performClick()
        assertEquals("2026-08-10", to)
    }

    @Test
    fun `delete asks first -- tapping delete shows a confirmation and does not call onDelete`() {
        var deletedId: Int? = null
        setContent(
            NotesUiState(contactId = 5, notes = listOf(Note(id = 3, content = "Loves climbing"))),
            onDelete = { deletedId = it }
        )
        composeTestRule.onNodeWithContentDescription("Delete Loves climbing").performClick()

        composeTestRule.onNodeWithText("Delete note?").assertIsDisplayed()
        // The confirmation is up; the repository call has NOT happened.
        assertNull(deletedId)
    }

    @Test
    fun `cancel is inert -- dismissing the confirmation issues no call and leaves the item present`() {
        var deletedId: Int? = null
        setContent(
            NotesUiState(contactId = 5, notes = listOf(Note(id = 3, content = "Loves climbing"))),
            onDelete = { deletedId = it }
        )
        composeTestRule.onNodeWithContentDescription("Delete Loves climbing").performClick()
        composeTestRule.onNodeWithText("Cancel").performClick()

        assertNull(deletedId)
        composeTestRule.onNodeWithText("Loves climbing").assertIsDisplayed()
    }

    @Test
    fun `confirming the dialog calls onDelete with the right id`() {
        var deletedId: Int? = null
        setContent(
            NotesUiState(contactId = 5, notes = listOf(Note(id = 3, content = "Loves climbing"))),
            onDelete = { deletedId = it }
        )
        composeTestRule.onNodeWithContentDescription("Delete Loves climbing").performClick()
        // The dialog's confirm TextButton ("Delete") is the only exact-match
        // text node once the dialog is up — the row affordance is an icon.
        composeTestRule.onNodeWithText("Delete").performClick()

        assertEquals(3, deletedId)
    }

    @Test
    fun `a load more button appears with a next cursor and calls back on tap`() {
        var loadMoreCalls = 0
        setContent(
            NotesUiState(
                contactId = 5,
                notes = listOf(Note(id = 3, content = "Loves climbing")),
                nextCursor = "cursor-2"
            ),
            onLoadMore = { loadMoreCalls++ }
        )
        composeTestRule.onNodeWithText("Load more").performClick()
        assertEquals(1, loadMoreCalls)
    }

    // --- Top-level NotesScreen against a real ViewModel ----------------------
    //
    // `onRefresh = viewModel::load` (line 77) is only evaluated when the real
    // top-level screen wires a real ViewModel; the content tests above pass
    // their own callbacks. Construct the VM directly (mockk repository, no Hilt
    // container) as NotesViewModelTest does.
    @Test
    fun `top-level screen renders the view model's notes`() {
        val repository = mockk<NoteRepository>()
        coEvery {
            repository.listForContact(
                1,
                null,
                null,
                null,
                null,
                null
            )
        } returns Result.success(
            ContactNotesPage(
                notes = listOf(Note(id = 3, content = "Loves climbing")),
                nextCursor = null
            )
        )
        val viewModel = NotesViewModel(
            repository,
            FakeUnsentRepository(),
            SavedStateHandle(mapOf("contactId" to 1))
        )

        composeTestRule.setContent {
            MycorrhizalTheme {
                NotesScreen(
                    onBack = {},
                    onCreateNote = {},
                    onEditNote = {},
                    viewModel = viewModel
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Loves climbing").assertIsDisplayed()
    }

    // Issue #2134: note text is stored Markdown; the row shows it rendered, not as raw source.
    @Test
    fun `a note row renders Markdown instead of showing the raw markers`() {
        setContent(
            NotesUiState(
                contactId = 5,
                notes = listOf(Note(id = 3, content = "**Loves** climbing"))
            )
        )

        composeTestRule.onNodeWithText("Loves climbing").assertIsDisplayed()
    }

    @Test
    fun `an empty list with a load error offers Retry that refreshes`() {
        var refreshes = 0
        setContent(
            NotesUiState(
                contactId = 1,
                notes = emptyList(),
                error = ApiError.Client(400, "boom")
            ),
            onRefresh = { refreshes += 1 }
        )

        composeTestRule.onNodeWithText("Retry").performClick()

        org.junit.Assert.assertEquals(1, refreshes)
    }

    @Test
    fun `the missing contact id state has no Retry because retrying cannot help`() {
        setContent(
            NotesUiState(
                contactId = 0,
                notes = emptyList(),
                errorRes = R.string.note_error_missing_id
            )
        )

        composeTestRule.onNodeWithText("Missing contact id").assertIsDisplayed()
        composeTestRule.onNodeWithText("Retry").assertDoesNotExist()
    }

    @Test
    fun `cached contact notes show the saved-data banner`() {
        setContent(
            NotesUiState(
                contactId = 5,
                notes = listOf(Note(id = 3, content = "Saved")),
                showingSavedData = true,
                lastSyncedAt = "2026-12-18T12:00:00Z"
            )
        )
        composeTestRule.onNodeWithText("Showing saved data").assertIsDisplayed()
    }

    @Test
    fun `a live contact notes list shows no saved-data banner`() {
        setContent(
            NotesUiState(
                contactId = 5,
                notes = listOf(Note(id = 3, content = "Live"))
            )
        )
        composeTestRule.onNodeWithText("Showing saved data").assertDoesNotExist()
    }
}
