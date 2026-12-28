package com.mycorrhizal.crm

import android.app.Application
import androidx.compose.material3.Text
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.navigation.compose.ComposeNavigator
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.testing.TestNavHostController
import androidx.test.core.app.ApplicationProvider
import com.mycorrhizal.crm.domain.repository.HeldRepository
import com.mycorrhizal.crm.domain.repository.LossReason
import com.mycorrhizal.crm.domain.repository.Losses
import com.mycorrhizal.crm.domain.repository.LostContent
import com.mycorrhizal.crm.domain.repository.LostItem
import com.mycorrhizal.crm.domain.repository.LostKind
import com.mycorrhizal.crm.domain.repository.RecoveryRepository
import com.mycorrhizal.crm.domain.repository.UnsentContact
import com.mycorrhizal.crm.domain.repository.UnsentItem
import com.mycorrhizal.crm.domain.repository.UnsentKind
import com.mycorrhizal.crm.domain.repository.UnsentRepository
import com.mycorrhizal.crm.domain.repository.UnsentState
import com.mycorrhizal.crm.domain.repository.UnsentSummary
import com.mycorrhizal.crm.feature.timeline.UnsentSheetViewModel
import com.mycorrhizal.crm.feature.timeline.UnsentViewModel
import com.mycorrhizal.crm.model.network.NoteInput
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.time.Instant
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** ADR 0052: where the Unsent items screen leads. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w400dp-h2000dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class UnsentDestinationTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val queued = UnsentItem(
        localId = "q1",
        kind = UnsentKind.NOTE,
        contacts = listOf(UnsentContact(7, "Bo")),
        note = NoteInput(content = "waiting text"),
        activity = null,
        entryDate = null,
        createdAt = Instant.EPOCH,
        state = UnsentState.PENDING,
        neverSent = true,
        serverKeepsFailing = false,
        failure = null,
        canRetryFailure = false
    )

    private val lost = LostItem(
        id = "l1",
        kind = LostKind.NOTE,
        reason = LossReason.DISCARDED,
        contacts = listOf(UnsentContact(9, "Cy")),
        content = LostContent.Note(NoteInput(content = "lost text")),
        lostAt = Instant.EPOCH,
        mayHaveBeenSent = false,
        seen = true
    )

    private val unsent = mockk<UnsentRepository>(relaxUnitFun = true) {
        every { observeItems() } returns flowOf(listOf(queued))
        coEvery { beginEdit("q1") } returns queued
    }

    private val recovery = mockk<RecoveryRepository> {
        every { observeLosses() } returns flowOf(Losses(listOf(lost)))
        every { observeSummary() } returns flowOf(UnsentSummary())
    }

    private lateinit var navController: TestNavHostController

    private fun show() {
        navController = TestNavHostController(ApplicationProvider.getApplicationContext())
        val model = UnsentViewModel(
            unsent,
            recovery,
            mockk<HeldRepository> { every { observeGroup() } returns flowOf(null) }
        )
        val sheet = UnsentSheetViewModel(unsent)
        composeTestRule.setContent {
            MycorrhizalTheme {
                navController.navigatorProvider.addNavigator(ComposeNavigator())
                NavHost(navController = navController, startDestination = "data") {
                    composable("data") { Text("Data") }
                    unsentDestination(navController, model = { model }, sheetModel = { sheet })
                    composable("contacts/{contactId}") { Text("contact") }
                    composable("contacts/{contactId}/notes/new?queuedId={queuedId}") {
                        Text("note form")
                    }
                }
            }
        }
        composeTestRule.runOnIdle { navController.navigate(UNSENT_ROUTE) }
        composeTestRule.waitForIdle()
    }

    private fun tap(text: String) {
        composeTestRule.onNodeWithText(text, substring = true).performClick()
        composeTestRule.waitForIdle()
    }

    private fun argument(name: String) =
        navController.currentBackStackEntry?.arguments?.getString(name)

    @Test
    fun `back returns to Data`() {
        show()

        composeTestRule.onNodeWithContentDescription("Back").performClick()
        composeTestRule.waitForIdle()

        assertEquals("data", navController.currentBackStackEntry?.destination?.route)
    }

    @Test
    fun `editing an unsent item opens its form`() {
        show()

        tap("waiting text")
        tap("Edit")

        composeTestRule.onNodeWithText("note form").assertExists()
        assertEquals("q1", argument("queuedId"))
    }

    @Test
    fun `open contact goes to the contact`() {
        show()

        tap("lost text")
        tap("Open Cy")

        assertEquals("9", argument("contactId"))
    }

    @Test
    fun `save again opens the create form for the entry`() {
        show()

        tap("lost text")
        tap("Save again")

        composeTestRule.onNodeWithText("note form").assertExists()
        assertEquals("9", argument("contactId"))
    }
}
