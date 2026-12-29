package com.mycorrhizal.crm.feature.settings

import android.content.Context
import androidx.lifecycle.ViewModelStore
import com.mycorrhizal.crm.data.passkey.PasskeyResult
import com.mycorrhizal.crm.feature.settings.FakeAccountServer.Companion.ASSERTION
import com.mycorrhizal.crm.feature.settings.FakeAccountServer.Companion.CODE
import com.mycorrhizal.crm.feature.settings.FakeAccountServer.Companion.NEXT_CODE
import com.mycorrhizal.crm.feature.settings.FakeAccountServer.Companion.OPTIONS
import com.mycorrhizal.crm.feature.settings.FakeAccountServer.Companion.PASSWORD
import com.mycorrhizal.crm.feature.settings.FakeAccountServer.Companion.WRONG_PASSWORD
import com.mycorrhizal.crm.feature.settings.FakeAccountServer.Companion.alex
import com.mycorrhizal.crm.feature.settings.FakeAccountServer.Companion.passkey
import com.mycorrhizal.crm.feature.settings.FakeAccountServer.Companion.robin
import com.mycorrhizal.crm.feature.settings.FakeAccountServer.Request
import com.mycorrhizal.crm.model.network.ErrorReasonCode
import com.mycorrhizal.crm.model.network.UserDirectoryEntry
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.testing.MainDispatcherRule
import com.mycorrhizal.crm.ui.R
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Issue #3898: Settings > Account > Delete account. TC numbers are the ticket's. */
@OptIn(ExperimentalCoroutinesApi::class)
class DeleteAccountViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private fun test(body: suspend TestScope.() -> Unit) =
        runTest(mainDispatcherRule.testDispatcher) { body() }

    /** The view model of a confirmation that has just opened. */
    private fun TestScope.opened(server: FakeAccountServer): DeleteAccountViewModel =
        server.viewModel().also { advanceUntilIdle() }

    private fun TestScope.delete(
        vm: DeleteAccountViewModel,
        password: String = PASSWORD,
        code: String = ""
    ) {
        vm.delete(password, code)
        advanceUntilIdle()
    }

    private val DeleteAccountViewModel.state get() = uiState.value

    /** The app's local data goes with `logout()` and with nothing else, so this covers both. */
    private fun assertStillSignedIn(vm: DeleteAccountViewModel, server: FakeAccountServer) {
        assertEquals("logged out", 0, server.count("logout"))
        assertNull(vm.events.value)
        assertFalse(vm.state.isDeleting)
    }

    private fun assertDeletedAndSignedOut(vm: DeleteAccountViewModel, server: FakeAccountServer) {
        assertTrue("not deleted", server.deleted)
        assertEquals(1, server.count("logout"))
        assertEquals("logged out before the answer", "logout", server.calls.last())
        assertEquals(SettingsEvent.LoggedOut, vm.events.value)
        assertNull(vm.state.error)
    }

    // --- Opening ---------------------------------------------------------------------------------

    @Test
    fun `opening the confirmation deletes nothing and has nothing to choose`() = test {
        val server = FakeAccountServer()
        val vm = opened(server)

        assertEquals("opening only reads", listOf("status"), server.calls)
        assertFalse(vm.state.isLoading)
        assertFalse(vm.state.needsCode)
        assertEquals(emptyList<UserDirectoryEntry>(), vm.state.candidates)
        assertNull(vm.state.newAdmin)
        assertNull(vm.state.error)
        assertStillSignedIn(vm, server)
    }

    @Test
    fun `TC7 an account with an authenticator app needs a code, known once the status loads`() =
        test {
            val gate = CompletableDeferred<Unit>()
            val server = FakeAccountServer(authenticatorApp = true).apply { statusGate = gate }
            val vm = opened(server)
            assertTrue(vm.state.isLoading)

            // Until then the app cannot know that a code is missing.
            delete(vm)
            assertEquals(emptyList<Request>(), server.requests)

            gate.complete(Unit)
            advanceUntilIdle()

            assertFalse(vm.state.isLoading)
            assertTrue(vm.state.needsCode)
        }

    // --- Deleting --------------------------------------------------------------------------------

    @Test
    fun `TC4 the right password deletes the account, logs out like Settings, then says so`() =
        test {
            val gate = CompletableDeferred<Unit>()
            val server = FakeAccountServer().apply { logoutGate = gate }
            val vm = opened(server)

            delete(vm)

            assertEquals(listOf(Request(PASSWORD, null, null)), server.requests)
            assertEquals(listOf("status", "delete", "logout"), server.calls)
            assertNull("the local session is not cleared yet", vm.events.value)

            gate.complete(Unit)
            advanceUntilIdle()

            assertDeletedAndSignedOut(vm, server)
            vm.onEventShown()
            assertNull("the event is one-shot", vm.events.value)
        }

    @Test
    fun `the local session is kept until the server has answered`() = test {
        val gate = CompletableDeferred<Unit>()
        val server = FakeAccountServer().apply { deleteGate = gate }
        val vm = opened(server)

        delete(vm)

        assertTrue(vm.state.isDeleting)
        assertEquals(listOf("status", "delete"), server.calls)
        assertNull(vm.events.value)

        gate.complete(Unit)
        advanceUntilIdle()
        assertDeletedAndSignedOut(vm, server)
    }

    @Test
    fun `the password is passed on exactly as typed`() = test {
        listOf(" fake pass ", "   ", "f\u00e4ke-\u5bc6\u7801-\uD83D\uDD11").forEach { typed ->
            val server = FakeAccountServer()
            delete(opened(server), password = typed)
            assertEquals(listOf(Request(typed, null, null)), server.requests)
        }
    }

    @Test
    fun `TC10 without a password nothing is sent`() = test {
        val server = FakeAccountServer()
        val vm = opened(server)

        delete(vm, password = "")

        assertEquals(emptyList<Request>(), server.requests)
        assertStillSignedIn(vm, server)
    }

    @Test
    fun `further taps while deleting, or while logging out after it, send nothing`() = test {
        val answer = CompletableDeferred<Unit>()
        val logout = CompletableDeferred<Unit>()
        val server = FakeAccountServer().apply {
            deleteGate = answer
            logoutGate = logout
        }
        val vm = opened(server)

        // Two taps before anything has run, then one while the request waits for its answer.
        vm.delete(PASSWORD, "")
        vm.delete(PASSWORD, "")
        advanceUntilIdle()
        delete(vm)
        assertEquals(1, server.count("delete"))

        // The account is gone; a second request would be a 401 and show an error.
        answer.complete(Unit)
        advanceUntilIdle()
        assertTrue("usable again before the log out has finished", vm.state.isDeleting)
        delete(vm)
        logout.complete(Unit)
        advanceUntilIdle()
        delete(vm)

        assertEquals(listOf("status", "delete", "logout"), server.calls)
        assertDeletedAndSignedOut(vm, server)
    }

    // --- Two-factor ------------------------------------------------------------------------------

    @Test
    fun `TC7 with an authenticator app nothing is sent without a code, and then with it`() = test {
        val server = FakeAccountServer(authenticatorApp = true)
        val vm = opened(server)

        delete(vm, code = "")
        delete(vm, code = "  ")
        assertEquals(emptyList<Request>(), server.requests)
        assertStillSignedIn(vm, server)

        delete(vm, code = CODE)

        assertEquals(listOf(Request(PASSWORD, CODE, null)), server.requests)
        assertDeletedAndSignedOut(vm, server)
    }

    @Test
    fun `a wrong code shows the error, and the right one then deletes`() = test {
        val server = FakeAccountServer(authenticatorApp = true)
        val vm = opened(server)

        delete(vm, code = "000000")

        assertReason(ErrorReasonCode.AUTH_TWO_FACTOR_CODE_INVALID, vm)
        assertTrue("the code field must stay", vm.state.needsCode)
        assertStillSignedIn(vm, server)

        delete(vm, code = CODE)
        assertDeletedAndSignedOut(vm, server)
    }

    @Test
    fun `when the two-factor status cannot be read, nothing is deleted or signed out`() = test {
        // What the confirmation shows then is open; what must hold either way is this.
        listOf(FakeAccountServer.serverError(), FakeAccountServer.noConnection()).forEach { error ->
            val server = FakeAccountServer(authenticatorApp = true).apply { statusError = error }
            val vm = opened(server)
            assertFalse("still loading after $error", vm.state.isLoading)

            delete(vm)

            assertFalse("deleted without a code", server.deleted)
            assertStillSignedIn(vm, server)
        }
    }

    // --- Passkeys (issue #4377) ------------------------------------------------------------------

    private val context = mockk<Context>(relaxed = true)

    private fun passkeyOnly() = FakeAccountServer(passkeys = listOf(passkey))

    private fun TestScope.prove(vm: DeleteAccountViewModel, password: String = PASSWORD) {
        vm.deleteWithPasskey(context, password)
        advanceUntilIdle()
    }

    @Test
    fun `a passkey-only account deletes with a passkey, sending the assertion and no code`() =
        test {
            val server = passkeyOnly()
            val vm = opened(server)
            assertTrue(vm.state.needsCode)
            assertFalse(vm.state.authenticatorApp)
            assertTrue(vm.state.canProveWithPasskey)

            prove(vm)

            assertEquals(
                listOf(Request(PASSWORD, null, null, assertion = ASSERTION)),
                server.requests
            )
            assertEquals(listOf(OPTIONS), server.passkeyClient.requested)
            assertDeletedAndSignedOut(vm, server)
        }

    @Test
    fun `a passkey-only account deletes with a recovery code`() = test {
        val server = passkeyOnly()
        val vm = opened(server)

        delete(vm)
        assertEquals("sent without a proof", emptyList<Request>(), server.requests)

        delete(vm, code = CODE)

        assertEquals(listOf(Request(PASSWORD, CODE, null)), server.requests)
        assertDeletedAndSignedOut(vm, server)
    }

    @Test
    fun `a cancelled passkey prompt sends nothing and leaves the screen usable`() = test {
        val server = passkeyOnly().apply { passkeyClient.getResult = PasskeyResult.Cancelled }
        val vm = opened(server)

        prove(vm)

        assertEquals(emptyList<Request>(), server.requests)
        assertFalse(vm.state.proving)
        assertNull(vm.state.error)
        assertNull(vm.state.errorRes)
        assertStillSignedIn(vm, server)

        delete(vm, code = CODE)
        assertDeletedAndSignedOut(vm, server)
    }

    @Test
    fun `an account without a second factor is offered no passkey and sends none`() = test {
        val server = FakeAccountServer()
        val vm = opened(server)

        assertFalse(vm.state.needsCode)
        assertFalse(vm.state.canProveWithPasskey)
        prove(vm)
        assertEquals(emptyList<Request>(), server.requests)
    }

    @Test
    fun `an unavailable passkey gate hides the passkey but still asks for a recovery code`() =
        test {
            val server = passkeyOnly().apply { passkeysAvailable = false }
            val vm = opened(server)

            assertTrue(vm.state.needsCode)
            assertFalse(vm.state.canProveWithPasskey)
            prove(vm)
            assertEquals(emptyList<String>(), server.passkeyClient.requested)
        }

    @Test
    fun `a failed passkey list blocks deleting until Retry reads it`() = test {
        val server = passkeyOnly().apply { passkeyListError = FakeAccountServer.serverError() }
        val vm = opened(server)

        assertTrue(vm.state.statusFailed)
        delete(vm, code = CODE)
        assertEquals(emptyList<Request>(), server.requests)

        server.passkeyListError = null
        vm.loadStatus()
        advanceUntilIdle()

        assertFalse(vm.state.statusFailed)
        assertTrue(vm.state.needsCode)
        assertNull(vm.state.error)
    }

    @Test
    fun `a server too old to have passkeys asks only for the password`() = test {
        val server = FakeAccountServer().apply {
            passkeyListError = ApiError.Client(404, FakeAccountServer.RAW_SERVER_TEXT)
        }
        val vm = opened(server)

        assertFalse(vm.state.statusFailed)
        assertFalse(vm.state.needsCode)
        delete(vm)
        assertDeletedAndSignedOut(vm, server)
    }

    @Test
    fun `a passkey needs the password, a chosen admin and a finished status first`() = test {
        val server = FakeAccountServer(
            passkeys = listOf(passkey),
            soleAdminOver = listOf(robin, alex)
        )
        val vm = opened(server)

        prove(vm, password = "")
        assertEquals(emptyList<String>(), server.passkeyClient.requested)

        prove(vm)
        assertEquals(listOf(robin, alex), vm.state.candidates)
        assertFalse("no code was used up", vm.state.codeUsed)

        prove(vm)
        assertEquals("asked without a chosen admin", 1, server.passkeyClient.requested.size)

        vm.chooseNewAdmin(alex.id)
        prove(vm)

        assertEquals(
            Request(PASSWORD, null, alex.id, assertion = ASSERTION),
            server.requests.last()
        )
        assertDeletedAndSignedOut(vm, server)
    }

    @Test
    fun `a failed passkey prompt says why and sends nothing`() = test {
        listOf(
            PasskeyResult.NoMatchingPasskey to R.string.settings_passkeys_no_other_here,
            PasskeyResult.NotAssociated to R.string.settings_passkeys_not_associated,
            PasskeyResult.NoProvider to R.string.settings_passkeys_no_provider,
            PasskeyResult.AlreadyRegistered to R.string.settings_passkeys_invalid_proof,
            PasskeyResult.Failed("x") to R.string.settings_passkeys_invalid_proof
        ).forEach { (result, message) ->
            val server = passkeyOnly().apply { passkeyClient.getResult = result }
            val vm = opened(server)

            prove(vm)

            assertEquals("$result", message, vm.state.errorRes)
            assertEquals(emptyList<Request>(), server.requests)
            assertFalse(vm.state.proving)
        }
    }

    @Test
    fun `refused passkey options show the error, and another try can succeed`() = test {
        val server = passkeyOnly().apply { beginProofError = FakeAccountServer.noConnection() }
        val vm = opened(server)

        prove(vm)
        assertTrue(vm.state.error is ApiError.Network)
        assertEquals(emptyList<Request>(), server.requests)

        server.beginProofError = null
        prove(vm)
        assertDeletedAndSignedOut(vm, server)
    }

    @Test
    fun `taps while the passkey prompt is open do nothing, and a server switch drops it`() = test {
        val server = passkeyOnly()
        val vm = opened(server)

        vm.deleteWithPasskey(context, PASSWORD)
        vm.deleteWithPasskey(context, PASSWORD)
        assertTrue(vm.state.proving)
        vm.delete(PASSWORD, CODE)
        server.switchServer()
        advanceUntilIdle()

        assertEquals(emptyList<Request>(), server.requests)
        assertTrue(vm.state.accountChanged)
    }

    // --- Another admin is needed -----------------------------------------------------------------

    private fun soleAdmin(authenticatorApp: Boolean = false) =
        FakeAccountServer(authenticatorApp, soleAdminOver = listOf(robin, alex))

    @Test
    fun `TC5 the only admin chooses a new one, then the account is deleted as in TC4`() = test {
        val server = soleAdmin()
        val vm = opened(server)

        delete(vm)

        assertEquals(listOf(robin, alex), vm.state.candidates)
        assertNull("nobody may be chosen for the user", vm.state.newAdmin)
        assertNull("a question, not an error", vm.state.error)
        assertStillSignedIn(vm, server)

        delete(vm)
        assertEquals("sent without a choice", 1, server.requests.size)

        vm.chooseNewAdmin(alex.id)
        advanceUntilIdle()
        assertEquals(alex.id, vm.state.newAdmin)
        assertEquals("choosing alone sends nothing", 1, server.requests.size)

        delete(vm)

        assertEquals(
            listOf(Request(PASSWORD, null, null), Request(PASSWORD, null, alex.id)),
            server.requests
        )
        assertEquals(alex.id, server.promoted)
        assertDeletedAndSignedOut(vm, server)
    }

    @Test
    fun `the last choice counts`() = test {
        val server = soleAdmin()
        val vm = opened(server)
        delete(vm)

        vm.chooseNewAdmin(alex.id)
        vm.chooseNewAdmin(robin.id)
        delete(vm)

        assertEquals(robin.id, server.promoted)
    }

    @Test
    fun `a wrong password on the retry keeps the choice and stays signed in`() = test {
        val server = soleAdmin()
        val vm = opened(server)
        delete(vm)
        vm.chooseNewAdmin(alex.id)

        delete(vm, password = WRONG_PASSWORD)

        assertReason(ErrorReasonCode.ACCOUNT_CURRENT_PASSWORD_INCORRECT, vm)
        assertEquals(listOf(robin, alex), vm.state.candidates)
        assertEquals(alex.id, vm.state.newAdmin)
        assertNull("nobody was promoted", server.promoted)
        assertStillSignedIn(vm, server)

        delete(vm)
        assertEquals(alex.id, server.promoted)
        assertDeletedAndSignedOut(vm, server)
    }

    @Test
    fun `when the chosen user is gone, somebody else has to be chosen`() = test {
        val server = soleAdmin()
        val vm = opened(server)
        delete(vm)
        vm.chooseNewAdmin(alex.id)
        server.soleAdminOver = listOf(robin)

        delete(vm)

        assertEquals(listOf(robin), vm.state.candidates)
        assertNull("still set to a user who no longer exists", vm.state.newAdmin)
        assertStillSignedIn(vm, server)

        delete(vm)
        assertEquals("sent without a choice", 2, server.requests.size)

        vm.chooseNewAdmin(robin.id)
        delete(vm)
        assertEquals(robin.id, server.promoted)
        assertDeletedAndSignedOut(vm, server)
    }

    @Test
    fun `TC7 the retry with an authenticator app sends the code given with it`() = test {
        // The first code is used up by the answer that asks for a new admin.
        val server = soleAdmin(authenticatorApp = true)
        val vm = opened(server)
        delete(vm, code = CODE)
        assertEquals(listOf(robin, alex), vm.state.candidates)
        assertTrue(vm.state.needsCode)
        vm.chooseNewAdmin(alex.id)

        delete(vm, code = CODE)
        assertReason(ErrorReasonCode.AUTH_TWO_FACTOR_CODE_INVALID, vm)
        assertStillSignedIn(vm, server)

        delete(vm, code = NEXT_CODE)

        assertEquals(Request(PASSWORD, NEXT_CODE, alex.id), server.requests.last())
        assertDeletedAndSignedOut(vm, server)
    }

    // --- Failures --------------------------------------------------------------------------------

    private fun assertReason(expected: String, vm: DeleteAccountViewModel) {
        val error = vm.state.error
        assertEquals("was $error", expected, (error as? ApiError.Client)?.reason?.code)
    }

    @Test
    fun `TC6 a wrong password shows the error and stays signed in, and can be corrected`() = test {
        val server = FakeAccountServer()
        val vm = opened(server)

        delete(vm, password = WRONG_PASSWORD)

        assertEquals(1, server.requests.size)
        assertReason(ErrorReasonCode.ACCOUNT_CURRENT_PASSWORD_INCORRECT, vm)
        assertStillSignedIn(vm, server)

        delete(vm)
        assertDeletedAndSignedOut(vm, server)
    }

    @Test
    fun `TC8 demo mode shows the server's reason and stays signed in`() = test {
        val server = FakeAccountServer().apply { demoMode = true }
        val vm = opened(server)

        delete(vm)

        assertReason(ErrorReasonCode.ACCOUNT_DELETION_DISABLED_DEMO, vm)
        assertStillSignedIn(vm, server)
    }

    /**
     * Whatever goes wrong, the app must not log out: that wipes the phone, unsynced calls and
     * messages included. A 401 is no exception. SessionExpiryWiring ends that session itself, and
     * keeps what is unsynced.
     */
    @Test
    fun `TC9 every failure shows the error, clears nothing and can be tried again`() = test {
        listOf(
            FakeAccountServer.noConnection(),
            FakeAccountServer.timeout(),
            FakeAccountServer.serverError(),
            FakeAccountServer.expired(),
            FakeAccountServer.locked(),
            FakeAccountServer.conflict(),
            ApiError.Parse("odd")
        ).forEach { failure ->
            val server = soleAdmin().apply { deleteError = failure }
            val vm = opened(server)

            delete(vm)

            assertEquals("sent once for $failure", 1, server.requests.size)
            assertSame(failure, vm.state.error)
            assertEquals("no choice on $failure", emptyList<Any>(), vm.state.candidates)
            assertStillSignedIn(vm, server)

            server.deleteError = null
            delete(vm)
            assertNull("the old error stays", vm.state.error)
            assertEquals(listOf(robin, alex), vm.state.candidates)

            // The same after a new admin was chosen.
            vm.chooseNewAdmin(alex.id)
            server.deleteError = failure
            delete(vm)
            assertSame(failure, vm.state.error)
            assertEquals("the choice on $failure", alex.id, vm.state.newAdmin)
            assertStillSignedIn(vm, server)

            server.deleteError = null
            delete(vm)
            assertDeletedAndSignedOut(vm, server)
        }
    }

    @Test
    fun `an error goes away while the next attempt runs`() = test {
        val server = FakeAccountServer()
        val vm = opened(server)
        delete(vm, password = WRONG_PASSWORD)
        assertNotNull(vm.state.error)
        server.deleteGate = CompletableDeferred()

        delete(vm)

        assertTrue(vm.state.isDeleting)
        assertNull(vm.state.error)
    }

    @Test
    fun `an answer lost after the account was deleted is not reported as a deletion`() = test {
        // The app cannot tell this from a request that never arrived (TC9).
        val server = FakeAccountServer().apply { loseAnswer = true }
        val vm = opened(server)

        delete(vm)

        assertTrue(server.deleted)
        assertTrue("was ${vm.state.error}", vm.state.error is ApiError.Timeout)
        assertStillSignedIn(vm, server)

        // Trying again gets a 401, which SessionExpiryWiring turns into the login screen.
        delete(vm)
        assertEquals(401, (vm.state.error as? ApiError.Client)?.code)
        assertStillSignedIn(vm, server)
    }

    // --- Secrets ---------------------------------------------------------------------------------

    @Test
    fun `the password and the code are never part of the state`() = test {
        val server = soleAdmin(authenticatorApp = true)
        val vm = opened(server)
        val states = mutableListOf<String>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            vm.uiState.collect { states += it.toString() }
        }

        delete(vm, password = WRONG_PASSWORD, code = CODE)
        delete(vm, code = CODE)
        vm.chooseNewAdmin(alex.id)
        delete(vm, code = NEXT_CODE)

        assertDeletedAndSignedOut(vm, server)
        assertTrue("the states print their content", states.any { "alex" in it })
        listOf(PASSWORD, WRONG_PASSWORD, CODE, NEXT_CODE).forEach { secret ->
            assertTrue("$secret is in $states", states.none { secret in it })
        }
    }

    // --- Leaving while the request is in flight --------------------------------------------------

    /** What the activity being destroyed does to the view model: its scope is cancelled. */
    private fun clear(vm: DeleteAccountViewModel) {
        ViewModelStore().apply { put("delete-account", vm) }.clear()
    }

    @Test
    fun `clearing the view model during the request still deletes and logs out`() = test {
        val gate = CompletableDeferred<Unit>()
        val server = FakeAccountServer().apply { deleteGate = gate }
        val vm = opened(server)
        delete(vm)

        clear(vm)
        advanceUntilIdle()
        gate.complete(Unit)
        advanceUntilIdle()

        assertTrue("not deleted", server.deleted)
        assertEquals("the deleted account's data stayed", 1, server.count("logout"))
    }

    @Test
    fun `clearing the view model during the log out lets it finish`() = test {
        val gate = CompletableDeferred<Unit>()
        val server = FakeAccountServer().apply { logoutGate = gate }
        val vm = opened(server)
        delete(vm)

        clear(vm)
        advanceUntilIdle()
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(SettingsEvent.LoggedOut, vm.events.value)
    }

    // --- A code that may be used up --------------------------------------------------------------

    @Test
    fun `an answer that leaves the code possibly used asks for it to be cleared`() = test {
        // The server uses the code up before it deletes, and a lost answer says nothing.
        listOf(
            FakeAccountServer.serverError(),
            FakeAccountServer.timeout(),
            FakeAccountServer.noConnection()
        ).forEach { failure ->
            val server = FakeAccountServer(authenticatorApp = true).apply { deleteError = failure }
            val vm = opened(server)

            delete(vm, code = CODE)

            assertEquals("$failure", 1, vm.state.codeResetKey)
            assertFalse("only the 409 is known to use it up", vm.state.codeUsed)
        }
    }

    @Test
    fun `a refusal before the code is used keeps it`() = test {
        listOf(
            FakeAccountServer.wrongPassword(),
            FakeAccountServer.wrongCode(),
            FakeAccountServer.locked(),
            FakeAccountServer.demo()
        ).forEach { failure ->
            val server = FakeAccountServer(authenticatorApp = true).apply { deleteError = failure }
            val vm = opened(server)

            delete(vm, code = CODE)

            assertEquals("$failure", 0, vm.state.codeResetKey)
        }
    }

    @Test
    fun `the 409 says the code was used, only when a code was asked for`() = test {
        listOf(true, false).forEach { authenticatorApp ->
            val server = FakeAccountServer(authenticatorApp, soleAdminOver = listOf(robin, alex))
            val vm = opened(server)

            delete(vm, code = CODE)

            assertEquals(authenticatorApp, vm.state.codeUsed)
        }
    }

    // --- Another server profile ------------------------------------------------------------------

    @Test
    fun `after a switch nothing of the previous account is kept and nothing can be sent`() = test {
        val server = FakeAccountServer(authenticatorApp = true, soleAdminOver = listOf(robin, alex))
        val vm = opened(server)
        delete(vm, code = CODE)
        vm.chooseNewAdmin(alex.id)

        server.switchServer()
        advanceUntilIdle()

        assertTrue(vm.state.accountChanged)
        assertEquals(emptyList<UserDirectoryEntry>(), vm.state.candidates)
        assertNull(vm.state.newAdmin)
        assertFalse(vm.state.needsCode)
        assertFalse(vm.state.codeUsed)

        delete(vm, code = NEXT_CODE)
        vm.loadStatus()
        advanceUntilIdle()

        assertEquals("sent after the switch", 1, server.requests.size)
        assertEquals("read after the switch", 1, server.count("status"))
    }

    @Test
    fun `a deletion that succeeds after a switch does not log the other server out`() = test {
        val gate = CompletableDeferred<Unit>()
        val server = FakeAccountServer().apply { deleteGate = gate }
        val vm = opened(server)
        delete(vm)

        server.switchServer()
        gate.complete(Unit)
        advanceUntilIdle()

        assertTrue(server.deleted)
        assertStillSignedIn(vm, server)
    }

    @Test
    fun `candidates answered after a switch are not shown`() = test {
        val gate = CompletableDeferred<Unit>()
        val server = FakeAccountServer(soleAdminOver = listOf(robin, alex))
            .apply { deleteGate = gate }
        val vm = opened(server)
        delete(vm)

        server.switchServer()
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(emptyList<UserDirectoryEntry>(), vm.state.candidates)
        assertNull(vm.state.error)
    }

    @Test
    fun `a two-factor status answered after a switch is not shown`() = test {
        val gate = CompletableDeferred<Unit>()
        val server = FakeAccountServer(authenticatorApp = true).apply { statusGate = gate }
        val vm = opened(server)

        server.switchServer()
        gate.complete(Unit)
        advanceUntilIdle()

        assertFalse(vm.state.needsCode)
        assertTrue(vm.state.accountChanged)
    }

    @Test
    fun `renaming the active server profile changes nothing`() = test {
        val server = FakeAccountServer()
        val vm = opened(server)

        server.activeProfile.value = server.profile("profile-a", label = "Home")
        advanceUntilIdle()

        assertFalse(vm.state.accountChanged)
        delete(vm)
        assertDeletedAndSignedOut(vm, server)
    }

    // --- Password-less accounts (issues #4028/#4051) --------------------------------------------

    private fun TestScope.passwordlessOpened(server: FakeAccountServer): DeleteAccountViewModel =
        opened(server)

    @Test
    fun `a password-less account is detected and offers no password deletion`() = test {
        val server = FakeAccountServer(passwordless = true, providerName = "Pocket ID")
        val vm = passwordlessOpened(server)

        assertTrue(vm.state.passwordless)
        assertEquals("Pocket ID", vm.state.providerName)
        assertFalse(vm.state.reauthConfirmed)
        assertEquals(listOf("status"), server.calls)

        delete(vm, password = "")

        assertEquals(emptyList<Request>(), server.requests)
        assertStillSignedIn(vm, server)
    }

    @Test
    fun `provider sign-in starts a fresh reauth and exposes only the URL once`() = test {
        val server = FakeAccountServer(passwordless = true)
        val vm = passwordlessOpened(server)

        vm.startReauth()
        advanceUntilIdle()

        assertEquals(1, server.reauth.startCount)
        assertTrue(vm.state.reauthAwaiting)
        assertEquals(FakeOidcReauthRepository.AUTHORIZATION_URL, vm.state.reauthUrl)

        // A second tap while the browser round trip is pending starts nothing.
        vm.startReauth()
        advanceUntilIdle()
        assertEquals(1, server.reauth.startCount)

        vm.onReauthUrlShown()
        assertNull(vm.state.reauthUrl)
    }

    @Test
    fun `a failed reauth start shows the error and can be tried again`() = test {
        val server = FakeAccountServer(passwordless = true)
        val vm = passwordlessOpened(server)
        server.reauth.startResult = Result.failure(FakeAccountServer.noConnection())

        vm.startReauth()
        advanceUntilIdle()

        assertTrue(vm.state.error is ApiError.Network)
        assertNull(vm.state.reauthUrl)
        assertFalse(vm.state.reauthAwaiting)

        server.reauth.startResult = Result.success(FakeOidcReauthRepository.AUTHORIZATION_URL)
        vm.startReauth()
        advanceUntilIdle()
        assertNull(vm.state.error)
        assertEquals(FakeOidcReauthRepository.AUTHORIZATION_URL, vm.state.reauthUrl)
    }

    @Test
    fun `a confirmed reauth sends the proof and verifier with no password`() = test {
        val server = FakeAccountServer(passwordless = true)
        val vm = passwordlessOpened(server)
        delete(vm, password = "")
        assertEquals("without a proof nothing is sent", emptyList<Request>(), server.requests)

        server.reauth.confirm()
        advanceUntilIdle()
        assertTrue(vm.state.reauthConfirmed)
        assertFalse(vm.state.reauthAwaiting)

        delete(vm, password = "typed-but-ignored")

        assertEquals(
            listOf(
                Request(
                    password = null,
                    code = null,
                    promoteUserId = null,
                    proof = FakeOidcReauthRepository.PROOF,
                    verifier = FakeOidcReauthRepository.VERIFIER
                )
            ),
            server.requests
        )
        assertDeletedAndSignedOut(vm, server)
        assertTrue("proof cleared locally", server.reauth.clearedProfiles.contains("profile-a"))
    }

    @Test
    fun `a stored proof from before a process death is restored on open`() = test {
        val server = FakeAccountServer(passwordless = true)
        server.reauth.confirm()

        val vm = passwordlessOpened(server)

        assertTrue(vm.state.reauthConfirmed)
        delete(vm, password = "")
        assertDeletedAndSignedOut(vm, server)
    }

    @Test
    fun `a failed provider return asks to sign in again and sends nothing`() = test {
        val server = FakeAccountServer(passwordless = true)
        val vm = passwordlessOpened(server)

        server.reauth.fail()
        advanceUntilIdle()

        assertFalse(vm.state.reauthConfirmed)
        assertEquals(ReauthNotice.Failed, vm.state.reauthNotice)
        delete(vm, password = "")
        assertEquals(emptyList<Request>(), server.requests)

        vm.startReauth()
        advanceUntilIdle()
        assertNull("the new attempt clears the old message", vm.state.reauthNotice)
    }

    @Test
    fun `a 400 oidc_reauth_proof drops the proof and asks to sign in again`() = test {
        val server = FakeAccountServer(passwordless = true).apply {
            reauthCode = "changed-on-server"
        }
        val vm = passwordlessOpened(server)
        server.reauth.confirm()
        advanceUntilIdle()

        delete(vm, password = "")

        assertEquals(1, server.reauth.invalidateCount)
        assertFalse(vm.state.reauthConfirmed)
        assertEquals(ReauthNotice.Expired, vm.state.reauthNotice)
        assertNull(vm.state.error)
        assertStillSignedIn(vm, server)

        // Without a fresh proof the next tap sends nothing.
        delete(vm, password = "")
        assertEquals(1, server.requests.size)

        server.reauth.confirm(proof = "changed-on-server")
        advanceUntilIdle()
        delete(vm, password = "")
        assertDeletedAndSignedOut(vm, server)
    }

    @Test
    fun `a password-less account still needs TOTP and a promoted admin, keeping the proof`() =
        test {
            val server = FakeAccountServer(
                authenticatorApp = true,
                soleAdminOver = listOf(robin, alex),
                passwordless = true
            )
            val vm = passwordlessOpened(server)
            server.reauth.confirm()
            advanceUntilIdle()

            vm.delete("", CODE)
            advanceUntilIdle()
            assertEquals(listOf(robin, alex), vm.state.candidates)
            assertEquals("the 409 keeps the proof for the retry", 1, server.requests.size)
            assertTrue(vm.state.reauthConfirmed)

            vm.chooseNewAdmin(alex.id)
            advanceUntilIdle()
            vm.delete("", "000000")
            advanceUntilIdle()
            assertReason(ErrorReasonCode.AUTH_TWO_FACTOR_CODE_INVALID, vm)
            assertTrue("a wrong code must not spend the proof", vm.state.reauthConfirmed)

            vm.delete("", NEXT_CODE)
            advanceUntilIdle()

            assertEquals(
                Request(
                    password = null,
                    code = NEXT_CODE,
                    promoteUserId = alex.id,
                    proof = FakeOidcReauthRepository.PROOF,
                    verifier = FakeOidcReauthRepository.VERIFIER
                ),
                server.requests.last()
            )
            assertDeletedAndSignedOut(vm, server)
        }

    @Test
    fun `an older server without has_password keeps the password flow`() = test {
        val server = FakeAccountServer().apply {
            currentUser = com.mycorrhizal.crm.model.network.UserProfile(
                id = 7,
                hasPassword = null
            )
        }
        val vm = opened(server)

        assertFalse(vm.state.passwordless)
        delete(vm)
        assertDeletedAndSignedOut(vm, server)
    }

    @Test
    fun `a failed profile read keeps the password flow`() = test {
        val server = FakeAccountServer().apply {
            currentUserError = FakeAccountServer.noConnection()
        }
        val vm = opened(server)

        assertFalse("still loading", vm.state.isLoading)
        assertFalse(vm.state.passwordless)
        assertFalse(vm.state.statusFailed)
        delete(vm)
        assertDeletedAndSignedOut(vm, server)
    }

    @Test
    fun `a missing or failed provider name falls back to SSO`() = test {
        listOf(
            FakeAccountServer(passwordless = true, providerName = "  "),
            FakeAccountServer(passwordless = true).apply {
                authConfigError = FakeAccountServer.noConnection()
            }
        ).forEach { server ->
            val vm = passwordlessOpened(server)
            assertEquals("SSO", vm.state.providerName)
        }
    }

    @Test
    fun `the proof, verifier and password never enter the state`() = test {
        val server = FakeAccountServer(passwordless = true)
        val vm = passwordlessOpened(server)
        val states = mutableListOf<String>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            vm.uiState.collect { states += it.toString() }
        }

        vm.startReauth()
        advanceUntilIdle()
        vm.onReauthUrlShown()
        server.reauth.confirm()
        advanceUntilIdle()
        delete(vm, password = PASSWORD)

        assertDeletedAndSignedOut(vm, server)
        assertTrue("states print their content", states.any { "Pocket" in it || "reauth" in it })
        listOf(
            PASSWORD,
            FakeOidcReauthRepository.PROOF,
            FakeOidcReauthRepository.VERIFIER
        ).forEach { secret ->
            assertTrue("$secret is in $states", states.none { secret in it })
        }
    }

    @Test
    fun `a switch while starting the reauth drops the returned URL and clears the old profile`() =
        test {
            val server = FakeAccountServer(passwordless = true)
            val vm = passwordlessOpened(server)
            val gate = CompletableDeferred<Unit>().also { server.reauth.startGate = it }

            vm.startReauth()
            advanceUntilIdle()
            server.switchServer()
            advanceUntilIdle()
            gate.complete(Unit)
            advanceUntilIdle()

            assertTrue(vm.state.accountChanged)
            assertNull(vm.state.reauthUrl)
            assertEquals(
                "cleared on the switch and again when the start returned",
                2,
                server.reauth.clearedProfiles.count { it == "profile-a" }
            )
        }

    @Test
    fun `a server switch clears the old profile's reauth and sends nothing`() = test {
        val server = FakeAccountServer(passwordless = true)
        val vm = passwordlessOpened(server)
        server.reauth.confirm()
        advanceUntilIdle()

        server.switchServer()
        advanceUntilIdle()

        assertTrue(vm.state.accountChanged)
        assertFalse(vm.state.reauthConfirmed)
        assertTrue(server.reauth.clearedProfiles.contains("profile-a"))
        delete(vm, password = "")
        assertEquals(emptyList<Request>(), server.requests)
    }
}
