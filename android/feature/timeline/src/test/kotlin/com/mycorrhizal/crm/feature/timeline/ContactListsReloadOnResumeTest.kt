package com.mycorrhizal.crm.feature.timeline

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.mycorrhizal.crm.domain.repository.ActivityRepository
import com.mycorrhizal.crm.domain.repository.ContactActivitiesPage
import com.mycorrhizal.crm.domain.repository.ContactNotesPage
import com.mycorrhizal.crm.domain.repository.NoteRepository
import com.mycorrhizal.crm.model.network.Activity
import com.mycorrhizal.crm.model.network.Note
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A contact's notes and activities lists stay on the back stack beneath their create/edit forms,
 * so coming back from a save has to refetch or the list keeps showing what it had before.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ContactListsReloadOnResumeTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private class Owner : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle get() = registry
    }

    private val owner = Owner().apply { registry.currentState = Lifecycle.State.RESUMED }

    private fun leaveAndReturn() {
        composeTestRule.runOnIdle {
            owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
        composeTestRule.waitForIdle()
    }

    @Test
    fun `notes list shows a note saved while it was covered`() {
        val repository = mockk<NoteRepository>()
        coEvery { repository.listImages(any()) } returns Result.success(emptyList())
        coEvery {
            repository.listForContact(5, null, null, null, null, null)
        } returns Result.success(ContactNotesPage(notes = emptyList(), nextCursor = null))
        val viewModel = NotesViewModel(
            repository,
            FakeUnsentRepository(),
            SavedStateHandle(mapOf("contactId" to 5))
        )
        composeTestRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                MycorrhizalTheme {
                    NotesScreen(
                        onBack = {},
                        onCreateNote = {},
                        onEditNote = {},
                        viewModel = viewModel
                    )
                }
            }
        }
        composeTestRule.onNodeWithText("No notes yet").assertIsDisplayed()

        coEvery {
            repository.listForContact(5, null, null, null, null, null)
        } returns Result.success(
            ContactNotesPage(
                notes = listOf(Note(id = 1, content = "Likes tea")),
                nextCursor = null
            )
        )
        leaveAndReturn()

        composeTestRule.onNodeWithText("Likes tea").assertIsDisplayed()
    }

    @Test
    fun `activities list shows an activity saved while it was covered`() {
        val repository = mockk<ActivityRepository>()
        coEvery { repository.listImages(any()) } returns Result.success(emptyList())
        coEvery {
            repository.listForContact(5, null, null, null, null, null)
        } returns Result.success(
            ContactActivitiesPage(activities = emptyList(), nextCursor = null)
        )
        val viewModel = ActivitiesViewModel(
            repository,
            FakeUnsentRepository(),
            SavedStateHandle(mapOf("contactId" to 5))
        )
        composeTestRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                MycorrhizalTheme {
                    ActivitiesScreen(
                        onBack = {},
                        onCreateActivity = {},
                        onEditActivity = {},
                        onContactClick = {},
                        viewModel = viewModel
                    )
                }
            }
        }

        coEvery {
            repository.listForContact(5, null, null, null, null, null)
        } returns Result.success(
            ContactActivitiesPage(
                activities = listOf(Activity(id = 1, title = "Coffee")),
                nextCursor = null
            )
        )
        leaveAndReturn()

        composeTestRule.onNodeWithText("Coffee").assertIsDisplayed()
    }

    @Test
    fun `resuming before the first load settles does not fetch twice`() {
        val notes = mockk<NoteRepository>()
        val activities = mockk<ActivityRepository>()
        coEvery {
            notes.listForContact(5, null, null, null, null, null)
        } coAnswers { awaitCancellation() }
        coEvery {
            activities.listForContact(5, null, null, null, null, null)
        } coAnswers { awaitCancellation() }
        val handle = SavedStateHandle(mapOf("contactId" to 5))
        composeTestRule.runOnUiThread {
            NotesViewModel(notes, FakeUnsentRepository(), handle).onResumed()
            ActivitiesViewModel(activities, FakeUnsentRepository(), handle).onResumed()
        }
        composeTestRule.waitForIdle()

        coVerify(exactly = 1) { notes.listForContact(5, null, null, null, null, null) }
        coVerify(exactly = 1) { activities.listForContact(5, null, null, null, null, null) }
    }

    @Test
    fun `resuming during load more reloads the first page and clears the spinner`() {
        val notes = mockk<NoteRepository>()
        val activities = mockk<ActivityRepository>()
        coEvery { notes.listImages(any()) } returns Result.success(emptyList())
        coEvery { activities.listImages(any()) } returns Result.success(emptyList())
        coEvery {
            notes.listForContact(5, null, null, null, null, null)
        } returns Result.success(ContactNotesPage(notes = emptyList(), nextCursor = "next"))
        coEvery {
            notes.listForContact(5, "next", null, null, null, null)
        } coAnswers { awaitCancellation() }
        coEvery {
            activities.listForContact(5, null, null, null, null, null)
        } returns Result.success(
            ContactActivitiesPage(activities = emptyList(), nextCursor = "next")
        )
        coEvery {
            activities.listForContact(5, "next", null, null, null, null)
        } coAnswers { awaitCancellation() }
        val handle = SavedStateHandle(mapOf("contactId" to 5))
        val (notesViewModel, activitiesViewModel) = composeTestRule.runOnUiThread {
            NotesViewModel(notes, FakeUnsentRepository(), handle) to ActivitiesViewModel(
                activities,
                FakeUnsentRepository(),
                handle
            )
        }
        composeTestRule.waitForIdle()

        composeTestRule.runOnUiThread {
            notesViewModel.loadMore()
            activitiesViewModel.loadMore()
            notesViewModel.onResumed()
            activitiesViewModel.onResumed()
        }
        composeTestRule.waitForIdle()

        assertFalse(notesViewModel.uiState.value.isLoadingMore)
        assertFalse(activitiesViewModel.uiState.value.isLoadingMore)
    }

    @Test
    fun `resuming while a reload is in flight does not fetch again`() {
        val notes = mockk<NoteRepository>()
        val activities = mockk<ActivityRepository>()
        coEvery { notes.listImages(any()) } returns Result.success(emptyList())
        coEvery { activities.listImages(any()) } returns Result.success(emptyList())
        coEvery {
            notes.listForContact(5, null, null, null, null, null)
        } returns Result.success(ContactNotesPage(notes = emptyList(), nextCursor = null))
        coEvery {
            activities.listForContact(5, null, null, null, null, null)
        } returns Result.success(
            ContactActivitiesPage(activities = emptyList(), nextCursor = null)
        )
        val handle = SavedStateHandle(mapOf("contactId" to 5))
        val (notesViewModel, activitiesViewModel) = composeTestRule.runOnUiThread {
            NotesViewModel(notes, FakeUnsentRepository(), handle) to ActivitiesViewModel(
                activities,
                FakeUnsentRepository(),
                handle
            )
        }
        composeTestRule.waitForIdle()

        coEvery {
            notes.listForContact(5, null, null, null, null, null)
        } coAnswers { awaitCancellation() }
        coEvery {
            activities.listForContact(5, null, null, null, null, null)
        } coAnswers { awaitCancellation() }
        composeTestRule.runOnUiThread {
            notesViewModel.load()
            activitiesViewModel.load()
            notesViewModel.onResumed()
            activitiesViewModel.onResumed()
        }
        composeTestRule.waitForIdle()

        // The initial load plus the hanging reload; the resume added nothing.
        coVerify(exactly = 2) { notes.listForContact(5, null, null, null, null, null) }
        coVerify(exactly = 2) { activities.listForContact(5, null, null, null, null, null) }
    }
}
