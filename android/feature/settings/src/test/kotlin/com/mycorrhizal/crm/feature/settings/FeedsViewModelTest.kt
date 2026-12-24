package com.mycorrhizal.crm.feature.settings

import androidx.lifecycle.SavedStateHandle
import com.mycorrhizal.crm.feature.settings.FakeFeedServer.Companion.TOKEN
import com.mycorrhizal.crm.feature.settings.FakeFeedServer.Companion.ada
import com.mycorrhizal.crm.feature.settings.FakeFeedServer.Companion.address
import com.mycorrhizal.crm.feature.settings.FakeFeedServer.Companion.news
import com.mycorrhizal.crm.feature.settings.FakeFeedServer.Companion.noConnection
import com.mycorrhizal.crm.feature.settings.FakeFeedServer.Companion.serverError
import com.mycorrhizal.crm.feature.settings.FakeFeedServer.Companion.timeout
import com.mycorrhizal.crm.feature.settings.FakeFeedServer.Companion.weekly
import com.mycorrhizal.crm.model.network.Feed
import com.mycorrhizal.crm.model.network.FeedInput
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.testing.MainDispatcherRule
import java.net.ConnectException
import java.net.UnknownHostException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Issue #3902: Settings > Integrations > Feeds. TC numbers are the ticket's. */
@OptIn(ExperimentalCoroutinesApi::class)
class FeedsViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private fun test(body: suspend TestScope.() -> Unit) =
        runTest(mainDispatcherRule.testDispatcher) { body() }

    /** A view model whose first load has finished, unless the list is gated. */
    private fun TestScope.loaded(
        server: FakeFeedServer,
        saved: SavedStateHandle = SavedStateHandle()
    ): FeedsViewModel = server.viewModel(saved).also { advanceUntilIdle() }

    /** Runs [action] and everything it starts. */
    private fun TestScope.run(vm: FeedsViewModel, action: FeedsViewModel.() -> Unit) {
        vm.action()
        advanceUntilIdle()
    }

    private val FeedsViewModel.state get() = uiState.value

    private val createWeekly: FeedsViewModel.() -> Unit = { create("Weekly", "headlines") }

    /** The only place an address may be is [FeedsUiState.revealedUrl]. */
    private fun assertAddressOnlyIn(state: FeedsUiState, revealed: String?) {
        assertEquals(revealed, state.revealedUrl)
        assertFalse(
            "an address is somewhere else in the state",
            TOKEN in state.copy(revealedUrl = null).toString()
        )
    }

    // --- Loading ---------------------------------------------------------------------------------

    @Test
    fun `opening the screen lists the feeds and is loading until they arrive`() = test {
        val gate = CompletableDeferred<Unit>()
        val server = FakeFeedServer(weekly, ada).apply { listGate = gate }
        val vm = loaded(server)

        assertTrue(vm.state.isLoading)
        assertNull(vm.state.loadError)

        gate.complete(Unit)
        advanceUntilIdle()

        assertFalse(vm.state.isLoading)
        assertEquals(listOf(weekly, ada), vm.state.feeds)
        assertNull(vm.state.loadError)
        assertNull(vm.state.error)
        assertNull(vm.state.revokedAllCount)
        assertAddressOnlyIn(vm.state, null)
        assertEquals("opening only reads", listOf("list"), server.calls)
    }

    @Test
    fun `an empty account is not an error`() = test {
        val vm = loaded(FakeFeedServer())

        assertEquals(emptyList<Feed>(), vm.state.feeds)
        assertFalse(vm.state.isLoading)
        assertNull(vm.state.loadError)
    }

    @Test
    fun `a failed load is an error, and retrying shows the feeds`() = test {
        listOf(serverError(), noConnection()).forEach { failure ->
            val server = FakeFeedServer(weekly).apply { listError = failure }
            val vm = loaded(server)
            assertSame(failure, vm.state.loadError)
            assertFalse(vm.state.isLoading)

            server.listError = null
            run(vm) { load() }

            assertNull(vm.state.loadError)
            assertEquals(listOf(weekly), vm.state.feeds)
        }
    }

    // --- Creating --------------------------------------------------------------------------------

    @Test
    fun `TC3 creating a feed sends it once, shows its address and lists it`() = test {
        val server = FakeFeedServer(ada)
        val vm = loaded(server)

        run(vm, createWeekly)

        assertEquals(
            listOf(
                FeedInput(
                    name = "Weekly",
                    kind = "aggregate",
                    entityId = null,
                    detail = "headlines"
                )
            ),
            server.creates
        )
        assertAddressOnlyIn(vm.state, address(1))
        assertEquals(listOf("new-1", "f-ada"), vm.state.feeds.map { it.id })
        assertEquals("Weekly", vm.state.feeds.first().name)
        assertNull(vm.state.error)
        assertFalse(vm.state.isSaving)
    }

    @Test
    fun `a full feed is sent as full, and the name without the spaces around it`() = test {
        val server = FakeFeedServer()
        val vm = loaded(server)

        run(vm) { create("  My  week ", "full") }

        val sent = server.creates.single()
        assertEquals("My  week", sent.name)
        assertEquals("full", sent.detail)
        assertEquals("aggregate", sent.kind)
        assertEquals("full", vm.state.feeds.single().detail)
    }

    @Test
    fun `tapping Create again before the answer makes only one feed`() = test {
        val gate = CompletableDeferred<Unit>()
        val server = FakeFeedServer().apply { createGate = gate }
        val vm = loaded(server)

        run(vm, createWeekly)
        assertTrue(vm.state.isSaving)
        assertAddressOnlyIn(vm.state, null)
        run(vm, createWeekly)
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(1, server.count("create"))
        assertEquals(address(1), vm.state.revealedUrl)
        assertFalse(vm.state.isSaving)
    }

    @Test
    fun `a failed create shows the error and no address, and can be tried again`() = test {
        listOf(serverError(), noConnection()).forEach { failure ->
            val server = FakeFeedServer(ada).apply { createError = failure }
            val vm = loaded(server)

            run(vm, createWeekly)

            assertSame(failure, vm.state.error)
            assertAddressOnlyIn(vm.state, null)
            assertEquals(listOf(ada), vm.state.feeds)
            assertFalse(vm.state.isSaving)

            server.createError = null
            run(vm, createWeekly)

            assertNull(vm.state.error)
            assertEquals(address(1), vm.state.revealedUrl)
        }
    }

    @Test
    fun `a create whose answer is lost reloads the list so the feed can be rotated`() = test {
        val server = FakeFeedServer().apply { createLostAnswer = timeout() }
        val vm = loaded(server)

        run(vm, createWeekly)

        assertTrue(vm.state.error is ApiError.Timeout)
        assertAddressOnlyIn(vm.state, null)
        assertEquals(listOf("new-1"), vm.state.feeds.map { it.id })
        assertEquals("initial list plus the reload", 2, server.count("list"))

        // The feed exists, so its row has to be usable even though its URL was lost.
        run(vm) { rotate(vm.state.feeds.single()) }
        assertEquals(1, server.count("rotate new-1"))
        assertAddressOnlyIn(vm.state, address(2))
        assertEquals(address(2), server.working.values.single())
    }

    // --- The address is shown once ---------------------------------------------------------------

    @Test
    fun `TC4 a closed address does not come back on refresh or on reopening the screen`() = test {
        val server = FakeFeedServer()
        val vm = loaded(server)
        run(vm, createWeekly)

        run(vm) { dismissRevealedUrl() }
        assertAddressOnlyIn(vm.state, null)
        assertEquals("the feed is still there", 1, vm.state.feeds.size)

        run(vm) { load() }
        assertAddressOnlyIn(vm.state, null)

        val reopened = loaded(server)
        assertEquals(listOf("new-1"), reopened.state.feeds.map { it.id })
        assertAddressOnlyIn(reopened.state, null)
    }

    @Test
    fun `an address that is still on screen survives a refresh, failed or not`() = test {
        val server = FakeFeedServer()
        val vm = loaded(server)
        run(vm, createWeekly)

        run(vm) { load() }
        assertAddressOnlyIn(vm.state, address(1))

        server.listError = noConnection()
        run(vm) { load() }
        assertAddressOnlyIn(vm.state, address(1))
    }

    @Test
    fun `each new feed shows its own address`() = test {
        val vm = loaded(FakeFeedServer())

        (1..2).forEach { number ->
            run(vm) { create("Feed $number", "headlines") }
            assertAddressOnlyIn(vm.state, address(number))
            run(vm) { dismissRevealedUrl() }
        }
    }

    // --- Rotating --------------------------------------------------------------------------------

    @Test
    fun `TC5 rotating shows a new address once and keeps one row, with its new id`() = test {
        val server = FakeFeedServer(weekly, news)
        val vm = loaded(server)

        run(vm) { rotate(weekly) }

        assertEquals(1, server.count("rotate f-weekly"))
        assertAddressOnlyIn(vm.state, address(1))
        assertEquals(
            listOf("new-1" to "Weekly", "f-news" to "News"),
            vm.state.feeds.map { it.id to it.name }
        )

        run(vm) { dismissRevealedUrl() }
        run(vm) { load() }
        assertAddressOnlyIn(vm.state, null)

        // The row has to use the new id: the old one is a 404 now.
        run(vm) { rotate(vm.state.feeds.first()) }
        assertEquals(1, server.count("rotate new-1"))
        assertNull(vm.state.error)
        assertAddressOnlyIn(vm.state, address(2))
        assertEquals(mapOf("new-2" to address(2)), server.working)
    }

    @Test
    fun `tapping Rotate again before the answer rotates once`() = test {
        val gate = CompletableDeferred<Unit>()
        val server = FakeFeedServer(weekly).apply { rotateGate = gate }
        val vm = loaded(server)

        run(vm) { rotate(weekly) }
        run(vm) { rotate(weekly) }
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(1, server.count("rotate f-weekly"))
        assertNull(vm.state.error)
        assertAddressOnlyIn(vm.state, address(1))
        assertTrue("the address shown is dead", vm.state.revealedUrl in server.working.values)
    }

    @Test
    fun `no address is lost when a second one is asked for before the first arrives`() = test {
        val second = mapOf<String, FeedsViewModel.() -> Unit>(
            "rotating another feed" to { rotate(news) },
            "creating a feed" to createWeekly
        )
        second.forEach { (name, action) ->
            val gate = CompletableDeferred<Unit>()
            val server = FakeFeedServer(weekly, news).apply {
                rotateGate = gate
                createGate = gate
            }
            val vm = loaded(server)
            run(vm) { rotate(weekly) }
            run(vm, action)
            gate.complete(Unit)
            advanceUntilIdle()

            // The second may be refused or wait; whatever the server gave out must be shown.
            val shown = mutableListOf<String>()
            while (vm.state.revealedUrl != null && shown.size < 3) {
                shown += vm.state.revealedUrl!!
                run(vm) { dismissRevealedUrl() }
            }
            assertEquals(name, server.issued, shown)
            assertTrue(name, address(1) in shown)
        }
    }

    @Test
    fun `a failed rotation shows the error, no address, and keeps the row`() = test {
        listOf(serverError(), noConnection()).forEach { failure ->
            val server = FakeFeedServer(weekly).apply { rotateError = failure }
            val vm = loaded(server)

            run(vm) { rotate(weekly) }

            assertSame(failure, vm.state.error)
            assertAddressOnlyIn(vm.state, null)
            assertEquals(listOf(weekly), vm.state.feeds)

            server.rotateError = null
            run(vm) { rotate(weekly) }

            assertNull(vm.state.error)
            assertEquals(address(1), vm.state.revealedUrl)
        }
    }

    @Test
    fun `a rotation whose answer is lost reloads the list with the replacement feed`() = test {
        val server = FakeFeedServer(weekly, news).apply { rotateLostAnswer = noConnection() }
        val vm = loaded(server)

        run(vm) { rotate(weekly) }

        assertTrue(vm.state.error is ApiError.Network)
        assertAddressOnlyIn(vm.state, null)
        assertEquals(
            listOf("new-1", "f-news"),
            vm.state.feeds.map { it.id }
        )
        assertEquals("initial list plus the reload", 2, server.count("list"))

        // The old address is dead; the reloaded replacement id can be revoked.
        run(vm) { revoke(vm.state.feeds.first()) }
        assertEquals(1, server.count("revoke new-1"))
        assertEquals(listOf("f-news"), vm.state.feeds.map { it.id })
    }

    // --- Revoking --------------------------------------------------------------------------------

    @Test
    fun `TC6 revoking removes only that feed and shows no address`() = test {
        val server = FakeFeedServer(weekly, ada, news)
        val vm = loaded(server)

        run(vm) { revoke(ada) }

        assertEquals(1, server.count("revoke f-ada"))
        assertEquals(listOf(weekly, news), vm.state.feeds)
        assertNull(vm.state.error)
        assertAddressOnlyIn(vm.state, null)
    }

    @Test
    fun `tapping Revoke again before the answer revokes once`() = test {
        val gate = CompletableDeferred<Unit>()
        val server = FakeFeedServer(weekly).apply { revokeGate = gate }
        val vm = loaded(server)

        run(vm) { revoke(weekly) }
        run(vm) { revoke(weekly) }
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(1, server.count("revoke f-weekly"))
        assertNull(vm.state.error)
        assertEquals(emptyList<Feed>(), vm.state.feeds)
    }

    @Test
    fun `a failed revoke shows the error and keeps the row, since the address still works`() =
        test {
            val failure = noConnection()
            val server = FakeFeedServer(weekly, news).apply { revokeError = failure }
            val vm = loaded(server)

            run(vm) { revoke(weekly) }

            assertSame(failure, vm.state.error)
            assertEquals(listOf(weekly, news), vm.state.feeds)

            server.revokeError = null
            run(vm) { revoke(weekly) }

            assertNull(vm.state.error)
            assertEquals(listOf(news), vm.state.feeds)
        }

    @Test
    fun `revoking a feed that is already gone is done and removes the row`() = test {
        val server = FakeFeedServer(weekly, news)
        val vm = loaded(server)
        server.revokeElsewhere("f-weekly")

        run(vm) { revoke(weekly) }

        assertNull(vm.state.error)
        assertEquals(listOf(news), vm.state.feeds)
        assertEquals(1, server.count("revoke f-weekly"))
    }

    @Test
    fun `rotating a feed that is already gone is an error without an address`() = test {
        val server = FakeFeedServer(weekly, news)
        val vm = loaded(server)
        server.revokeElsewhere("f-weekly")

        run(vm) { rotate(weekly) }

        assertEquals(404, (vm.state.error as ApiError.Client).code)
        assertAddressOnlyIn(vm.state, null)
        assertEquals(emptyList<String>(), server.issued)
    }

    @Test
    fun `TC7 revoking all empties the list and reports the count`() = test {
        val server = FakeFeedServer(weekly, ada, news)
        val vm = loaded(server)

        run(vm) { revokeAll() }

        assertEquals(1, server.count("revokeAll"))
        assertEquals(emptyList<Feed>(), vm.state.feeds)
        assertEquals(3, vm.state.revokedAllCount)
        assertNull(vm.state.error)
    }

    @Test
    fun `the count is the server's, not the number of rows that were shown`() = test {
        listOf(0, 5).forEach { count ->
            val vm = loaded(FakeFeedServer(weekly).apply { revokedCount = count })

            run(vm) { revokeAll() }

            assertEquals(count, vm.state.revokedAllCount)
        }
    }

    @Test
    fun `tapping Revoke all again before the answer sends it once`() = test {
        val gate = CompletableDeferred<Unit>()
        val server = FakeFeedServer(weekly, news).apply { revokeAllGate = gate }
        val vm = loaded(server)

        run(vm) { revokeAll() }
        run(vm) { revokeAll() }
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(1, server.count("revokeAll"))
        assertEquals("the second answer would say 0", 2, vm.state.revokedAllCount)
    }

    @Test
    fun `a failed revoke all shows the error, no count, and keeps the feeds`() = test {
        val failure = serverError()
        val vm = loaded(FakeFeedServer(weekly, news).apply { revokeAllError = failure })

        run(vm) { revokeAll() }

        assertSame(failure, vm.state.error)
        assertNull(vm.state.revokedAllCount)
        assertEquals(listOf(weekly, news), vm.state.feeds)
    }

    // --- Feeds of one contact --------------------------------------------------------------------

    @Test
    fun `TC8 a contact feed from the web is listed and can be rotated and revoked`() = test {
        val server = FakeFeedServer(ada)
        val vm = loaded(server)
        assertEquals(listOf(ada), vm.state.feeds)

        run(vm) { rotate(ada) }

        val rotated = vm.state.feeds.single()
        assertEquals(
            listOf("new-1", "contact", ada.entityId, "full"),
            listOf(rotated.id, rotated.kind, rotated.entityId, rotated.detail)
        )
        assertAddressOnlyIn(vm.state, address(1))

        run(vm) { dismissRevealedUrl() }
        run(vm) { revoke(rotated) }

        assertEquals(emptyList<Feed>(), vm.state.feeds)
        assertEquals(emptyMap<String, String>(), server.working)
    }

    // --- The list after a change -----------------------------------------------------------------

    @Test
    fun `a change shows in the list even when reading the list again fails`() = test {
        data class Case(val ids: List<String>, val url: String?, val act: FeedsViewModel.() -> Unit)
        listOf(
            Case(listOf("new-1", "f-weekly", "f-news"), address(1), createWeekly),
            // The old id would leave a working address that this row can no longer revoke.
            Case(listOf("new-1", "f-news"), address(1)) { rotate(weekly) },
            Case(listOf("f-news"), null) { revoke(weekly) },
            Case(emptyList(), null) { revokeAll() }
        ).forEach { case ->
            val server = FakeFeedServer(weekly, news)
            val vm = loaded(server)
            server.listError = noConnection()

            run(vm, case.act)

            assertEquals(case.ids.toSet(), vm.state.feeds.map { it.id }.toSet())
            assertEquals(case.ids.size, vm.state.feeds.size)
            assertAddressOnlyIn(vm.state, case.url)
        }
    }

    @Test
    fun `a list that was asked for before a rotation does not bring the old row back`() = test {
        val gate = CompletableDeferred<Unit>()
        val server = FakeFeedServer(weekly)
        val vm = loaded(server)
        server.listGate = gate
        run(vm) { load() }
        server.listGate = null

        run(vm) { rotate(weekly) }
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf("new-1"), vm.state.feeds.map { it.id })
        assertAddressOnlyIn(vm.state, address(1))
        assertFalse(vm.state.isLoading)
    }

    @Test
    fun `TC10 no state on the way ever holds an address outside the dialog`() = test {
        val server = FakeFeedServer(weekly, ada)
        val vm = loaded(server)
        val states = mutableListOf<FeedsUiState>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            vm.uiState.collect { states += it }
        }

        run(vm, createWeekly)
        run(vm) { dismissRevealedUrl() }
        run(vm) { rotate(weekly) }
        run(vm) { dismissRevealedUrl() }
        server.rotateError = serverError()
        run(vm) { rotate(ada) }
        run(vm) { revoke(ada) }
        run(vm) { revokeAll() }

        assertEquals(
            listOf(address(1), address(2)),
            states.mapNotNull { it.revealedUrl }.distinct()
        )
        states.forEach { assertAddressOnlyIn(it, it.revealedUrl) }
    }

    // --- Answers that never arrived --------------------------------------------------------------

    /** The warnings the screen shows, as name and whether a rotation was lost. */
    private val FeedsViewModel.warned get() = state.warnings.map { it.name to it.rotated }

    private val weeklyRotated = "Weekly" to true

    /** [weekly] was rotated and the answer lost; the list was read again unless [stale]. */
    private fun TestScope.lostRotation(
        server: FakeFeedServer,
        stale: Boolean = false,
        saved: SavedStateHandle = SavedStateHandle()
    ): FeedsViewModel {
        val vm = loaded(server, saved)
        server.rotateLostAnswer = timeout()
        if (stale) server.listError = noConnection()
        run(vm) { rotate(weekly) }
        server.rotateLostAnswer = null
        server.listError = null
        return vm
    }

    private fun FeedsViewModel.row(id: String) = state.feeds.single { it.id == id }

    @Test
    fun `a create or rotation without an answer is flagged with the feed it concerns`() = test {
        val created = loaded(FakeFeedServer().apply { createLostAnswer = timeout() })
        run(created, createWeekly)
        assertEquals(listOf("Weekly" to false), created.warned)

        val rotated = loaded(FakeFeedServer(news).apply { rotateLostAnswer = serverError() })
        run(rotated) { rotate(news) }
        assertEquals(listOf("News" to true), rotated.warned)
    }

    @Test
    fun `a refusal by the server is not flagged, since nothing changed`() = test {
        val server = FakeFeedServer(weekly).apply {
            createError = FakeFeedServer.notFound()
            rotateError = FakeFeedServer.notFound()
        }
        val vm = loaded(server)

        run(vm, createWeekly)
        run(vm) { rotate(weekly) }

        assertEquals(emptyList<Pair<String, Boolean>>(), vm.warned)
    }

    @Test
    fun `a request that never left the phone is not flagged`() = test {
        listOf(UnknownHostException("crm.example"), ConnectException("refused")).forEach { cause ->
            val server = FakeFeedServer(weekly).apply {
                createError = ApiError.Network(cause)
                rotateError = ApiError.Network(cause)
            }
            val saved = SavedStateHandle()
            val vm = loaded(server, saved)

            run(vm, createWeekly)
            run(vm) { rotate(weekly) }

            assertEquals(emptyList<Pair<String, Boolean>>(), vm.warned)
            assertEquals(emptyList<Pair<String, Boolean>>(), loaded(server, saved).warned)
        }
    }

    @Test
    fun `rotating the outdated row, as the warning says, keeps the warning`() = test {
        val saved = SavedStateHandle()
        val server = FakeFeedServer(weekly)
        val vm = lostRotation(server, stale = true, saved = saved)

        run(vm) { rotate(weekly) }

        assertEquals(404, (vm.state.error as ApiError.Client).code)
        assertEquals(listOf(weeklyRotated), vm.warned)
        assertEquals(listOf(weeklyRotated), loaded(server, saved).warned)
    }

    @Test
    fun `a refused or unsent create keeps the warning about another feed`() = test {
        listOf(FakeFeedServer.notFound(), ApiError.Network(ConnectException())).forEach { error ->
            val saved = SavedStateHandle()
            val server = FakeFeedServer(weekly)
            val vm = lostRotation(server, saved = saved)
            server.createError = error

            run(vm) { create("Other", "headlines") }

            assertEquals(listOf(weeklyRotated), vm.warned)
            assertEquals(listOf(weeklyRotated), loaded(server, saved).warned)
        }
    }

    @Test
    fun `a second answer that is lost does not push out the first warning`() = test {
        val saved = SavedStateHandle()
        val server = FakeFeedServer(weekly, news)
        val vm = lostRotation(server, saved = saved)
        server.createLostAnswer = timeout()

        run(vm) { create("Other", "headlines") }

        val both = listOf(weeklyRotated, "Other" to false)
        assertEquals(both, vm.warned)
        assertEquals(both, loaded(server, saved).warned)
    }

    @Test
    fun `changing some other feed keeps the warning`() = test {
        val vm = lostRotation(FakeFeedServer(weekly, news))

        run(vm) { rotate(news) }
        run(vm) { dismissRevealedUrl() }
        run(vm, createWeekly)
        run(vm) { dismissRevealedUrl() }
        run(vm) { revoke(vm.state.feeds.first { it.name == "News" }) }

        assertEquals(listOf(weeklyRotated), vm.warned)
    }

    @Test
    fun `rotating or revoking the replacement settles the warning`() = test {
        listOf<FeedsViewModel.() -> Unit>(
            { rotate(row("new-1")) },
            { revoke(row("new-1")) }
        ).forEach { action ->
            val saved = SavedStateHandle()
            val server = FakeFeedServer(weekly, news)
            val vm = lostRotation(server, saved = saved)

            run(vm, action)
            run(vm) { dismissRevealedUrl() }

            assertEquals(emptyList<Pair<String, Boolean>>(), vm.warned)
            assertEquals(emptyList<Pair<String, Boolean>>(), loaded(server, saved).warned)
        }
    }

    @Test
    fun `retrying a rotation that never reached the server settles the warning`() = test {
        val server = FakeFeedServer(weekly).apply { rotateError = timeout() }
        val vm = loaded(server)
        run(vm) { rotate(weekly) }
        server.rotateError = null

        run(vm) { rotate(weekly) }

        assertEquals(emptyList<Pair<String, Boolean>>(), vm.warned)
    }

    @Test
    fun `losing the rotation of the replacement too leaves one warning, still settleable`() = test {
        val server = FakeFeedServer(weekly)
        val vm = lostRotation(server)
        server.rotateLostAnswer = timeout()
        run(vm) { rotate(row("new-1")) }
        server.rotateLostAnswer = null
        assertEquals(listOf(weeklyRotated), vm.warned)

        run(vm) { rotate(row("new-2")) }

        assertEquals(emptyList<Pair<String, Boolean>>(), vm.warned)
    }

    @Test
    fun `an outdated list settles nothing`() = test {
        val server = FakeFeedServer().apply { createLostAnswer = timeout() }
        val vm = loaded(server)
        server.listError = noConnection()
        run(vm, createWeekly)
        server.createLostAnswer = null
        run(vm, createWeekly)
        run(vm) { dismissRevealedUrl() }

        // The list on screen has only the second feed, not the one that was lost.
        run(vm) { revoke(row("new-2")) }

        assertEquals(listOf("Weekly" to false), vm.warned)
    }

    @Test
    fun `a create that works on the second try leaves nothing to warn about`() = test {
        val server = FakeFeedServer().apply { createError = timeout() }
        val vm = loaded(server)
        run(vm, createWeekly)
        server.createError = null

        run(vm, createWeekly)
        run(vm) { dismissRevealedUrl() }

        assertEquals(emptyList<Pair<String, Boolean>>(), vm.warned)
    }

    @Test
    fun `a rotation that works on the second try settles it even on an outdated list`() = test {
        val server = FakeFeedServer(weekly)
        val vm = loaded(server)
        server.rotateError = timeout()
        server.listError = noConnection()
        run(vm) { rotate(weekly) }
        server.rotateError = null

        run(vm) { rotate(weekly) }
        run(vm) { dismissRevealedUrl() }

        assertEquals(emptyList<Pair<String, Boolean>>(), vm.warned)
    }

    @Test
    fun `revoking the row whose rotation was lost settles it when that works`() = test {
        val server = FakeFeedServer(weekly)
        val vm = loaded(server)
        server.rotateError = timeout()
        server.listError = noConnection()
        run(vm) { rotate(weekly) }

        run(vm) { revoke(weekly) }

        assertEquals(emptyList<Pair<String, Boolean>>(), vm.warned)
    }

    @Test
    fun `after the lost feed is revoked, the second one of that name is left alone`() = test {
        val server = FakeFeedServer().apply { createLostAnswer = timeout() }
        val vm = loaded(server)
        run(vm, createWeekly)
        server.createLostAnswer = null
        run(vm, createWeekly)
        run(vm) { dismissRevealedUrl() }
        assertEquals(listOf("Weekly" to false), vm.warned)

        run(vm) { revoke(row("new-1")) }

        assertEquals(emptyList<Pair<String, Boolean>>(), vm.warned)
    }

    @Test
    fun `a feed that turns up later still gets its warning`() = test {
        val server = FakeFeedServer().apply { createError = timeout() }
        val vm = loaded(server)
        run(vm, createWeekly)
        assertEquals("no such feed in the list", emptyList<Pair<String, Boolean>>(), vm.warned)

        server.createError = null
        server.create(FeedInput(name = "Weekly", kind = "aggregate", detail = "headlines"))
        run(vm) { load() }

        assertEquals(listOf("Weekly" to false), vm.warned)
    }

    @Test
    fun `a warning for a feed revoked elsewhere is not shown`() = test {
        val server = FakeFeedServer(weekly)
        val vm = lostRotation(server)
        server.revokeElsewhere("new-1")

        run(vm) { load() }

        assertEquals(emptyList<Pair<String, Boolean>>(), vm.warned)
    }

    @Test
    fun `an outdated list shows the warning, since it cannot tell`() = test {
        val server = FakeFeedServer().apply { createError = timeout() }
        val vm = loaded(server)
        server.listError = noConnection()

        run(vm, createWeekly)

        assertEquals(listOf("Weekly" to false), vm.warned)
    }

    @Test
    fun `a feed that only shares the name does not settle the warning`() = test {
        val namesake = weekly.copy(id = "f-namesake")
        val vm = lostRotation(FakeFeedServer(weekly, namesake))

        run(vm) { revoke(namesake) }

        assertEquals(listOf(weeklyRotated), vm.warned)
    }

    @Test
    fun `two feeds that could be the lost one are settled only when both are dealt with`() = test {
        val server = FakeFeedServer().apply { createLostAnswer = timeout() }
        val vm = loaded(server)
        run(vm, createWeekly)
        run(vm, createWeekly)

        run(vm) { revoke(row("new-1")) }
        assertEquals(List(2) { "Weekly" to false }, vm.warned)

        run(vm) { revoke(row("new-2")) }
        assertEquals(emptyList<Pair<String, Boolean>>(), vm.warned)
    }

    @Test
    fun `revoking all settles every warning`() = test {
        val saved = SavedStateHandle()
        val server = FakeFeedServer(weekly, news)
        val vm = lostRotation(server, saved = saved)

        run(vm) { revokeAll() }

        assertEquals(emptyList<Pair<String, Boolean>>(), vm.warned)
        assertEquals(emptyList<Pair<String, Boolean>>(), loaded(server, saved).warned)
    }

    @Test
    fun `a revoke all that fails keeps the warning`() = test {
        val server = FakeFeedServer(weekly, news)
        val vm = lostRotation(server)
        server.revokeAllError = timeout()

        run(vm) { revokeAll() }

        assertEquals(listOf(weeklyRotated), vm.warned)
    }

    @Test
    fun `an address lost with the process is reported when the screen comes back`() = test {
        val inFlight = SavedStateHandle()
        val server = FakeFeedServer(weekly).apply { rotateGate = CompletableDeferred() }
        run(server.viewModel(inFlight).also { advanceUntilIdle() }) { rotate(weekly) }
        server.rotateGate = null
        assertEquals(listOf(weeklyRotated), loaded(server, inFlight).warned)

        val onScreen = SavedStateHandle()
        val other = FakeFeedServer()
        val shown = loaded(other, onScreen)
        run(shown, createWeekly)
        assertEquals("no warning while the address is on screen", 0, shown.warned.size)
        assertEquals(listOf("Weekly" to false), loaded(other, onScreen).warned)
        assertFalse(TOKEN in onScreen.keys().joinToString { "${onScreen.get<Any>(it)}" })
    }

    @Test
    fun `nothing is reported after the address was saved or the server refused`() = test {
        val saved = SavedStateHandle()
        val server = FakeFeedServer(weekly)
        val vm = loaded(server, saved)
        run(vm, createWeekly)
        run(vm) { dismissRevealedUrl() }
        assertEquals(0, loaded(server, saved).warned.size)

        server.rotateError = FakeFeedServer.notFound()
        run(vm) { rotate(weekly) }
        assertEquals(0, loaded(server, saved).warned.size)
    }

    @Test
    fun `a revoke or revoke all without an answer reads the list again`() = test {
        listOf<FeedsViewModel.() -> Unit>({ revoke(weekly) }, { revokeAll() }).forEach { action ->
            val server = FakeFeedServer(weekly)
            val vm = loaded(server)
            server.revokeError = timeout()
            server.revokeAllError = timeout()

            run(vm, action)

            assertEquals(2, server.count("list"))
        }
    }

    @Test
    fun `nothing is sent before the list was read once`() = test {
        val server = FakeFeedServer(weekly).apply { listError = noConnection() }
        val vm = loaded(server)

        run(vm, createWeekly)

        assertEquals(0, server.count("create"))
    }

    @Test
    fun `printing the state does not print the address`() = test {
        val vm = loaded(FakeFeedServer())
        run(vm, createWeekly)

        assertFalse(TOKEN in vm.state.toString())
    }
}
