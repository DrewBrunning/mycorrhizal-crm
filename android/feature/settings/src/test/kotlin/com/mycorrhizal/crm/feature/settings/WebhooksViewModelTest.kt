package com.mycorrhizal.crm.feature.settings

import com.mycorrhizal.crm.domain.repository.WebhookRepository
import com.mycorrhizal.crm.model.network.Webhook
import com.mycorrhizal.crm.model.network.WebhookCreateResponse
import com.mycorrhizal.crm.model.network.WebhookDelivery
import com.mycorrhizal.crm.model.network.WebhookInput
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.testing.MainDispatcherRule
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class WebhooksViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val repository = mockk<WebhookRepository>()

    private fun webhook(id: Int, name: String = "Hook $id", isActive: Boolean = true) = Webhook(
        id = id,
        name = name,
        url = "https://example.com/$id",
        events = listOf("contact.created"),
        isActive = isActive
    )

    @Test
    fun `load populates the webhook list`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery { repository.list() } returns Result.success(listOf(webhook(1), webhook(2)))
        val vm = WebhooksViewModel(repository)
        advanceUntilIdle()

        val state = vm.uiState.value
        assertTrue(!state.isLoading)
        assertEquals(2, state.webhooks.size)
        assertEquals("Hook 1", state.webhooks[0].name)
    }

    @Test
    fun `load failure surfaces the error`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery { repository.list() } returns Result.failure(ApiError.Server(500, "boom"))
        val vm = WebhooksViewModel(repository)
        advanceUntilIdle()

        assertTrue(vm.uiState.value.error is ApiError.Server)
    }

    @Test
    fun `create prepends the new webhook and reveals the secret once`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { repository.list() } returnsMany listOf(
                Result.success(emptyList()),
                Result.success(listOf(webhook(9, name = "New")))
            )
            coEvery { repository.create(any()) } returns Result.success(
                WebhookCreateResponse(
                    id = 9,
                    name = "New",
                    url = "https://example.com/new",
                    events = listOf("note.created"),
                    isActive = true,
                    secret = "s3cret"
                )
            )
            val vm = WebhooksViewModel(repository)
            advanceUntilIdle()

            vm.save(
                WebhookInput(
                    name = "New",
                    url = "https://example.com/new",
                    events = listOf("note.created"),
                    isActive = true
                ),
                editingId = null
            )
            advanceUntilIdle()

            val state = vm.uiState.value
            assertEquals(1, state.webhooks.size)
            assertEquals(9, state.webhooks[0].id)
            assertEquals("s3cret", state.createdWebhook?.secret)
        }

    @Test
    fun `update replaces the edited webhook in place`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val renamed = webhook(2, name = "Renamed", isActive = false)
        coEvery { repository.list() } returnsMany listOf(
            Result.success(listOf(webhook(1), webhook(2))),
            Result.success(listOf(webhook(1), renamed))
        )
        coEvery { repository.update(2, any()) } returns Result.success(renamed)
        val vm = WebhooksViewModel(repository)
        advanceUntilIdle()

        vm.save(
            WebhookInput(
                name = "Renamed",
                url = "https://example.com/2",
                events = listOf("contact.created"),
                isActive = false
            ),
            editingId = 2
        )
        advanceUntilIdle()

        assertEquals("Renamed", vm.uiState.value.webhooks[1].name)
        assertTrue(!vm.uiState.value.webhooks[1].isActive)
        assertNull(vm.uiState.value.createdWebhook)
    }

    @Test
    fun `delete removes the webhook after a confirmed call`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { repository.list() } returnsMany listOf(
            Result.success(listOf(webhook(1), webhook(2))),
            Result.success(listOf(webhook(2)))
        )
        coEvery { repository.delete(1) } returns Result.success(Unit)
        val vm = WebhooksViewModel(repository)
        advanceUntilIdle()

        vm.delete(vm.uiState.value.webhooks[0])
        advanceUntilIdle()

        coVerify { repository.delete(1) }
        assertEquals(listOf(2), vm.uiState.value.webhooks.map { it.id })
    }

    @Test
    fun `test with a 2xx delivery shows success and prepends the delivery`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { repository.list() } returns Result.success(listOf(webhook(1)))
            coEvery { repository.deliveries(1) } returns Result.success(emptyList())
            coEvery { repository.test(1) } returns Result.success(
                WebhookDelivery(id = 10, webhookId = 1, eventType = "test", statusCode = 200)
            )
            val vm = WebhooksViewModel(repository)
            advanceUntilIdle()

            vm.test(vm.uiState.value.webhooks[0])
            advanceUntilIdle()

            val state = vm.uiState.value
            assertEquals("200", state.message)
            assertNull(state.error?.message)
            assertEquals(200, state.deliveries[1]?.first()?.statusCode)
            assertTrue(state.expandedIds.contains(1))
        }

    @Test
    fun `test with a failed delivery shows the error distinctly`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { repository.list() } returns Result.success(listOf(webhook(1)))
            coEvery { repository.deliveries(1) } returns Result.success(emptyList())
            coEvery { repository.test(1) } returns Result.success(
                WebhookDelivery(
                    id = 11,
                    webhookId = 1,
                    eventType = "test",
                    statusCode = 500,
                    error = "connection refused"
                )
            )
            val vm = WebhooksViewModel(repository)
            advanceUntilIdle()

            vm.test(vm.uiState.value.webhooks[0])
            advanceUntilIdle()

            val state = vm.uiState.value
            assertNull(state.message)
            assertEquals(
                DeliveryFailure(serverText = "connection refused", statusCode = 500),
                state.deliveryFailure
            )
            assertEquals(500, state.deliveries[1]?.first()?.statusCode)
        }

    @Test
    fun `expanding a webhook loads its delivery history once`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { repository.list() } returns Result.success(listOf(webhook(1)))
        coEvery { repository.deliveries(1) } returns Result.success(
            listOf(
                WebhookDelivery(
                    id = 1,
                    webhookId = 1,
                    eventType = "contact.created",
                    statusCode = 200
                )
            )
        )
        val vm = WebhooksViewModel(repository)
        advanceUntilIdle()

        vm.toggleDeliveries(1)
        advanceUntilIdle()
        vm.toggleDeliveries(1)
        advanceUntilIdle()

        assertEquals(1, vm.uiState.value.deliveries[1]?.size)
        coVerify(exactly = 1) { repository.deliveries(1) }
    }

    @Test
    fun `delivery history load failure is a transient error, not a crash`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { repository.list() } returns Result.success(listOf(webhook(1)))
            coEvery {
                repository.deliveries(
                    1
                )
            } returns Result.failure(ApiError.Server(500, "boom"))
            val vm = WebhooksViewModel(repository)
            advanceUntilIdle()

            vm.toggleDeliveries(1)
            advanceUntilIdle()

            assertTrue(vm.uiState.value.error is ApiError.Server)
            assertTrue(vm.uiState.value.webhooks.isNotEmpty())
        }

    @Test
    fun `a failed load sets loadError and a successful reload clears it`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { repository.list() } returnsMany listOf(
                Result.failure(ApiError.Network(java.io.IOException("offline"))),
                Result.success(listOf(webhook(1)))
            )
            val vm = WebhooksViewModel(repository)
            advanceUntilIdle()
            assertTrue(vm.uiState.value.loadError is ApiError.Network)

            vm.load()
            advanceUntilIdle()

            assertNull(vm.uiState.value.loadError)
            assertEquals(1, vm.uiState.value.webhooks.size)
        }

    @Test
    fun `a failed action is not a load error`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery { repository.list() } returns Result.success(listOf(webhook(1)))
        coEvery { repository.test(1) } returns Result.failure(ApiError.Server(500, "boom"))
        val vm = WebhooksViewModel(repository)
        advanceUntilIdle()

        vm.test(webhook(1))
        advanceUntilIdle()

        assertTrue(vm.uiState.value.error is ApiError.Server)
        assertNull(vm.uiState.value.loadError)
    }

    // --- Issue #4039: a create without a definite answer.

    private val newWebhook = WebhookInput(
        name = "New",
        url = "https://example.com/new",
        events = listOf("note.created"),
        isActive = true
    )

    @Test
    fun `a lost answer to a create warns and reloads the list`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { repository.list() } returnsMany listOf(
                Result.success(emptyList()),
                Result.success(listOf(webhook(9, name = "New")))
            )
            coEvery { repository.create(any()) } returns
                Result.failure(ApiError.Network(IOException("reset")))
            val vm = WebhooksViewModel(repository)
            advanceUntilIdle()

            vm.save(newWebhook, editingId = null)
            advanceUntilIdle()

            val state = vm.uiState.value
            assertTrue(state.createUnconfirmed)
            assertEquals(1, state.webhooks.size)

            vm.dismissCreateUnconfirmed()
            assertFalse(vm.uiState.value.createUnconfirmed)
        }

    @Test
    fun `a refused create and a lost update do not warn about a secret`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { repository.list() } returns Result.success(listOf(webhook(1)))
            coEvery { repository.create(any()) } returns
                Result.failure(ApiError.Client(400, "no"))
            coEvery { repository.update(1, any()) } returns
                Result.failure(ApiError.Network(IOException("reset")))
            val vm = WebhooksViewModel(repository)
            advanceUntilIdle()

            vm.save(newWebhook, editingId = null)
            advanceUntilIdle()
            vm.save(newWebhook, editingId = 1)
            advanceUntilIdle()

            assertFalse(vm.uiState.value.createUnconfirmed)
        }

    // --- Issue #4197: superseded list loads.

    private val createdResponse = WebhookCreateResponse(
        id = 9,
        name = "New",
        url = "https://example.com/new",
        events = listOf("note.created"),
        isActive = true,
        secret = "s3cret"
    )

    /** Holds the first list answer until completed; later calls get [later]. */
    private fun gateFirstList(vararg later: Webhook): CompletableDeferred<List<Webhook>> {
        val first = CompletableDeferred<List<Webhook>>()
        var calls = 0
        coEvery { repository.list() } coAnswers {
            Result.success(if (calls++ == 0) first.await() else later.toList())
        }
        return first
    }

    @Test
    fun `a webhook created during an in-flight load survives the old list response`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val old = gateFirstList(webhook(9))
            coEvery { repository.create(any()) } returns Result.success(createdResponse)
            val vm = WebhooksViewModel(repository)
            advanceUntilIdle()

            vm.save(newWebhook, editingId = null)
            advanceUntilIdle()
            old.complete(emptyList())
            advanceUntilIdle()

            assertEquals(listOf(9), vm.uiState.value.webhooks.map { it.id })
            assertEquals("s3cret", vm.uiState.value.createdWebhook?.secret)
            assertFalse(vm.uiState.value.isLoading)
        }

    @Test
    fun `a webhook deleted during an in-flight load stays deleted`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val old = gateFirstList()
            coEvery { repository.delete(1) } returns Result.success(Unit)
            val vm = WebhooksViewModel(repository)
            advanceUntilIdle()

            vm.delete(webhook(1))
            advanceUntilIdle()
            old.complete(listOf(webhook(1)))
            advanceUntilIdle()

            assertTrue(vm.uiState.value.webhooks.isEmpty())
        }

    @Test
    fun `a webhook edit during an in-flight load is not rolled back`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val renamed = webhook(1, name = "Renamed")
            val old = gateFirstList(renamed)
            coEvery { repository.update(1, any()) } returns Result.success(renamed)
            val vm = WebhooksViewModel(repository)
            advanceUntilIdle()

            vm.save(newWebhook, editingId = 1)
            advanceUntilIdle()
            old.complete(listOf(webhook(1)))
            advanceUntilIdle()

            assertEquals(listOf("Renamed"), vm.uiState.value.webhooks.map { it.name })
        }

    @Test
    fun `a failed reload after a create keeps the local list and shows the load error`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { repository.list() } returnsMany listOf(
                Result.success(listOf(webhook(1))),
                Result.failure(ApiError.Server(500, "boom"))
            )
            coEvery { repository.create(any()) } returns Result.success(createdResponse)
            val vm = WebhooksViewModel(repository)
            advanceUntilIdle()

            vm.save(newWebhook, editingId = null)
            advanceUntilIdle()

            assertEquals(listOf(9, 1), vm.uiState.value.webhooks.map { it.id })
            assertTrue(vm.uiState.value.loadError is ApiError.Server)
        }

    // --- Issue #4198: a test delivery is not the delivery history.

    private fun delivery(id: Int) =
        WebhookDelivery(id = id, webhookId = 1, eventType = "test", statusCode = 200)

    private fun stubTest() {
        coEvery { repository.list() } returns Result.success(listOf(webhook(1)))
        coEvery { repository.test(1) } returns Result.success(delivery(10))
    }

    @Test
    fun `a test delivery does not stop expanding from fetching the real history`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubTest()
            coEvery { repository.deliveries(1) } returns
                Result.success(listOf(delivery(10), delivery(7)))
            val vm = WebhooksViewModel(repository)
            advanceUntilIdle()

            vm.test(webhook(1))
            advanceUntilIdle()
            vm.toggleDeliveries(1)
            vm.toggleDeliveries(1)
            advanceUntilIdle()

            coVerify(exactly = 1) { repository.deliveries(1) }
            assertEquals(listOf(10, 7), vm.uiState.value.deliveries[1]?.map { it.id })
        }

    @Test
    fun `a failed history fetch keeps the test result and the next expand retries`() =
        runTest(mainDispatcherRule.testDispatcher) {
            stubTest()
            coEvery { repository.deliveries(1) } returnsMany listOf(
                Result.failure(ApiError.Server(500, "boom")),
                Result.success(listOf(delivery(7)))
            )
            val vm = WebhooksViewModel(repository)
            advanceUntilIdle()

            vm.test(webhook(1))
            advanceUntilIdle()
            assertEquals(listOf(10), vm.uiState.value.deliveries[1]?.map { it.id })
            assertTrue(vm.uiState.value.error is ApiError.Server)

            vm.toggleDeliveries(1)
            vm.toggleDeliveries(1)
            advanceUntilIdle()

            coVerify(exactly = 2) { repository.deliveries(1) }
            assertEquals(listOf(10, 7), vm.uiState.value.deliveries[1]?.map { it.id })
        }

    @Test
    fun `only one history request per webhook is in flight and a later test merges once`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val history = CompletableDeferred<Result<List<WebhookDelivery>>>()
            val tested = CompletableDeferred<Result<WebhookDelivery>>()
            coEvery { repository.list() } returns Result.success(listOf(webhook(1)))
            coEvery { repository.deliveries(1) } coAnswers { history.await() }
            coEvery { repository.test(1) } coAnswers { tested.await() }
            val vm = WebhooksViewModel(repository)
            advanceUntilIdle()

            vm.toggleDeliveries(1)
            vm.toggleDeliveries(1)
            vm.toggleDeliveries(1)
            vm.test(webhook(1))
            advanceUntilIdle()
            history.complete(Result.success(listOf(delivery(10), delivery(7))))
            advanceUntilIdle()
            tested.complete(Result.success(delivery(10)))
            advanceUntilIdle()

            coVerify(exactly = 1) { repository.deliveries(1) }
            assertEquals(listOf(10, 7), vm.uiState.value.deliveries[1]?.map { it.id })
        }

    @Test
    fun `deleting a webhook forgets that its history was loaded`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { repository.list() } returns Result.success(listOf(webhook(1)))
            coEvery { repository.deliveries(1) } returns Result.success(listOf(delivery(7)))
            coEvery { repository.delete(1) } returns Result.success(Unit)
            val vm = WebhooksViewModel(repository)
            advanceUntilIdle()

            vm.toggleDeliveries(1)
            advanceUntilIdle()
            vm.delete(webhook(1))
            advanceUntilIdle()
            // SQLite may hand the freed id to the next webhook.
            vm.toggleDeliveries(1)
            advanceUntilIdle()

            coVerify(exactly = 2) { repository.deliveries(1) }
        }
}
