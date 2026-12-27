package com.mycorrhizal.crm.feature.shares

import com.mycorrhizal.crm.domain.repository.ContactShareRepository
import com.mycorrhizal.crm.model.network.ContactShare
import com.mycorrhizal.crm.model.network.ContactShareStatuses
import com.mycorrhizal.crm.model.network.ContactSharesPage
import com.mycorrhizal.crm.model.network.ImportPreviewResponse
import com.mycorrhizal.crm.model.network.ImportResult
import com.mycorrhizal.crm.model.network.ImportRowPreview
import com.mycorrhizal.crm.model.network.RowImportAction
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.testing.MainDispatcherRule
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ContactSharesViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val repository = mockk<ContactShareRepository>()

    private fun incomingShare(id: String = "s1", name: String = "Dana White") = ContactShare(
        id = id,
        fromUserId = 7,
        toUserId = 1,
        contactDisplayName = name,
        status = ContactShareStatuses.PENDING
    )

    private fun outgoingShare(id: String = "s3", name: String = "Casey Tran") = ContactShare(
        id = id,
        fromUserId = 1,
        toUserId = 9,
        contactDisplayName = name,
        status = ContactShareStatuses.PENDING
    )

    private fun stubLists(
        incoming: List<ContactShare> = emptyList(),
        outgoing: List<ContactShare> = emptyList()
    ) {
        coEvery { repository.listIncoming(any(), any()) } returns Result.success(
            ContactSharesPage(contactShares = incoming, usernames = mapOf("7" to "dana"))
        )
        coEvery { repository.listOutgoing(any(), any()) } returns Result.success(
            ContactSharesPage(contactShares = outgoing, usernames = mapOf("9" to "casey"))
        )
    }

    @Test
    fun `loads incoming and outgoing shares on init`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        stubLists(incoming = listOf(incomingShare()), outgoing = listOf(outgoingShare()))

        val vm = ContactSharesViewModel(repository)
        advanceUntilIdle()

        assertFalse(vm.uiState.value.isLoading)
        assertEquals(1, vm.uiState.value.incoming.size)
        assertEquals("Dana White", vm.uiState.value.incoming[0].contactDisplayName)
        assertEquals(1, vm.uiState.value.outgoing.size)
        assertEquals("dana", vm.uiState.value.usernames["7"])
        assertEquals("casey", vm.uiState.value.usernames["9"])
        assertNull(vm.uiState.value.error)
    }

    @Test
    fun `loadMore appends the next page for the selected tab and follows its cursor`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val older = incomingShare(id = "s2", name = "Older")
        coEvery { repository.listIncoming(any(), any()) } returnsMany listOf(
            Result.success(
                ContactSharesPage(contactShares = listOf(incomingShare()), nextCursor = "c1")
            ),
            Result.success(ContactSharesPage(contactShares = listOf(older), nextCursor = ""))
        )
        coEvery { repository.listOutgoing(any(), any()) } returns
            Result.success(ContactSharesPage())

        val vm = ContactSharesViewModel(repository)
        advanceUntilIdle()
        assertEquals("c1", vm.uiState.value.incomingNextCursor)

        vm.loadMore()
        advanceUntilIdle()

        assertEquals(listOf("s1", "s2"), vm.uiState.value.incoming.map { it.id })
        assertNull(vm.uiState.value.incomingNextCursor)
        assertFalse(vm.uiState.value.loadingMore)
        coVerify(exactly = 1) { repository.listIncoming("c1", 100) }
    }

    @Test
    fun `a failed loadMore keeps the loaded rows and exposes a retry error`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { repository.listIncoming(any(), any()) } returnsMany listOf(
            Result.success(
                ContactSharesPage(contactShares = listOf(incomingShare()), nextCursor = "c1")
            ),
            Result.failure(ApiError.Client(500, "boom"))
        )
        coEvery { repository.listOutgoing(any(), any()) } returns
            Result.success(ContactSharesPage())
        val vm = ContactSharesViewModel(repository)
        advanceUntilIdle()

        vm.loadMore()
        advanceUntilIdle()

        assertEquals(listOf("s1"), vm.uiState.value.incoming.map { it.id })
        assertNotNull(vm.uiState.value.loadMoreError)
        assertFalse(vm.uiState.value.loadingMore)
    }

    @Test
    fun `loadMore appends the outgoing tab and follows its cursor`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val older = outgoingShare(id = "s4", name = "Older Outgoing")
        coEvery { repository.listIncoming(any(), any()) } returns
            Result.success(ContactSharesPage())
        coEvery { repository.listOutgoing(any(), any()) } returnsMany listOf(
            Result.success(
                ContactSharesPage(contactShares = listOf(outgoingShare()), nextCursor = "c2")
            ),
            Result.success(ContactSharesPage(contactShares = listOf(older), nextCursor = ""))
        )
        val vm = ContactSharesViewModel(repository)
        advanceUntilIdle()
        vm.selectTab(SharesTab.OUTGOING)

        vm.loadMore()
        advanceUntilIdle()

        assertEquals(listOf("s3", "s4"), vm.uiState.value.outgoing.map { it.id })
        assertNull(vm.uiState.value.outgoingNextCursor)
        coVerify(exactly = 1) { repository.listOutgoing("c2", 100) }
    }

    @Test
    fun `load failure surfaces the error`() = runTest(mainDispatcherRule.testDispatcher) {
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

        val vm = ContactSharesViewModel(repository)
        advanceUntilIdle()

        assertFalse(vm.uiState.value.isLoading)
        assertTrue(vm.uiState.value.error != null)
    }

    @Test
    fun `a single failed list surfaces the error while the other list still renders`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery {
                repository.listIncoming(
                    any(),
                    any()
                )
            } returns Result.failure(ApiError.Client(500, "boom"))
            coEvery { repository.listOutgoing(any(), any()) } returns Result.success(
                ContactSharesPage(contactShares = listOf(outgoingShare()))
            )

            val vm = ContactSharesViewModel(repository)
            advanceUntilIdle()

            assertFalse(vm.uiState.value.isLoading)
            // The failed list must not masquerade as "no incoming shares".
            assertTrue(vm.uiState.value.error != null)
            assertEquals(0, vm.uiState.value.incoming.size)
            assertEquals(1, vm.uiState.value.outgoing.size)
        }

    @Test
    fun `selectTab switches the tab`() = runTest(mainDispatcherRule.testDispatcher) {
        stubLists()
        val vm = ContactSharesViewModel(repository)
        advanceUntilIdle()

        vm.selectTab(SharesTab.OUTGOING)

        assertEquals(SharesTab.OUTGOING, vm.uiState.value.selectedTab)
    }

    // --- Accept flow (M15: accept is preview-then-confirm, never a one-tap button) ---

    @Test
    fun `openAccept fetches the preview and suggests the row default action`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        stubLists(incoming = listOf(incomingShare()))
        coEvery { repository.accept("s1") } returns Result.success(
            ImportPreviewResponse(
                sessionId = "import-1",
                rows = listOf(
                    ImportRowPreview(
                        rowIndex = 0,
                        parsedContact = mapOf("firstname" to "Dana"),
                        suggestedAction = "update"
                    )
                ),
                totalRows = 1,
                validRows = 1,
                duplicateCount = 0,
                errorCount = 0
            )
        )

        val vm = ContactSharesViewModel(repository)
        advanceUntilIdle()

        vm.openAccept(incomingShare())
        advanceUntilIdle()

        val state = vm.uiState.value
        assertEquals("s1", state.acceptingShare?.id)
        assertFalse(state.previewLoading)
        assertEquals("import-1", state.preview?.sessionId)
        // The row's suggested_action (update/skip) becomes the default choice.
        assertEquals("update", state.confirmAction)
    }

    @Test
    fun `confirmAccept confirms with the chosen action and removes the share from incoming`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubLists(incoming = listOf(incomingShare()))
            coEvery { repository.accept("s1") } returns Result.success(
                ImportPreviewResponse(
                    sessionId = "import-1",
                    rows = listOf(ImportRowPreview(rowIndex = 0, suggestedAction = "add")),
                    totalRows = 1
                )
            )
            coEvery { repository.confirm(any(), any(), any()) } returns Result.success(
                ImportResult(totalProcessed = 1, created = 1)
            )
            // After a successful confirm, the incoming list is refreshed — the
            // accepted share no longer shows as pending (the accepted contact now
            // lives locally).
            coEvery {
                repository.listIncoming(
                    any(),
                    any()
                )
            } returns Result.success(ContactSharesPage())

            val vm = ContactSharesViewModel(repository)
            advanceUntilIdle()

            vm.openAccept(incomingShare())
            advanceUntilIdle()

            vm.setConfirmAction("add")
            vm.confirmAccept()
            advanceUntilIdle()

            coVerify {
                repository.confirm(
                    "s1",
                    "import-1",
                    listOf(RowImportAction(rowIndex = 0, action = "add"))
                )
            }
            assertNull(vm.uiState.value.acceptingShare)
            assertTrue(vm.uiState.value.incoming.isEmpty())
        }

    // --- Decline flow (M15: the repository is NOT called until the user confirms) ---

    @Test
    fun `requestDecline does not call the repository`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        stubLists(incoming = listOf(incomingShare()))

        val vm = ContactSharesViewModel(repository)
        advanceUntilIdle()

        vm.requestDecline(incomingShare())
        advanceUntilIdle()

        assertEquals("s1", vm.uiState.value.declinePendingId)
        coVerify(exactly = 0) { repository.decline(any()) }
    }

    @Test
    fun `confirmDecline calls the repository and removes the share from incoming`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubLists(incoming = listOf(incomingShare()))
            coEvery { repository.decline("s1") } returns Result.success(Unit)
            // After declining, the pending share leaves the inbox.
            coEvery {
                repository.listIncoming(
                    any(),
                    any()
                )
            } returns Result.success(ContactSharesPage())

            val vm = ContactSharesViewModel(repository)
            advanceUntilIdle()

            vm.requestDecline(incomingShare())
            advanceUntilIdle()
            vm.confirmDecline()
            advanceUntilIdle()

            coVerify(exactly = 1) { repository.decline("s1") }
            assertNull(vm.uiState.value.declinePendingId)
            assertTrue(vm.uiState.value.incoming.isEmpty())
        }

    @Test
    fun `cancelDecline leaves the share untouched`() = runTest(mainDispatcherRule.testDispatcher) {
        stubLists(incoming = listOf(incomingShare()))

        val vm = ContactSharesViewModel(repository)
        advanceUntilIdle()

        vm.requestDecline(incomingShare())
        advanceUntilIdle()
        vm.cancelDecline()
        advanceUntilIdle()

        assertNull(vm.uiState.value.declinePendingId)
        coVerify(exactly = 0) { repository.decline(any()) }
        assertEquals(1, vm.uiState.value.incoming.size)
    }

    @Test
    fun `switching tabs clears a load-more error from the previous tab`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { repository.listIncoming(any(), any()) } returnsMany listOf(
            Result.success(
                ContactSharesPage(contactShares = listOf(incomingShare()), nextCursor = "c1")
            ),
            Result.failure(ApiError.Client(500, "boom"))
        )
        coEvery { repository.listOutgoing(any(), any()) } returns
            Result.success(ContactSharesPage())
        val vm = ContactSharesViewModel(repository)
        advanceUntilIdle()
        vm.loadMore()
        advanceUntilIdle()
        assertNotNull(vm.uiState.value.loadMoreError)

        vm.selectTab(SharesTab.OUTGOING)

        assertNull(vm.uiState.value.loadMoreError)
    }

    // --- #4188: a preview answered after its dialog was closed ---

    private fun previewOf(sessionId: String, suggested: String = "add") = ImportPreviewResponse(
        sessionId = sessionId,
        rows = listOf(ImportRowPreview(rowIndex = 0, suggestedAction = suggested)),
        totalRows = 1,
        validRows = 1,
        duplicateCount = 0,
        errorCount = 0
    )

    /** Opens s1, closes it, opens s2 (answered at once), then lets s1's [late] answer land. */
    private fun TestScope.lateAnswerAfterReopen(
        late: Result<ImportPreviewResponse>
    ): ContactSharesViewModel {
        stubLists(incoming = listOf(incomingShare("s1"), incomingShare("s2")))
        val gate = CompletableDeferred<Result<ImportPreviewResponse>>()
        // NonCancellable: a request can finish just as it is cancelled.
        coEvery { repository.accept("s1") } coAnswers {
            withContext(NonCancellable) { gate.await() }
        }
        coEvery { repository.accept("s2") } returns Result.success(previewOf("import-2"))
        val vm = ContactSharesViewModel(repository)
        advanceUntilIdle()

        vm.openAccept(incomingShare("s1"))
        advanceUntilIdle()
        vm.closeAccept()
        vm.openAccept(incomingShare("s2"))
        advanceUntilIdle()
        gate.complete(late)
        advanceUntilIdle()
        return vm
    }

    @Test
    fun `a late preview from a closed share does not replace another share's preview`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = lateAnswerAfterReopen(Result.success(previewOf("import-1", "update")))

            assertEquals("s2", vm.uiState.value.acceptingShare?.id)
            assertEquals("import-2", vm.uiState.value.preview?.sessionId)
            assertEquals("add", vm.uiState.value.confirmAction)
            assertNull(vm.uiState.value.previewError)
        }

    @Test
    fun `confirmAccept after a late preview posts the open share with its own session`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { repository.confirm(any(), any(), any()) } returns
                Result.success(ImportResult(totalProcessed = 1, created = 1))
            val vm = lateAnswerAfterReopen(Result.success(previewOf("import-1", "update")))

            vm.confirmAccept()
            advanceUntilIdle()

            coVerify(exactly = 1) {
                repository.confirm("s2", "import-2", listOf(RowImportAction(0, "add")))
            }
        }

    @Test
    fun `a late preview failure from a closed share does not reach the open one`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = lateAnswerAfterReopen(Result.failure(ApiError.Client(500, "boom")))

            assertEquals("s2", vm.uiState.value.acceptingShare?.id)
            assertEquals("import-2", vm.uiState.value.preview?.sessionId)
            assertNull(vm.uiState.value.previewError)
        }

    @Test
    fun `closing the accept dialog cancels its preview request`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubLists(incoming = listOf(incomingShare()))
            val gate = CompletableDeferred<Result<ImportPreviewResponse>>()
            var cancelled = false
            coEvery { repository.accept("s1") } coAnswers {
                try {
                    gate.await()
                } catch (e: CancellationException) {
                    cancelled = true
                    throw e
                }
            }
            val vm = ContactSharesViewModel(repository)
            advanceUntilIdle()
            vm.openAccept(incomingShare())
            advanceUntilIdle()

            vm.closeAccept()
            advanceUntilIdle()

            assertTrue(cancelled)
            assertNull(vm.uiState.value.preview)
            assertNull(vm.uiState.value.previewError)
            assertFalse(vm.uiState.value.previewLoading)
        }
}
