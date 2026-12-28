package com.mycorrhizal.crm.feature.settings

import com.mycorrhizal.crm.domain.repository.DataAtRisk
import com.mycorrhizal.crm.domain.repository.DataLossChoice
import com.mycorrhizal.crm.feature.settings.FakeSessionsServer.Companion.desktop
import com.mycorrhizal.crm.feature.settings.FakeSessionsServer.Companion.laptop
import com.mycorrhizal.crm.feature.settings.FakeSessionsServer.Companion.thisDevice
import com.mycorrhizal.crm.model.network.SessionInfo
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.testing.MainDispatcherRule
import com.mycorrhizal.crm.ui.R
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

/** Issue #3896: Settings > Account > Active sessions. TC numbers are the ticket's. */
@OptIn(ExperimentalCoroutinesApi::class)
class SessionsViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private fun test(body: suspend TestScope.() -> Unit) =
        runTest(mainDispatcherRule.testDispatcher) { body() }

    /** A view model whose first load has finished. */
    private fun TestScope.loaded(server: FakeSessionsServer): SessionsViewModel =
        server.viewModel().also { advanceUntilIdle() }

    private fun TestScope.revoke(vm: SessionsViewModel, session: SessionInfo) {
        vm.revoke(session)
        // ADR 0052: signing out this device is confirmed in the data-loss dialog.
        if (session.current) {
            advanceUntilIdle()
            vm.onDataLoss(DataLossChoice.Confirm)
        }
        advanceUntilIdle()
    }

    private fun TestScope.revokeOthers(vm: SessionsViewModel) {
        vm.revokeOthers()
        advanceUntilIdle()
    }

    private val SessionsViewModel.state get() = uiState.value

    private fun assertStillSignedIn(vm: SessionsViewModel, server: FakeSessionsServer) {
        assertEquals("logged out", 0, server.count("logout"))
        assertNull(vm.events.value)
    }

    // --- Loading ---------------------------------------------------------------------------------

    @Test
    fun `TC2 opening the screen lists the sessions and is loading until they arrive`() = test {
        val gate = CompletableDeferred<Unit>()
        val server = FakeSessionsServer(laptop, thisDevice).apply { listGate = gate }
        val vm = loaded(server)

        assertTrue(vm.state.isLoading)
        assertEquals(emptyList<SessionInfo>(), vm.state.sessions)

        gate.complete(Unit)
        advanceUntilIdle()

        assertFalse(vm.state.isLoading)
        assertEquals(listOf(laptop, thisDevice), vm.state.sessions)
        assertNull(vm.state.loadError)
        assertNull(vm.state.error)
        assertNull("nothing was revoked yet", vm.state.revokedOthersCount)
        assertEquals("opening only reads", listOf("list"), server.calls)
        assertStillSignedIn(vm, server)
    }

    @Test
    fun `TC8 a failed load is an error, and retrying shows the sessions`() = test {
        val failure = FakeSessionsServer.serverError()
        val server = FakeSessionsServer(thisDevice, laptop).apply { listError = failure }
        val vm = loaded(server)

        assertSame(failure, vm.state.loadError)
        assertFalse(vm.state.isLoading)
        assertStillSignedIn(vm, server)

        server.listError = null
        vm.load()
        advanceUntilIdle()

        assertNull(vm.state.loadError)
        assertEquals(listOf(thisDevice, laptop), vm.state.sessions)
    }

    @Test
    fun `retrying without a connection keeps the error`() = test {
        val failure = FakeSessionsServer.noConnection()
        val server = FakeSessionsServer(thisDevice).apply { listError = failure }
        val vm = loaded(server)

        vm.load()
        advanceUntilIdle()

        assertEquals(2, server.count("list"))
        assertSame(failure, vm.state.loadError)
        assertFalse(vm.state.isLoading)
    }

    // --- One other session -----------------------------------------------------------------------

    @Test
    fun `TC3 signing out another session revokes it, reloads and keeps the rest`() = test {
        val server = FakeSessionsServer(thisDevice, laptop, desktop)
        val vm = loaded(server)

        revoke(vm, laptop)

        assertEquals(listOf("list", "revoke sid-laptop", "list"), server.calls)
        assertEquals(listOf(thisDevice, desktop), vm.state.sessions)
        assertNull(vm.state.error)
        assertEquals(R.string.settings_sessions_revoke_success, vm.state.messageRes)
        assertStillSignedIn(vm, server)
    }

    @Test
    fun `a revoke that succeeds but whose reload fails removes the row and shows the error`() =
        test {
            val failure = FakeSessionsServer.noConnection()
            val server = FakeSessionsServer(thisDevice, laptop)
            val vm = loaded(server)
            server.listError = failure

            revoke(vm, laptop)

            assertEquals(listOf("list", "revoke sid-laptop", "list"), server.calls)
            assertEquals(listOf(thisDevice), vm.state.sessions)
            assertSame(failure, vm.state.error)
            assertEquals(R.string.settings_sessions_revoke_success, vm.state.messageRes)
        }

    @Test
    fun `TC7 a failed revoke keeps the row, shows the error and stays signed in`() = test {
        val failure = FakeSessionsServer.serverError()
        val server = FakeSessionsServer(thisDevice, laptop).apply { revokeError = failure }
        val vm = loaded(server)

        revoke(vm, laptop)

        assertEquals(1, server.count("revoke sid-laptop"))
        assertEquals(listOf(thisDevice, laptop), vm.state.sessions)
        assertSame(failure, vm.state.error)
        assertStillSignedIn(vm, server)
    }

    @Test
    fun `a revoke can be tried again after it failed, which clears the error`() = test {
        val server = FakeSessionsServer(thisDevice, laptop)
            .apply { revokeError = FakeSessionsServer.noConnection() }
        val vm = loaded(server)
        revoke(vm, laptop)

        server.revokeError = null
        revoke(vm, laptop)

        assertEquals(2, server.count("revoke sid-laptop"))
        assertEquals(listOf(thisDevice), vm.state.sessions)
        assertNull(vm.state.error)
    }

    @Test
    fun `a session that is already gone is treated as gone and the list reloads`() = test {
        val server = FakeSessionsServer(thisDevice, laptop, desktop)
        val vm = loaded(server)
        server.sessions = listOf(thisDevice, desktop)

        revoke(vm, laptop)

        assertEquals(listOf("list", "revoke sid-laptop", "list"), server.calls)
        assertNull(vm.state.error)
        assertEquals(listOf(thisDevice, desktop), vm.state.sessions)
        assertEquals(R.string.settings_sessions_revoke_success, vm.state.messageRes)
        assertStillSignedIn(vm, server)

        revoke(vm, desktop)
        assertEquals(listOf(thisDevice), vm.state.sessions)
    }

    @Test
    fun `a second tap while a revoke is in flight sends nothing`() = test {
        val gate = CompletableDeferred<Unit>()
        val server = FakeSessionsServer(thisDevice, laptop).apply { revokeGate = gate }
        val vm = loaded(server)

        // Two taps before anything has run, then one while the request waits for its answer.
        vm.revoke(laptop)
        vm.revoke(laptop)
        advanceUntilIdle()
        revoke(vm, laptop)
        assertEquals(1, server.count("revoke sid-laptop"))

        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(1, server.count("revoke sid-laptop"))
        assertEquals(listOf(thisDevice), vm.state.sessions)
        assertNull(vm.state.error)
    }

    // --- All other sessions ----------------------------------------------------------------------

    @Test
    fun `TC5 signing out the others leaves this device and reports the count`() = test {
        val server = FakeSessionsServer(thisDevice, laptop, desktop)
        val vm = loaded(server)

        revokeOthers(vm)

        assertEquals(listOf("list", "revokeOthers", "list"), server.calls)
        assertEquals(listOf(thisDevice), vm.state.sessions)
        assertEquals("the reload must not clear it", 2, vm.state.revokedOthersCount)
        assertNull(vm.state.error)
        assertStillSignedIn(vm, server)
    }

    @Test
    fun `the count is the server's, not the number of rows on screen`() = test {
        // Another device signed in after the list was loaded.
        val server = FakeSessionsServer(thisDevice, laptop).apply { revokedCount = 2 }
        val vm = loaded(server)

        revokeOthers(vm)

        assertEquals(2, vm.state.revokedOthersCount)
    }

    @Test
    fun `a count of 0 is reported, not treated as nothing happened`() = test {
        val server = FakeSessionsServer(thisDevice, laptop).apply { revokedCount = 0 }
        val vm = loaded(server)

        revokeOthers(vm)

        assertEquals(0, vm.state.revokedOthersCount)
        assertNull(vm.state.error)
    }

    @Test
    fun `signing out the others keeps the count and removes the rows when the reload fails`() =
        test {
            val failure = FakeSessionsServer.noConnection()
            val server = FakeSessionsServer(thisDevice, laptop, desktop)
            val vm = loaded(server)
            server.listError = failure

            revokeOthers(vm)

            assertEquals(listOf("list", "revokeOthers", "list"), server.calls)
            assertEquals(listOf(thisDevice), vm.state.sessions)
            assertEquals(2, vm.state.revokedOthersCount)
            assertSame(failure, vm.state.error)
        }

    @Test
    fun `failing to sign out the others keeps every row and shows the error`() = test {
        val failure = FakeSessionsServer.serverError()
        val server = FakeSessionsServer(thisDevice, laptop, desktop)
            .apply { revokeOthersError = failure }
        val vm = loaded(server)

        revokeOthers(vm)

        assertEquals(1, server.count("revokeOthers"))
        assertEquals(listOf(thisDevice, laptop, desktop), vm.state.sessions)
        assertSame(failure, vm.state.error)
        assertNull(vm.state.revokedOthersCount)
        assertStillSignedIn(vm, server)
    }

    @Test
    fun `a second tap on sign out the others sends nothing`() = test {
        val gate = CompletableDeferred<Unit>()
        val server = FakeSessionsServer(thisDevice, laptop).apply { revokeOthersGate = gate }
        val vm = loaded(server)

        vm.revokeOthers()
        vm.revokeOthers()
        advanceUntilIdle()
        revokeOthers(vm)
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(1, server.count("revokeOthers"))
        assertEquals("a second answer would say 0", 1, vm.state.revokedOthersCount)
    }

    // --- Failures, overlaps and old messages -------------------------------------------------------

    @Test
    fun `a revoke whose answer is lost reloads, and keeps saying it failed`() = test {
        val server = FakeSessionsServer(thisDevice, laptop, desktop)
        val vm = loaded(server)
        server.loseRevokeResponse = true

        revoke(vm, laptop)

        assertEquals(listOf("list", "revoke sid-laptop", "list"), server.calls)
        assertEquals(listOf(thisDevice, desktop), vm.state.sessions)
        assertTrue(vm.state.error is ApiError.Network)
        assertNull(vm.state.messageRes)
    }

    @Test
    fun `signing out the others with a lost answer reloads, and keeps saying it failed`() = test {
        val server = FakeSessionsServer(thisDevice, laptop, desktop)
        val vm = loaded(server)
        server.loseRevokeResponse = true

        revokeOthers(vm)

        assertEquals(listOf("list", "revokeOthers", "list"), server.calls)
        assertEquals(listOf(thisDevice), vm.state.sessions)
        assertTrue(vm.state.error is ApiError.Network)
        assertNull(vm.state.revokedOthersCount)
    }

    @Test
    fun `a failed revoke keeps its own error when the reload fails too`() = test {
        val failure = FakeSessionsServer.serverError()
        val server = FakeSessionsServer(thisDevice, laptop).apply { revokeError = failure }
        val vm = loaded(server)
        server.listError = FakeSessionsServer.noConnection()

        revoke(vm, laptop)

        assertEquals(2, server.count("list"))
        assertSame(failure, vm.state.error)
        assertEquals(listOf(thisDevice, laptop), vm.state.sessions)
    }

    @Test
    fun `a late reload from an earlier revoke does not bring a revoked row back`() = test {
        val server = FakeSessionsServer(thisDevice, laptop, desktop)
        val vm = loaded(server)
        val slow = CompletableDeferred<Unit>()
        server.listGate = slow
        revoke(vm, laptop)
        server.listGate = null

        revoke(vm, desktop)
        slow.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf(thisDevice), vm.state.sessions)
    }

    @Test
    fun `revoking a session clears the earlier count of signed-out sessions`() = test {
        val server = FakeSessionsServer(thisDevice, laptop, desktop)
        val vm = loaded(server)
        revokeOthers(vm)
        server.sessions = listOf(thisDevice, laptop)
        vm.load()
        advanceUntilIdle()
        assertNull("a reload clears the count", vm.state.revokedOthersCount)

        revokeOthers(vm)
        server.sessions = listOf(thisDevice, laptop)
        revoke(vm, laptop)

        assertNull(vm.state.revokedOthersCount)
        assertEquals(R.string.settings_sessions_revoke_success, vm.state.messageRes)
    }

    // --- This device -----------------------------------------------------------------------------

    @Test
    fun `TC6 signing out this device logs out like Settings and then says so`() = test {
        val gate = CompletableDeferred<Unit>()
        val server = FakeSessionsServer(thisDevice, laptop).apply { logoutGate = gate }
        val vm = loaded(server)

        revoke(vm, thisDevice)
        // Only the normal Log out path: it deregisters push while the session still works, then
        // revokes the session, then clears the local copy. Revoking first would 401 the push delete.
        // No list reload either: its 401 could sign a phone with biometric sign-in back in.
        assertEquals(listOf("list", "logout"), server.calls)
        assertNull("the local session is not cleared yet", vm.events.value)

        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(SettingsEvent.LoggedOut, vm.events.value)
        assertEquals(listOf("list", "logout"), server.calls)
        assertNull(vm.state.error)

        vm.onEventShown()
        assertNull("the event is one-shot", vm.events.value)
    }

    @Test
    fun `a second tap on sign out for this device logs out once`() = test {
        val gate = CompletableDeferred<Unit>()
        val server = FakeSessionsServer(thisDevice).apply { logoutGate = gate }
        val vm = loaded(server)

        vm.revoke(thisDevice)
        vm.revoke(thisDevice)
        advanceUntilIdle()
        vm.onDataLoss(DataLossChoice.Confirm)
        vm.onDataLoss(DataLossChoice.Confirm)
        advanceUntilIdle()
        // The server has answered, but the local sign-out is still running.
        revoke(vm, thisDevice)
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf("list", "logout"), server.calls)
        assertEquals(SettingsEvent.LoggedOut, vm.events.value)
    }

    @Test
    fun `signing out this device waits for the dialog when data is at risk`() = test {
        val server = FakeSessionsServer(thisDevice).apply { risk = DataAtRisk(1, 0, 0) }
        val vm = loaded(server)

        vm.revoke(thisDevice)
        advanceUntilIdle()

        assertEquals(DataAtRisk(1, 0, 0), vm.dataLoss.value?.risk)
        vm.onDataLoss(DataLossChoice.Cancel)
        advanceUntilIdle()
        assertEquals(listOf("list"), server.calls)
    }
}
