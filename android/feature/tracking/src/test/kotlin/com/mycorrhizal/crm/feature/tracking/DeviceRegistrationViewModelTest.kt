package com.mycorrhizal.crm.feature.tracking

import com.mycorrhizal.crm.data.session.SessionManager
import com.mycorrhizal.crm.domain.profile.ServerProfile
import com.mycorrhizal.crm.domain.profile.ServerProfileKind
import com.mycorrhizal.crm.domain.repository.SessionState
import com.mycorrhizal.crm.testing.MainDispatcherRule
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/**
 * M5 §5a (issue #152): the token-registration ViewModel — a login transition
 * registers the device, a logout transition deletes it, a switch to another
 * signed-in profile registers there (issue #4032), and only transitions count.
 */
class DeviceRegistrationViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val sessionFlow = MutableStateFlow(SessionState())
    private val profileFlow = MutableStateFlow<ServerProfile?>(null)
    private var profileId: String? = "a"
    private var bearer: String? = null

    private val sessionManager = mockk<SessionManager> {
        every { observeSession() } returns sessionFlow
        every { observeActiveProfile() } returns profileFlow
        coEvery { activeProfileId() } answers { profileId }
        every { bearerToken() } answers { bearer }
    }
    private val manager = mockk<DeviceRegistrationManager> {
        coEvery { register(any()) } returns Result.success(Unit)
        coEvery { delete() } returns Result.success(Unit)
    }

    private fun signIn(token: String?) {
        bearer = token
        sessionFlow.value = SessionState(isLoggedIn = token != null)
    }

    /** As the session manager does: state first, then the profile flow. */
    private fun switchTo(id: String, token: String?) {
        profileId = id
        bearer = token
        profileFlow.value = ServerProfile(id, ServerProfileKind.Remote("https://$id"), id)
        sessionFlow.value = SessionState(serverUrl = "https://$id", isLoggedIn = token != null)
    }

    @Test
    fun `login registers and logout deletes`() = runTest(mainDispatcherRule.testDispatcher) {
        DeviceRegistrationViewModel(sessionManager, manager)
        advanceUntilIdle()
        coVerify(exactly = 0) { manager.register(any()) }

        signIn("jwt")
        advanceUntilIdle()
        coVerify(exactly = 1) { manager.register(any()) }

        signIn(null)
        advanceUntilIdle()
        coVerify(exactly = 1) { manager.delete() }

        // A second login registers again (tokens rotate between sessions).
        signIn("jwt-2")
        advanceUntilIdle()
        coVerify(exactly = 2) { manager.register(any()) }
    }

    @Test
    fun `starting already logged in registers exactly once`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        signIn("jwt")

        DeviceRegistrationViewModel(sessionManager, manager)
        advanceUntilIdle()

        coVerify(exactly = 1) { manager.register(any()) }
        coVerify(exactly = 0) { manager.delete() }
    }

    @Test
    fun `switching to another signed-in profile registers again`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        switchTo("a", "jwt-a")
        DeviceRegistrationViewModel(sessionManager, manager)
        advanceUntilIdle()

        switchTo("b", "jwt-b")
        advanceUntilIdle()

        coVerify(exactly = 2) { manager.register(any()) }
        coVerify(exactly = 0) { manager.delete() }
    }

    @Test
    fun `switching to a signed-out profile deletes nothing and its sign-in registers`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        switchTo("a", "jwt-a")
        DeviceRegistrationViewModel(sessionManager, manager)
        advanceUntilIdle()

        switchTo("b", null)
        advanceUntilIdle()
        coVerify(exactly = 0) { manager.delete() }

        signIn("jwt-b")
        advanceUntilIdle()
        coVerify(exactly = 2) { manager.register(any()) }
    }
}
