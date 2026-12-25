package com.mycorrhizal.crm.feature.settings

import com.mycorrhizal.crm.feature.settings.FakeSystemStatusServer.Companion.healthy
import com.mycorrhizal.crm.feature.settings.FakeSystemStatusServer.Companion.noConnection
import com.mycorrhizal.crm.feature.settings.FakeSystemStatusServer.Companion.notAnAdmin
import com.mycorrhizal.crm.feature.settings.FakeSystemStatusServer.Companion.outdated
import com.mycorrhizal.crm.feature.settings.FakeSystemStatusServer.Companion.serverError
import com.mycorrhizal.crm.testing.MainDispatcherRule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Issue #3903: Settings > Administration > System status. TC numbers are the ticket's. */
@OptIn(ExperimentalCoroutinesApi::class)
class SystemStatusViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private fun test(body: suspend TestScope.() -> Unit) =
        runTest(mainDispatcherRule.testDispatcher) { body() }

    /** A view model whose first load has finished, unless it is gated. */
    private fun TestScope.loaded(server: FakeSystemStatusServer): SystemStatusViewModel =
        server.viewModel().also { advanceUntilIdle() }

    private fun TestScope.refresh(vm: SystemStatusViewModel) {
        vm.load()
        advanceUntilIdle()
    }

    private val SystemStatusViewModel.state get() = uiState.value

    @Test
    fun `TC4 opening the screen asks once and is loading until the answer arrives`() = test {
        val gate = CompletableDeferred<Unit>()
        val server = FakeSystemStatusServer().apply { gates += gate }
        val vm = loaded(server)

        assertTrue(vm.state.isLoading)
        assertNull(vm.state.status)
        assertNull(vm.state.error)

        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(healthy, vm.state.status)
        assertFalse(vm.state.isLoading)
        assertNull(vm.state.error)
        assertEquals(1, server.requests)
    }

    @Test
    fun `TC8 refreshing asks again, keeps the old values meanwhile and shows the new ones`() =
        test {
            val server = FakeSystemStatusServer(healthy)
            val vm = loaded(server)
            val gate = CompletableDeferred<Unit>()
            server.gates += gate
            server.status = outdated

            refresh(vm)

            assertEquals(2, server.requests)
            assertTrue(vm.state.isLoading)
            assertEquals(healthy, vm.state.status)

            gate.complete(Unit)
            advanceUntilIdle()

            assertEquals(outdated, vm.state.status)
            assertFalse(vm.state.isLoading)
            assertNull(vm.state.error)
        }

    @Test
    fun `TC9 a failed refresh keeps the old values and is an error until the next one works`() =
        test {
            listOf(noConnection(), serverError(), notAnAdmin()).forEach { failure ->
                val server = FakeSystemStatusServer(healthy)
                val vm = loaded(server)
                server.status = outdated
                server.error = failure

                refresh(vm)

                assertSame(failure, vm.state.error)
                assertEquals(healthy, vm.state.status)
                assertFalse(vm.state.isLoading)

                server.error = null
                refresh(vm)

                assertNull(vm.state.error)
                assertEquals(outdated, vm.state.status)
                assertEquals(3, server.requests)
            }
        }

    @Test
    fun `TC10 a failed first load is an error without values, and retrying recovers`() = test {
        listOf(noConnection(), serverError(), notAnAdmin()).forEach { failure ->
            val server = FakeSystemStatusServer().apply { error = failure }
            val vm = loaded(server)

            assertSame(failure, vm.state.error)
            assertNull(vm.state.status)
            assertFalse(vm.state.isLoading)

            server.error = null
            refresh(vm)

            assertNull(vm.state.error)
            assertEquals(healthy, vm.state.status)
        }
    }

    /** Refusing the second refresh is as good as ignoring the answer to the first. */
    @Test
    fun `an older answer that arrives last does not replace a newer one`() = test {
        val server = FakeSystemStatusServer(healthy)
        val vm = loaded(server)
        val first = CompletableDeferred<Unit>()
        val second = CompletableDeferred<Unit>()
        server.gates += listOf(first, second)

        server.status = healthy.copy(overall = "degraded")
        refresh(vm)
        server.status = outdated
        refresh(vm)
        second.complete(Unit)
        advanceUntilIdle()
        first.complete(Unit)
        advanceUntilIdle()

        assertTrue("no refresh was sent", server.requests > 1)
        assertEquals(server.snapshots.last(), vm.state.status)
        assertFalse(vm.state.isLoading)
        assertNull(vm.state.error)
    }
}
