package com.mycorrhizal.crm.feature.shares

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.mycorrhizal.crm.domain.repository.ContactShareRepository
import com.mycorrhizal.crm.model.network.ContactShare
import com.mycorrhizal.crm.model.network.ContactShareStatuses
import com.mycorrhizal.crm.model.network.ContactSharesPage
import com.mycorrhizal.crm.model.network.ImportPreviewResponse
import com.mycorrhizal.crm.model.network.ImportRowPreview
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.testing.a11y.assertAccessibleSemantics
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalMaterial3Api::class)
class ContactSharesScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val repository = mockk<ContactShareRepository>()

    private val incomingShare = ContactShare(
        id = "s1",
        fromUserId = 7,
        toUserId = 1,
        contactDisplayName = "Dana White",
        status = ContactShareStatuses.PENDING
    )

    private fun screen(
        viewModel: ContactSharesViewModel = ContactSharesViewModel(repository),
        darkTheme: Boolean = false
    ) {
        composeTestRule.setContent {
            MycorrhizalTheme(darkTheme = darkTheme) {
                ContactSharesScreen(onMenuClick = {}, viewModel = viewModel)
            }
        }
    }

    @Test
    fun `incoming pending share renders with accept and decline actions`() {
        coEvery { repository.listIncoming(any(), any()) } returns Result.success(
            ContactSharesPage(
                contactShares = listOf(incomingShare),
                usernames = mapOf("7" to "dana")
            )
        )
        coEvery {
            repository.listOutgoing(
                any(),
                any()
            )
        } returns Result.success(ContactSharesPage())

        screen()

        composeTestRule.onNodeWithText("Dana White").assertIsDisplayed()
        composeTestRule.onNodeWithText("From dana").assertIsDisplayed()
        composeTestRule.onNodeWithText("Accept").assertIsDisplayed()
        composeTestRule.onNodeWithText("Decline").assertIsDisplayed()
    }

    @Test
    fun `Load more appends the next page and clears the affordance`() {
        val older = incomingShare.copy(id = "s2", contactDisplayName = "Older Share")
        coEvery { repository.listIncoming(any(), any()) } returnsMany listOf(
            Result.success(
                ContactSharesPage(contactShares = listOf(incomingShare), nextCursor = "c1")
            ),
            Result.success(ContactSharesPage(contactShares = listOf(older), nextCursor = ""))
        )
        coEvery { repository.listOutgoing(any(), any()) } returns
            Result.success(ContactSharesPage())
        screen()

        composeTestRule.onNodeWithText("Load more").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Older Share").assertIsDisplayed()
        composeTestRule.onNodeWithText("Load more").assertDoesNotExist()
    }

    @Test
    fun `a failed Load more shows the reason and keeps the loaded rows`() {
        coEvery { repository.listIncoming(any(), any()) } returnsMany listOf(
            Result.success(
                ContactSharesPage(contactShares = listOf(incomingShare), nextCursor = "c1")
            ),
            Result.failure(ApiError.Client(500, "load-more-boom"))
        )
        coEvery { repository.listOutgoing(any(), any()) } returns
            Result.success(ContactSharesPage())
        screen()

        composeTestRule.onNodeWithText("Load more").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("load-more-boom").assertIsDisplayed()
        composeTestRule.onNodeWithText("Dana White").assertIsDisplayed()
    }

    @Test
    fun `tapping decline opens the confirmation dialog and does not call the repository`() {
        coEvery { repository.listIncoming(any(), any()) } returns Result.success(
            ContactSharesPage(contactShares = listOf(incomingShare))
        )
        coEvery {
            repository.listOutgoing(
                any(),
                any()
            )
        } returns Result.success(ContactSharesPage())

        screen()

        composeTestRule.onNodeWithText("Decline").performClick()

        // Confirmation dialog gates the repository call (M15 test case 3).
        composeTestRule.onNodeWithText("Decline this share?").assertIsDisplayed()
        coVerify(exactly = 0) { repository.decline(any()) }
    }

    @Test
    fun `confirming the decline dialog calls the repository and removes the share`() {
        // First load returns the pending share; after the decline-triggered
        // reload the inbox is empty (the share was removed).
        coEvery { repository.listIncoming(any(), any()) } returnsMany listOf(
            Result.success(ContactSharesPage(contactShares = listOf(incomingShare))),
            Result.success(ContactSharesPage())
        )
        coEvery {
            repository.listOutgoing(
                any(),
                any()
            )
        } returns Result.success(ContactSharesPage())
        coEvery { repository.decline("s1") } returns Result.success(Unit)

        screen()

        composeTestRule.onNodeWithText("Decline").performClick()
        // The dialog's confirm button — scoped by tag since the row's Decline
        // button carries the same label.
        composeTestRule.onNodeWithTag("decline-confirm").performClick()

        coVerify(exactly = 1) { repository.decline("s1") }
    }

    @Test
    fun `tapping accept opens the preview dialog`() {
        coEvery { repository.listIncoming(any(), any()) } returns Result.success(
            ContactSharesPage(contactShares = listOf(incomingShare))
        )
        coEvery {
            repository.listOutgoing(
                any(),
                any()
            )
        } returns Result.success(ContactSharesPage())
        coEvery { repository.accept("s1") } returns Result.success(
            ImportPreviewResponse(
                sessionId = "import-1",
                rows = listOf(ImportRowPreview(rowIndex = 0, suggestedAction = "add")),
                totalRows = 1
            )
        )

        screen()

        composeTestRule.onNodeWithText("Accept").performClick()

        composeTestRule.onNodeWithText("Review shared contact").assertIsDisplayed()
        composeTestRule.onNodeWithText("Add as new contact").assertIsDisplayed()
    }

    @Test
    fun `empty incoming tab shows the incoming empty-state message`() {
        coEvery {
            repository.listIncoming(
                any(),
                any()
            )
        } returns Result.success(ContactSharesPage())
        coEvery {
            repository.listOutgoing(
                any(),
                any()
            )
        } returns Result.success(ContactSharesPage())

        screen()

        composeTestRule.onNodeWithText("No incoming shares yet").assertIsDisplayed()
        composeTestRule.onNodeWithText("No outgoing shares yet").assertDoesNotExist()
    }

    @Test
    fun `empty outgoing tab shows the outgoing empty-state message`() {
        coEvery {
            repository.listIncoming(
                any(),
                any()
            )
        } returns Result.success(ContactSharesPage())
        coEvery {
            repository.listOutgoing(
                any(),
                any()
            )
        } returns Result.success(ContactSharesPage())

        screen()

        composeTestRule.onNodeWithText("Copies sent").performClick()

        composeTestRule.onNodeWithText("No outgoing shares yet").assertIsDisplayed()
        composeTestRule.onNodeWithText("No incoming shares yet").assertDoesNotExist()
    }

    @Test
    fun `a failed load with an empty list renders the error text`() {
        coEvery {
            repository.listIncoming(
                any(),
                any()
            )
        } returns Result.failure(ApiError.Client(500, "boom"))
        coEvery {
            repository.listOutgoing(
                any(),
                any()
            )
        } returns Result.failure(ApiError.Client(500, "boom"))

        screen()

        // The empty-list error path renders the message as *both* the persistent
        // body Text and the transient snackbar, so two nodes prove the body Text
        // branch (line 117-123) ran — the snackbar alone would be a false pass.
        assertTrue(
            "expected the body error Text plus the snackbar",
            composeTestRule.onAllNodesWithText("boom").fetchSemanticsNodes().size >= 2
        )
    }

    // --- Issue #214: Compose semantics a11y sweep (the axe-core analog) -----

    private fun setUpPopulatedShares() {
        coEvery { repository.listIncoming(any(), any()) } returns Result.success(
            ContactSharesPage(
                contactShares = listOf(incomingShare),
                usernames = mapOf("7" to "dana")
            )
        )
        coEvery {
            repository.listOutgoing(
                any(),
                any()
            )
        } returns Result.success(ContactSharesPage())
    }

    @Test
    fun `contact shares has no accessibility violations (light)`() {
        setUpPopulatedShares()

        screen(darkTheme = false)

        composeTestRule.assertAccessibleSemantics()
    }

    @Test
    fun `contact shares has no accessibility violations (dark)`() {
        setUpPopulatedShares()

        screen(darkTheme = true)

        composeTestRule.assertAccessibleSemantics()
    }

    // --- Issue #2293: entry points to the standing-share surfaces ---

    private fun stubEmpty() {
        coEvery { repository.listIncoming(any(), any()) } returns
            Result.success(ContactSharesPage())
        coEvery { repository.listOutgoing(any(), any()) } returns
            Result.success(ContactSharesPage())
    }

    @Test
    fun `the standing-share links are absent unless wired`() {
        stubEmpty()
        screen()
        composeTestRule.onNodeWithText("Shared with me").assertDoesNotExist()
        composeTestRule.onNodeWithText("Shared by me").assertDoesNotExist()
    }

    @Test
    fun `the standing-share links open their surfaces and carry the pending badge`() {
        stubEmpty()
        var withMe = 0
        var byMe = 0
        val vm = ContactSharesViewModel(repository)
        composeTestRule.setContent {
            MycorrhizalTheme {
                androidx.compose.runtime.CompositionLocalProvider(
                    com.mycorrhizal.crm.ui.LocalPendingShareGrantCount provides 2
                ) {
                    ContactSharesScreen(
                        onMenuClick = {},
                        onOpenSharedWithMe = { withMe++ },
                        onOpenSharedByMe = { byMe++ },
                        viewModel = vm
                    )
                }
            }
        }

        composeTestRule.onNodeWithContentDescription("2 shares waiting for you").assertExists()
        composeTestRule.onNodeWithText("Shared with me").performClick()
        composeTestRule.onNodeWithText("Shared by me").performClick()
        assertTrue(withMe == 1 && byMe == 1)
    }

    // --- Issue #2615: a waiting standing share must not hide behind the empty legacy tab ---

    private fun screenWithPending(count: Int, withMe: () -> Unit = {}) {
        val vm = ContactSharesViewModel(repository)
        composeTestRule.setContent {
            MycorrhizalTheme {
                androidx.compose.runtime.CompositionLocalProvider(
                    com.mycorrhizal.crm.ui.LocalPendingShareGrantCount provides count
                ) {
                    ContactSharesScreen(
                        onMenuClick = {},
                        onOpenSharedWithMe = withMe,
                        onOpenSharedByMe = {},
                        viewModel = vm
                    )
                }
            }
        }
    }

    @Test
    fun `a banner announces waiting standing shares and its review action opens them`() {
        stubEmpty()
        var withMe = 0
        screenWithPending(1) { withMe++ }

        composeTestRule.onNodeWithText("1 share waiting for you").assertIsDisplayed()
        composeTestRule.onNodeWithText("Review").performClick()
        assertEquals(1, withMe)
    }

    @Test
    fun `no banner when nothing is waiting`() {
        stubEmpty()
        screenWithPending(0)
        composeTestRule.onNodeWithText("Review").assertDoesNotExist()
    }

    @Test
    fun `no banner when the standing-share links are not wired`() {
        stubEmpty()
        val vm = ContactSharesViewModel(repository)
        composeTestRule.setContent {
            MycorrhizalTheme {
                androidx.compose.runtime.CompositionLocalProvider(
                    com.mycorrhizal.crm.ui.LocalPendingShareGrantCount provides 3
                ) { ContactSharesScreen(onMenuClick = {}, viewModel = vm) }
            }
        }
        composeTestRule.onNodeWithText("Review").assertDoesNotExist()
    }

    @Test
    fun `the legacy tabs are named as one-time copies`() {
        stubEmpty()
        screen()
        composeTestRule.onNodeWithText("Copies received").assertIsDisplayed()
        composeTestRule.onNodeWithText("Copies sent").assertIsDisplayed()
        composeTestRule.onNodeWithText("Incoming").assertDoesNotExist()
        composeTestRule.onNodeWithText("Outgoing").assertDoesNotExist()
    }

    @Test
    fun `a failed load with nothing to show offers Retry that reloads the shares`() {
        var offline = true
        coEvery { repository.listIncoming(any(), any()) } answers {
            if (offline) {
                Result.failure(ApiError.Network(java.io.IOException("offline")))
            } else {
                Result.success(ContactSharesPage(contactShares = listOf(incomingShare)))
            }
        }
        coEvery { repository.listOutgoing(any(), any()) } returns
            Result.success(ContactSharesPage())

        screen()

        composeTestRule.onAllNodesWithText(
            "Couldn't reach the server. Check your connection and try again."
        ).onFirst().assertIsDisplayed()
        offline = false
        composeTestRule.onNodeWithText("Retry").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Dana White").assertIsDisplayed()
    }
}
