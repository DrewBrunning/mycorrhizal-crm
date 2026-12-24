package com.mycorrhizal.crm.feature.settings

import com.mycorrhizal.crm.domain.repository.SessionState
import com.mycorrhizal.crm.feature.settings.FakeSelfContactServer.Companion.ALICE_NAME
import com.mycorrhizal.crm.feature.settings.FakeSelfContactServer.Companion.alice
import com.mycorrhizal.crm.feature.settings.FakeSelfContactServer.Companion.bob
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

/** Issue #3897: Settings > Account > Your contact. TC numbers are the ticket's. */
@OptIn(ExperimentalCoroutinesApi::class)
class SelfContactViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private fun test(body: suspend TestScope.() -> Unit) =
        runTest(mainDispatcherRule.testDispatcher) { body() }

    /** A view model whose first lookup has finished, unless a gate holds it. */
    private fun TestScope.loaded(server: FakeSelfContactServer): SelfContactViewModel =
        server.viewModel().also { advanceUntilIdle() }

    private fun TestScope.clear(vm: SelfContactViewModel) {
        vm.clear()
        advanceUntilIdle()
    }

    private val SelfContactViewModel.state get() = uiState.value

    private fun assertShowsAlice(vm: SelfContactViewModel) {
        assertTrue(vm.state.isSet)
        assertEquals(alice, vm.state.contact)
    }

    private fun assertNothingSet(vm: SelfContactViewModel) {
        assertFalse(vm.state.isSet)
        assertNull(vm.state.contact)
    }

    // --- What the row shows ----------------------------------------------------------------------

    @Test
    fun `TC1 the contact marked as me is looked up by its uid`() = test {
        val server = FakeSelfContactServer("uid-alice", bob, alice)
        val vm = loaded(server)

        assertShowsAlice(vm)
        assertEquals(ALICE_NAME, vm.state.contact?.displayName)
        assertEquals(setOf(listOf("uid-alice")), server.lookups.toSet())
        assertFalse(vm.state.isClearing)
        assertNull(vm.state.error)
        assertNull("nothing was cleared yet", vm.state.messageRes)
        assertEquals("opening only reads", emptyList<String?>(), server.updates)
    }

    @Test
    fun `the lookup is marked loading until it answers`() = test {
        val gate = CompletableDeferred<Unit>()
        val server = FakeSelfContactServer("uid-alice", alice)
            .apply { lookupGates["uid-alice"] = gate }
        val vm = server.viewModel()
        advanceUntilIdle()

        assertTrue(vm.state.isSet)
        assertNull("not resolved yet", vm.state.contact)
        assertTrue(vm.state.isLoading)

        gate.complete(Unit)
        advanceUntilIdle()

        assertShowsAlice(vm)
        assertFalse(vm.state.isLoading)
    }

    @Test
    fun `TC3 without a contact marked as me nothing is set and nothing is looked up`() = test {
        val server = FakeSelfContactServer(null, alice)
        val vm = loaded(server)

        assertNothingSet(vm)
        assertEquals(emptyList<List<String>>(), server.lookups)
    }

    private fun TestScope.assertSetButUnknown(server: FakeSelfContactServer) {
        val vm = loaded(server)

        assertTrue("Clear must stay available", vm.state.isSet)
        assertNull(vm.state.contact)
        assertEquals(setOf(listOf("uid-alice")), server.lookups.toSet())

        clear(vm)

        assertEquals(listOf<String?>(null), server.updates)
        assertNothingSet(vm)
    }

    @Test
    fun `TC6 a contact the lookup does not return stays set, and can be cleared`() = test {
        assertSetButUnknown(FakeSelfContactServer("uid-alice", bob))
    }

    @Test
    fun `TC6 a failed lookup stays set, and can be cleared`() = test {
        assertSetButUnknown(
            FakeSelfContactServer("uid-alice", alice)
                .apply { lookupError = FakeSelfContactServer.serverError() }
        )
    }

    @Test
    fun `TC6 a lookup without a connection stays set`() = test {
        val server = FakeSelfContactServer("uid-alice", alice)
            .apply { lookupError = FakeSelfContactServer.noConnection() }
        val vm = loaded(server)

        assertTrue(vm.state.isSet)
        assertNull(vm.state.contact)
    }

    // --- The pointer changes while Settings is open ----------------------------------------------

    @Test
    fun `TC7 marking a contact on its own page shows it without a restart`() = test {
        val server = FakeSelfContactServer(null, alice, bob)
        val vm = loaded(server)
        assertNothingSet(vm)

        // What ContactDetailViewModel.toggleMe does.
        server.authRepository.updateSelfContact("uid-bob")
        advanceUntilIdle()

        assertTrue(vm.state.isSet)
        assertEquals(bob, vm.state.contact)
        assertEquals(setOf(listOf("uid-bob")), server.lookups.toSet())
    }

    @Test
    fun `marking someone else replaces the contact`() = test {
        val server = FakeSelfContactServer("uid-alice", alice, bob)
        val vm = loaded(server)
        assertShowsAlice(vm)

        server.mark("uid-bob")
        advanceUntilIdle()

        assertEquals(bob, vm.state.contact)
    }

    @Test
    fun `the old contact is not kept when the new one cannot be found`() = test {
        val server = FakeSelfContactServer("uid-alice", alice)
        val vm = loaded(server)
        assertShowsAlice(vm)

        server.mark("uid-gone")
        advanceUntilIdle()

        assertTrue(vm.state.isSet)
        assertNull(vm.state.contact)
    }

    @Test
    fun `a lookup that failed for one contact works for the next`() = test {
        val server = FakeSelfContactServer("uid-bob", alice, bob)
            .apply { lookupError = FakeSelfContactServer.noConnection() }
        val vm = loaded(server)
        assertNull(vm.state.contact)

        server.lookupError = null
        server.mark("uid-alice")
        advanceUntilIdle()

        assertShowsAlice(vm)
    }

    @Test
    fun `a late lookup does not bring back a contact that was unmarked meanwhile`() = test {
        val gate = CompletableDeferred<Unit>()
        val server = FakeSelfContactServer("uid-alice", alice)
            .apply { lookupGates["uid-alice"] = gate }
        val vm = loaded(server)
        assertEquals("the lookup is under way", listOf("uid-alice"), server.lookups.single())

        server.mark(null)
        advanceUntilIdle()
        gate.complete(Unit)
        advanceUntilIdle()

        assertNothingSet(vm)
    }

    @Test
    fun `a late lookup does not replace the contact marked after it`() = test {
        val gate = CompletableDeferred<Unit>()
        val server = FakeSelfContactServer("uid-bob", alice, bob)
            .apply { lookupGates["uid-bob"] = gate }
        val vm = loaded(server)

        server.mark("uid-alice")
        advanceUntilIdle()
        assertShowsAlice(vm)
        gate.complete(Unit)
        advanceUntilIdle()

        assertShowsAlice(vm)
    }

    // --- Clear -----------------------------------------------------------------------------------

    @Test
    fun `TC4 clearing sends null and then shows nothing set`() = test {
        val gate = CompletableDeferred<Unit>()
        val server = FakeSelfContactServer("uid-alice", alice).apply { updateGate = gate }
        val vm = loaded(server)

        clear(vm)
        assertTrue(vm.state.isClearing)
        assertNull("not cleared yet", vm.state.messageRes)

        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf<String?>(null), server.updates)
        assertNothingSet(vm)
        assertFalse(vm.state.isClearing)
        assertNull(vm.state.error)
        assertEquals(R.string.settings_self_contact_clear_success, vm.state.messageRes)
        // The badge on Alice reads the same session value (see the contacts feature's tests).
        assertNull(server.session.value.selfContactVCardUid)
    }

    @Test
    fun `TC5 a failed clear keeps the contact and shows the error`() = test {
        val failure = FakeSelfContactServer.serverError()
        val server = FakeSelfContactServer("uid-alice", alice).apply { updateError = failure }
        val vm = loaded(server)

        clear(vm)

        assertEquals(listOf<String?>(null), server.updates)
        assertShowsAlice(vm)
        assertSame(failure, vm.state.error)
        assertFalse(vm.state.isClearing)
        assertNull(vm.state.messageRes)
    }

    @Test
    fun `clearing again after a failure works and removes the error`() = test {
        val failure = FakeSelfContactServer.noConnection()
        val server = FakeSelfContactServer("uid-alice", alice).apply { updateError = failure }
        val vm = loaded(server)
        clear(vm)
        assertSame(failure, vm.state.error)

        server.updateError = null
        clear(vm)

        assertEquals(listOf<String?>(null, null), server.updates)
        assertNothingSet(vm)
        assertNull(vm.state.error)
        assertEquals(R.string.settings_self_contact_clear_success, vm.state.messageRes)
    }

    @Test
    fun `a second Clear while the first is in flight sends nothing`() = test {
        val gate = CompletableDeferred<Unit>()
        val server = FakeSelfContactServer("uid-alice", alice).apply { updateGate = gate }
        val vm = loaded(server)

        // Two taps before anything has run, then one while the request waits for its answer.
        vm.clear()
        vm.clear()
        advanceUntilIdle()
        clear(vm)
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf<String?>(null), server.updates)
        assertNothingSet(vm)
    }

    // --- The profile has not been read yet -------------------------------------------------------

    private fun assertUnknown(vm: SelfContactViewModel) {
        assertNothingSet(vm)
        assertTrue("unknown must not read as not set", vm.state.isLoading)
    }

    @Test
    fun `a restored session is unknown until its profile arrives, then shows the contact`() = test {
        val server = FakeSelfContactServer("uid-alice", alice, profileRead = false)
        val vm = loaded(server)
        assertUnknown(vm)

        server.profileArrives()
        advanceUntilIdle()

        assertShowsAlice(vm)
        assertFalse(vm.state.isLoading)
    }

    @Test
    fun `a restored session whose profile has nothing marked then reads as not set`() = test {
        val server = FakeSelfContactServer(null, alice, profileRead = false)
        val vm = loaded(server)
        assertUnknown(vm)

        server.profileArrives()
        advanceUntilIdle()

        assertNothingSet(vm)
        assertFalse(vm.state.isLoading)
    }

    @Test
    fun `a failed profile read leaves the pointer unknown without an error`() = test {
        val server = FakeSelfContactServer("uid-alice", alice, profileRead = false)
            .apply { profileError = FakeSelfContactServer.noConnection() }
        val vm = loaded(server)

        refresh(vm)

        assertUnknown(vm)
        assertNull(vm.state.error)
    }

    /** What a switch to another signed-in server does to the session (Account > Servers). */
    private fun TestScope.switchServer(server: FakeSelfContactServer, selfUid: String?) {
        server.serverUid = selfUid
        server.session.value = SessionState(isLoggedIn = true)
        advanceUntilIdle()
    }

    @Test
    fun `after a server switch the row is unknown until the new profile is read`() = test {
        val server = FakeSelfContactServer("uid-alice", alice, bob)
        val vm = loaded(server)
        assertShowsAlice(vm)

        switchServer(server, selfUid = "uid-bob")
        assertUnknown(vm)

        refresh(vm)

        assertTrue(vm.state.isSet)
        assertEquals(bob, vm.state.contact)
        assertFalse(vm.state.isLoading)
    }

    @Test
    fun `after a switch to a server that cannot be reached the row stays unknown`() = test {
        val server = FakeSelfContactServer("uid-alice", alice)
        val vm = loaded(server)

        server.profileError = FakeSelfContactServer.noConnection()
        switchServer(server, selfUid = "uid-bob")
        refresh(vm)

        assertUnknown(vm)
    }

    @Test
    fun `a lookup under way at a server switch does not bring its contact back`() = test {
        val gate = CompletableDeferred<Unit>()
        val server = FakeSelfContactServer("uid-alice", alice)
            .apply { lookupGates["uid-alice"] = gate }
        val vm = loaded(server)

        switchServer(server, selfUid = null)
        gate.complete(Unit)
        advanceUntilIdle()

        assertUnknown(vm)
    }

    // --- Coming back re-reads the pointer --------------------------------------------------------

    private fun TestScope.refresh(vm: SelfContactViewModel, readProfile: Boolean = true) {
        vm.refresh(readProfile)
        advanceUntilIdle()
    }

    @Test
    fun `refresh picks up a contact marked elsewhere`() = test {
        val server = FakeSelfContactServer("uid-alice", alice, bob)
        val vm = loaded(server)

        server.serverUid = "uid-bob"
        refresh(vm)

        assertEquals(1, server.profileReads)
        assertEquals(bob, vm.state.contact)
    }

    @Test
    fun `refresh finds out that a clear whose answer was lost did happen`() = test {
        val server = FakeSelfContactServer("uid-alice", alice)
            .apply { loseUpdateResponse = true }
        val vm = loaded(server)
        clear(vm)
        assertShowsAlice(vm)

        refresh(vm)

        assertNothingSet(vm)
        assertNull(vm.state.error)
    }

    @Test
    fun `refresh does not read the profile when asked not to`() = test {
        val server = FakeSelfContactServer("uid-alice", alice)
        val vm = loaded(server)

        refresh(vm, readProfile = false)

        assertEquals(0, server.profileReads)
        assertShowsAlice(vm)
    }

    @Test
    fun `a refresh during a clear reads only once the clear has answered`() = test {
        val gate = CompletableDeferred<Unit>()
        val server = FakeSelfContactServer("uid-alice", alice).apply { updateGate = gate }
        val vm = loaded(server)
        clear(vm)

        refresh(vm)
        assertEquals("read while the clear was in flight", 0, server.profileReads)
        assertTrue(vm.state.isClearing)

        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(1, server.profileReads)
        assertNothingSet(vm)
        assertEquals(R.string.settings_self_contact_clear_success, vm.state.messageRes)
    }

    @Test
    fun `the read put off until after a failed clear keeps its error`() = test {
        val gate = CompletableDeferred<Unit>()
        val failure = FakeSelfContactServer.serverError()
        val server = FakeSelfContactServer("uid-alice", alice).apply {
            updateGate = gate
            updateError = failure
        }
        val vm = loaded(server)
        clear(vm)
        refresh(vm)

        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(1, server.profileReads)
        assertShowsAlice(vm)
        assertSame(failure, vm.state.error)
    }

    // --- Old messages ----------------------------------------------------------------------------

    @Test
    fun `a failed clear's error goes when the contact is unmarked elsewhere`() = test {
        val server = FakeSelfContactServer("uid-alice", alice)
            .apply { updateError = FakeSelfContactServer.serverError() }
        val vm = loaded(server)
        clear(vm)

        server.mark(null)
        advanceUntilIdle()

        assertNull(vm.state.error)
    }

    @Test
    fun `coming back removes an old error`() = test {
        val server = FakeSelfContactServer("uid-alice", alice)
            .apply { updateError = FakeSelfContactServer.serverError() }
        val vm = loaded(server)
        clear(vm)

        refresh(vm, readProfile = false)

        assertNull(vm.state.error)
    }

    @Test
    fun `coming back removes an old success message`() = test {
        val server = FakeSelfContactServer("uid-alice", alice)
        val vm = loaded(server)
        clear(vm)

        refresh(vm)

        assertNull(vm.state.messageRes)
    }
}
