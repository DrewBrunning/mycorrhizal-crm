package com.mycorrhizal.crm.feature.settings

import com.mycorrhizal.crm.data.queue.NetworkStatus
import com.mycorrhizal.crm.data.session.DataLossGate
import com.mycorrhizal.crm.data.session.DefaultSessionManager
import com.mycorrhizal.crm.data.session.OutboxDrainer
import com.mycorrhizal.crm.data.session.ProfilesSnapshot
import com.mycorrhizal.crm.data.session.SessionPrefsStorage
import com.mycorrhizal.crm.data.session.SessionTeardown
import com.mycorrhizal.crm.data.session.TokenStorage
import com.mycorrhizal.crm.domain.repository.AuthRepository
import com.mycorrhizal.crm.domain.repository.DataLossChoice
import com.mycorrhizal.crm.domain.repository.PasskeyRepository
import com.mycorrhizal.crm.domain.repository.PendingInteractionRepository
import com.mycorrhizal.crm.domain.repository.SessionState
import com.mycorrhizal.crm.model.network.TwoFactorStatusResponse
import com.mycorrhizal.crm.model.network.UserProfile
import com.mycorrhizal.crm.testing.FakePasskeyClient
import com.mycorrhizal.crm.testing.MainDispatcherRule
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

/**
 * Issue #3898: the log-out after a deletion against the real session manager, whose lock a server
 * switch or a profile removal holds while it waits for the network.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DeleteAccountSessionTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private class Phone {
        val tokens = mutableMapOf<String, String>()

        /** The bearer each authenticated teardown (push and session revoke) went out with. */
        val teardowns = mutableListOf<String?>()

        /** While set, the outbox drain before a switch waits, with the session lock held. */
        var drainGate: CompletableDeferred<Unit>? = null

        /** While set, the teardown waits, with the session lock held. */
        var teardownGate: CompletableDeferred<Unit>? = null

        val deleteGate = CompletableDeferred<Unit>()

        val session: DefaultSessionManager = DefaultSessionManager(
            tokenStorage = object : TokenStorage {
                override suspend fun save(profileId: String, token: String) {
                    tokens[profileId] = token
                }

                override suspend fun load(profileId: String) = tokens[profileId]

                override suspend fun clear(profileId: String) {
                    tokens.remove(profileId)
                }

                override suspend fun loadLegacy(): String? = null

                override suspend fun clearLegacy() = Unit
            },
            prefsStorage = object : SessionPrefsStorage {
                override suspend fun save(serverUrl: String?) = Unit

                override suspend fun loadServerUrl(): String? = null

                override suspend fun saveProfiles(snapshot: ProfilesSnapshot) = Unit

                override suspend fun loadProfiles() = ProfilesSnapshot()

                override suspend fun clear() = Unit
            },
            sessionTeardown = SessionTeardown {
                teardowns += session.bearerToken()
                teardownGate?.await()
            },
            pendingInteractions = mockk<PendingInteractionRepository> {
                coEvery { unsynced() } returns listOf(mockk())
            },
            outboxDrainer = OutboxDrainer {
                drainGate?.await()
                false
            }
        )

        private val authRepository = mockk<AuthRepository> {
            coEvery { getTwoFactorStatus() } returns
                Result.success(TwoFactorStatusResponse(enabled = false))
            coEvery { fetchCurrentUser() } returns
                Result.success(UserProfile(id = 7, hasPassword = true))
            coEvery { deleteAccount(any(), any(), any(), any(), any()) } coAnswers {
                deleteRequests++
                deleteGate.await()
                Result.success(Unit)
            }
        }

        var deleteRequests = 0
        lateinit var deleted: String
        lateinit var other: String

        suspend fun signIn() {
            session.setSession("https://a.example.com", "jwt-a", SessionState())
            deleted = session.activeProfileId()!!
            other = session.addRemoteProfile("b", "https://b.example.com").id
            session.saveProfileToken(other, "jwt-b")
        }

        val reauth = FakeOidcReauthRepository()

        fun viewModel() = DeleteAccountViewModel(
            authRepository,
            session,
            reauth,
            DataLossGate(session, NetworkStatus { false }),
            mockk<PasskeyRepository> {
                coEvery { listPasskeys() } returns Result.success(emptyList())
            },
            FakePasskeyClient()
        ) { false }
    }

    private fun test(body: suspend TestScope.(Phone) -> Unit) =
        runTest(mainDispatcherRule.testDispatcher) {
            val phone = Phone()
            phone.signIn()
            body(phone)
        }

    private fun TestScope.confirmDeletion(phone: Phone): DeleteAccountViewModel {
        val vm = phone.viewModel()
        advanceUntilIdle()
        vm.delete("fake-password", "")
        advanceUntilIdle()
        // ADR 0052: the phone holds an unsent row, so the deletion is confirmed first.
        vm.onDataLoss(DataLossChoice.Confirm)
        advanceUntilIdle()
        return vm
    }

    private suspend fun assertOtherServerStillSignedIn(phone: Phone, vm: DeleteAccountViewModel) {
        assertEquals(phone.other, phone.session.activeProfileId())
        assertEquals("jwt-b", phone.tokens[phone.other])
        assertEquals("jwt-b", phone.session.bearerToken())
        assertEquals(
            "torn down as the other server",
            emptyList<String>(),
            phone.teardowns.filter { it == "jwt-b" }
        )
        assertNull(vm.events.value)
    }

    @Test
    fun `a switch still waiting when the deletion is answered keeps the other server signed in`() =
        test { phone ->
            val vm = confirmDeletion(phone)
            val drain = CompletableDeferred<Unit>().also { phone.drainGate = it }
            launch { phone.session.switchProfile(phone.other, discardPending = true) }
            advanceUntilIdle()

            phone.deleteGate.complete(Unit)
            advanceUntilIdle()
            drain.complete(Unit)
            advanceUntilIdle()

            assertOtherServerStillSignedIn(phone, vm)
        }

    @Test
    fun `a removal still waiting when the deletion is answered keeps the other server signed in`() =
        test { phone ->
            val vm = confirmDeletion(phone)
            val teardown = CompletableDeferred<Unit>().also { phone.teardownGate = it }
            launch { phone.session.removeProfile(phone.deleted) }
            advanceUntilIdle()

            phone.deleteGate.complete(Unit)
            advanceUntilIdle()
            teardown.complete(Unit)
            advanceUntilIdle()

            assertOtherServerStillSignedIn(phone, vm)
        }

    @Test
    fun `the deleted account is signed out without calling its server`() = test { phone ->
        val vm = confirmDeletion(phone)

        phone.deleteGate.complete(Unit)
        advanceUntilIdle()

        assertNull(phone.session.bearerToken())
        assertNull(phone.tokens[phone.deleted])
        assertEquals("jwt-b", phone.tokens[phone.other])
        // The account, its sessions and its devices are already gone.
        assertEquals(emptyList<String?>(), phone.teardowns)
        assertEquals(SettingsEvent.LoggedOut, vm.events.value)
    }

    @Test
    fun `no request is sent before the loss of unsent data is confirmed`() = test { phone ->
        val vm = phone.viewModel()
        advanceUntilIdle()

        vm.delete("fake-password", "")
        advanceUntilIdle()

        assertEquals(1, vm.dataLoss.value?.risk?.interactions)
        assertEquals(false, vm.uiState.value.isDeleting)
        assertEquals(0, phone.deleteRequests)
        vm.onDataLoss(DataLossChoice.Cancel)
        advanceUntilIdle()
        assertEquals(0, phone.deleteRequests)
        assertEquals("jwt-a", phone.session.bearerToken())
    }
}
