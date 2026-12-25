package com.mycorrhizal.crm.feature.settings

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

/**
 * Issue #3895: Settings > Account, the account password on CardDAV/CalDAV. TC numbers are the
 * ticket's. `checked` is what the switch shows.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DavPasswordViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private fun test(body: suspend TestScope.() -> Unit) =
        runTest(mainDispatcherRule.testDispatcher) { body() }

    /** A view model whose first load has finished. */
    private fun TestScope.loaded(server: FakeDavPasswordServer): DavPasswordViewModel =
        server.viewModel().also { advanceUntilIdle() }

    private fun TestScope.switch(vm: DavPasswordViewModel, on: Boolean) {
        vm.setAllowed(on)
        advanceUntilIdle()
    }

    private val DavPasswordViewModel.state get() = uiState.value

    // --- Current value ---------------------------------------------------------------------------

    @Test
    fun `opening the screen reads the current policy and is loading until it arrives`() = test {
        val gate = CompletableDeferred<Unit>()
        val vm = loaded(FakeDavPasswordServer(allowed = true).apply { loadGate = gate })

        assertTrue(vm.state.isLoading)

        gate.complete(Unit)
        advanceUntilIdle()

        assertFalse(vm.state.isLoading)
        assertTrue(vm.state.checked)
        assertFalse(vm.state.hasSecondFactor)
        assertNull(vm.state.error)
        assertNull("nothing was saved yet", vm.state.messageRes)
    }

    @Test
    fun `an account that never allowed it starts off`() = test {
        val vm = loaded(FakeDavPasswordServer(allowed = false))

        assertFalse(vm.state.isLoading)
        assertFalse(vm.state.checked)
        assertFalse(vm.state.hasSecondFactor)
    }

    // --- Saving ----------------------------------------------------------------------------------

    @Test
    fun `TC3 switching on saves it, shows on and reports success`() = test {
        val server = FakeDavPasswordServer(allowed = false)
        val vm = loaded(server)

        switch(vm, on = true)

        assertEquals(listOf(true), server.updates)
        assertTrue(vm.state.checked)
        assertFalse(vm.state.isSaving)
        assertEquals(R.string.settings_dav_password_success, vm.state.messageRes)
        assertNull(vm.state.error)
    }

    @Test
    fun `TC4 switching off saves it and shows off`() = test {
        val server = FakeDavPasswordServer(allowed = true)
        val vm = loaded(server)

        switch(vm, on = false)

        assertEquals(listOf(false), server.updates)
        assertFalse(vm.state.checked)
        assertFalse(vm.state.isSaving)
        assertEquals(R.string.settings_dav_password_success, vm.state.messageRes)
        assertNull(vm.state.error)
    }

    @Test
    fun `the switch shows the value the server answers, not the one requested`() = test {
        val server = FakeDavPasswordServer(allowed = false).apply { storedInstead = false }
        val vm = loaded(server)

        switch(vm, on = true)

        assertEquals(listOf(true), server.updates)
        assertFalse(vm.state.checked)
    }

    @Test
    fun `a second tap while a save is in flight sends nothing`() = test {
        val gate = CompletableDeferred<Unit>()
        val server = FakeDavPasswordServer(allowed = false).apply { updateGate = gate }
        val vm = loaded(server)

        // Two taps before anything has run, then one while the request waits for its answer.
        vm.setAllowed(true)
        vm.setAllowed(true)
        advanceUntilIdle()
        assertTrue(vm.state.isSaving)
        switch(vm, on = false)
        assertEquals(listOf(true), server.updates)

        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf(true), server.updates)
        assertTrue(vm.state.checked)
        assertFalse(vm.state.isSaving)
    }

    // --- Failures --------------------------------------------------------------------------------

    @Test
    fun `TC7 a failed switch on returns to off with the error`() = test {
        val failure = FakeDavPasswordServer.serverError()
        val vm = loaded(FakeDavPasswordServer(allowed = false).apply { updateError = failure })

        switch(vm, on = true)

        assertFalse(vm.state.checked)
        assertSame(failure, vm.state.error)
        assertNull(vm.state.messageRes)
        assertFalse(vm.state.isSaving)
    }

    @Test
    fun `TC7 a failed switch off stays on, because the server still accepts the password`() = test {
        val failure = FakeDavPasswordServer.noConnection()
        val vm = loaded(FakeDavPasswordServer(allowed = true).apply { updateError = failure })

        switch(vm, on = false)

        assertTrue(vm.state.checked)
        assertSame(failure, vm.state.error)
        assertNull(vm.state.messageRes)
    }

    @Test
    fun `success and error never show together`() = test {
        val server = FakeDavPasswordServer(allowed = false)
        val vm = loaded(server)
        switch(vm, on = true)

        server.updateError = FakeDavPasswordServer.serverError()
        switch(vm, on = false)
        assertSame(server.updateError, vm.state.error)
        assertNull(vm.state.messageRes)

        server.updateError = null
        switch(vm, on = false)
        assertNull(vm.state.error)
        assertEquals(R.string.settings_dav_password_success, vm.state.messageRes)
        assertFalse(vm.state.checked)
    }

    @Test
    fun `the server's refusal for a second factor added elsewhere keeps the switch off`() = test {
        val server = FakeDavPasswordServer(allowed = false)
        val vm = loaded(server)
        server.passkeys = 1

        switch(vm, on = true)

        assertFalse(vm.state.checked)
        assertNull(vm.state.messageRes)
        assertEquals(FakeDavPasswordServer.RAW_SERVER_TEXT, vm.state.error?.message)
        // The refusal means the factors on screen are stale, so they are read again.
        assertTrue(vm.state.hasSecondFactor)
        assertFalse(vm.state.canToggle)
    }

    // --- Saves whose response is lost ------------------------------------------------------------

    @Test
    fun `a save stored by the server but with a lost response shows the stored value`() = test {
        val server = FakeDavPasswordServer(allowed = false)
        val vm = loaded(server)
        val failure = FakeDavPasswordServer.noConnection()
        server.lostResponse = failure

        switch(vm, on = true)

        assertTrue(vm.state.checked)
        assertSame(failure, vm.state.error)
        assertNull(vm.state.messageRes)
        assertFalse(vm.state.isSaving)
        assertTrue(vm.state.canToggle)
    }

    @Test
    fun `a lost response that cannot be checked locks the switch until a read succeeds`() = test {
        val server = FakeDavPasswordServer(allowed = false)
        val vm = loaded(server)
        val failure = FakeDavPasswordServer.noConnection()
        server.lostResponse = failure
        server.failLoads(FakeDavPasswordServer.serverError())

        switch(vm, on = true)

        assertFalse(vm.state.hasLoaded)
        assertFalse(vm.state.canToggle)
        assertFalse(vm.state.isLoading)
        assertFalse(vm.state.isSaving)
        assertSame("the save's error stays, not the read's", failure, vm.state.error)

        server.profileError = null
        server.twoFactorError = null
        server.passkeyError = null
        vm.load()
        advanceUntilIdle()

        assertTrue(vm.state.checked)
        assertTrue(vm.state.canToggle)
        assertNull(vm.state.error)
    }

    // --- Resuming while a save is in flight ------------------------------------------------------

    @Test
    fun `a reload asked for during a save cannot overwrite the saved value`() = test {
        val update = CompletableDeferred<Unit>()
        val read = CompletableDeferred<Unit>()
        val server = FakeDavPasswordServer(allowed = false).apply { updateGate = update }
        val vm = loaded(server)

        vm.setAllowed(true)
        advanceUntilIdle()
        server.twoFactorGate = read
        vm.load()
        advanceUntilIdle()
        update.complete(Unit)
        advanceUntilIdle()
        read.complete(Unit)
        advanceUntilIdle()

        assertTrue(vm.state.checked)
        assertEquals(R.string.settings_dav_password_success, vm.state.messageRes)
        assertTrue(vm.state.canToggle)
    }

    @Test
    fun `a reload asked for during a save does not erase the save's error`() = test {
        val update = CompletableDeferred<Unit>()
        val read = CompletableDeferred<Unit>()
        val failure = FakeDavPasswordServer.serverError()
        val server = FakeDavPasswordServer(allowed = false).apply {
            updateGate = update
            updateError = failure
        }
        val vm = loaded(server)

        vm.setAllowed(true)
        advanceUntilIdle()
        server.twoFactorGate = read
        vm.load()
        advanceUntilIdle()
        update.complete(Unit)
        advanceUntilIdle()
        read.complete(Unit)
        advanceUntilIdle()

        assertSame(failure, vm.state.error)
        assertFalse(vm.state.checked)
    }

    @Test
    fun `a reload asked for during a save runs after it and keeps the save's success`() = test {
        val update = CompletableDeferred<Unit>()
        val server = FakeDavPasswordServer(allowed = true).apply { updateGate = update }
        val vm = loaded(server)

        vm.setAllowed(false)
        advanceUntilIdle()
        server.passkeys = 1
        vm.load()
        advanceUntilIdle()
        assertFalse("nothing is read before the save answers", vm.state.hasSecondFactor)
        update.complete(Unit)
        advanceUntilIdle()

        assertTrue(vm.state.hasSecondFactor)
        assertFalse(vm.state.checked)
        assertEquals(R.string.settings_dav_password_success, vm.state.messageRes)
        assertNull(vm.state.error)
    }

    @Test
    fun `a deferred reload that fails after a saved change locks the switch and says why`() = test {
        val update = CompletableDeferred<Unit>()
        val server = FakeDavPasswordServer(allowed = false).apply { updateGate = update }
        val vm = loaded(server)

        vm.setAllowed(true)
        advanceUntilIdle()
        val readFailure = FakeDavPasswordServer.noConnection()
        server.failLoads(readFailure)
        vm.load()
        update.complete(Unit)
        advanceUntilIdle()

        assertTrue(vm.state.checked)
        assertEquals(R.string.settings_dav_password_success, vm.state.messageRes)
        assertSame(readFailure, vm.state.error)
        assertFalse(vm.state.canToggle)
    }

    // --- Second factor ---------------------------------------------------------------------------
    // The stored policy is on in these, so "off" is the second factor's doing.

    private fun TestScope.assertLocked(server: FakeDavPasswordServer) {
        val vm = loaded(server)

        assertTrue(vm.state.hasSecondFactor)
        assertFalse(vm.state.checked)
        assertNull(vm.state.error)
        assertFalse(vm.state.isLoading)
    }

    @Test
    fun `TC5 an authenticator app is a second factor and shows the switch off`() = test {
        assertLocked(FakeDavPasswordServer(allowed = true, authenticatorApp = true))
    }

    @Test
    fun `TC6 a passkey alone is a second factor and shows the switch off`() = test {
        assertLocked(FakeDavPasswordServer(allowed = true, passkeys = 1))
    }

    @Test
    fun `a passkey and an authenticator app together show the switch off`() = test {
        assertLocked(FakeDavPasswordServer(allowed = true, authenticatorApp = true, passkeys = 2))
    }

    @Test
    fun `a reload follows a second factor being added and removed`() = test {
        val server = FakeDavPasswordServer(allowed = false)
        val vm = loaded(server)
        assertFalse(vm.state.hasSecondFactor)

        server.authenticatorApp = true
        vm.load()
        advanceUntilIdle()
        assertTrue(vm.state.hasSecondFactor)

        server.authenticatorApp = false
        vm.load()
        advanceUntilIdle()
        assertFalse(vm.state.hasSecondFactor)
    }

    // --- Failed loads ----------------------------------------------------------------------------

    /** A failed read is an error, never a silent "off" or "no second factor"; a reload recovers. */
    private fun assertLoadFailure(fault: FakeDavPasswordServer.() -> Unit) = test {
        val server = FakeDavPasswordServer(allowed = true).apply(fault)
        val vm = loaded(server)

        assertTrue("no error", vm.state.error != null)
        assertFalse(vm.state.isLoading)
        assertNull(vm.state.messageRes)

        server.profileError = null
        server.twoFactorError = null
        server.passkeyError = null
        vm.load()
        advanceUntilIdle()

        assertNull(vm.state.error)
        assertTrue(vm.state.checked)
    }

    @Test
    fun `a policy that cannot be read is an error`() =
        assertLoadFailure { profileError = FakeDavPasswordServer.serverError() }

    @Test
    fun `a two-factor status that cannot be read is an error`() =
        assertLoadFailure { twoFactorError = FakeDavPasswordServer.serverError() }

    @Test
    fun `a passkey list that cannot be read is an error`() =
        assertLoadFailure { passkeyError = FakeDavPasswordServer.serverError() }

    @Test
    fun `opening the screen offline is an error`() =
        assertLoadFailure { failLoads(FakeDavPasswordServer.noConnection()) }

    @Test
    fun `a failed reload does not forget a known second factor`() = test {
        val server = FakeDavPasswordServer(allowed = true, authenticatorApp = true)
        val vm = loaded(server)

        server.failLoads(FakeDavPasswordServer.noConnection())
        vm.load()
        advanceUntilIdle()

        assertTrue(vm.state.hasSecondFactor)
        assertFalse(vm.state.checked)
    }

    // --- API-token sign-ins ----------------------------------------------------------------------

    @Test
    fun `an API-token sign-in hides the row without an error`() = test {
        // The access token works for the profile, but the credential routes refuse it with a 403
        // reason code; a setting the user cannot change should not fail every time Account opens.
        val server = FakeDavPasswordServer(allowed = true).apply {
            twoFactorError = FakeDavPasswordServer.interactiveSessionRequired()
            passkeyError = FakeDavPasswordServer.interactiveSessionRequired()
        }

        val vm = loaded(server)

        assertFalse(vm.state.isAvailable)
        assertNull(vm.state.error)
        assertNull(vm.state.messageRes)
        assertFalse(vm.state.isLoading)
    }

    @Test
    fun `an API-token refusal while saving hides the row without an error`() = test {
        val server = FakeDavPasswordServer(allowed = false)
        val vm = loaded(server)
        server.updateError = FakeDavPasswordServer.interactiveSessionRequired()

        switch(vm, on = true)

        assertEquals(listOf(true), server.updates)
        assertFalse(vm.state.isAvailable)
        assertFalse(vm.state.checked)
        assertFalse(vm.state.isSaving)
        assertNull(vm.state.error)
        assertNull(vm.state.messageRes)
    }

    // --- Server switch (issue #4031) -------------------------------------------------------------

    @Test
    fun `a switch reads the new server's policy`() = test {
        val server = FakeDavPasswordServer(allowed = true)
        val vm = loaded(server)

        server.allowed = false
        server.switchTo("b")
        advanceUntilIdle()

        assertFalse(vm.state.checked)
        assertTrue(vm.state.hasLoaded)
    }

    @Test
    fun `a read answered after a switch is not shown`() = test {
        val gate = CompletableDeferred<Unit>()
        val server = FakeDavPasswordServer(allowed = true).apply { loadGate = gate }
        val vm = loaded(server)

        server.loadGate = null
        server.allowed = false
        server.switchTo("b")
        advanceUntilIdle()
        gate.complete(Unit)
        advanceUntilIdle()

        assertFalse("shows the previous server's value", vm.state.checked)
        assertFalse(vm.state.isLoading)
        assertTrue(vm.state.hasLoaded)
    }

    @Test
    fun `a read that fails after a switch shows no error`() = test {
        val gate = CompletableDeferred<Unit>()
        val server = FakeDavPasswordServer().apply {
            loadGate = gate
            profileError = FakeDavPasswordServer.serverError()
        }
        val vm = loaded(server)

        server.loadGate = null
        server.profileError = null
        server.switchTo("b")
        advanceUntilIdle()
        gate.complete(Unit)
        advanceUntilIdle()

        assertNull(vm.state.error)
        assertTrue(vm.state.hasLoaded)
    }

    @Test
    fun `a save answered after a switch is not shown`() = test {
        val gate = CompletableDeferred<Unit>()
        val server = FakeDavPasswordServer(allowed = false).apply { updateGate = gate }
        val vm = loaded(server)
        switch(vm, on = true)

        server.switchTo("b")
        advanceUntilIdle()
        // The switch leaves the held save behind; the fake's stored value is read by the new server.
        assertFalse(vm.state.isSaving)
        assertTrue(vm.canToggleNow())
        gate.complete(Unit)
        advanceUntilIdle()

        assertFalse(vm.state.checked)
        assertNull(vm.state.messageRes)
        assertNull(vm.state.error)
    }

    @Test
    fun `a failed save answered after a switch is not shown and reads nothing again`() = test {
        val gate = CompletableDeferred<Unit>()
        val server = FakeDavPasswordServer(allowed = false).apply {
            updateGate = gate
            updateError = FakeDavPasswordServer.serverError()
        }
        val vm = loaded(server)
        switch(vm, on = true)
        server.switchTo("b")
        advanceUntilIdle()

        gate.complete(Unit)
        advanceUntilIdle()

        assertNull(vm.state.error)
        assertTrue(vm.state.hasLoaded)
    }

    @Test
    fun `renaming the active profile does not read again`() = test {
        val server = FakeDavPasswordServer(allowed = true)
        val vm = loaded(server)

        server.allowed = false
        server.renameActiveProfile("Home")
        advanceUntilIdle()

        assertTrue(vm.state.checked)
    }

    private fun DavPasswordViewModel.canToggleNow() = uiState.value.canToggle
}
