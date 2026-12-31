package com.mycorrhizal.crm.feature.settings

import com.mycorrhizal.crm.domain.repository.ApiTokenRepository
import com.mycorrhizal.crm.domain.repository.AuthRepository
import com.mycorrhizal.crm.domain.repository.SessionState
import com.mycorrhizal.crm.model.network.ApiToken
import com.mycorrhizal.crm.model.network.ApiTokenCreateResponse
import com.mycorrhizal.crm.model.network.RevokeAllApiTokensResponse
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.testing.MainDispatcherRule
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import java.io.IOException
import java.net.ConnectException
import java.net.UnknownHostException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ApiTokensViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val repository = mockk<ApiTokenRepository>()
    private val auth = mockk<AuthRepository> {
        every { observeSession() } returns flowOf(SessionState(isLoggedIn = true))
    }

    private fun token(
        id: Int,
        name: String = "Token $id",
        scope: String = "full",
        revokedAt: String? = null,
        expiresAt: String? = null
    ) = ApiToken(
        id = id,
        name = name,
        createdAt = "2026-01-01T00:00:00Z",
        scope = scope,
        revokedAt = revokedAt,
        expiresAt = expiresAt
    )

    @Test
    fun `load populates the token list`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery { repository.list() } returns Result.success(listOf(token(1), token(2)))
        val vm = ApiTokensViewModel(repository, auth)
        advanceUntilIdle()

        val state = vm.uiState.value
        assertTrue(!state.isLoading)
        assertEquals(2, state.tokens.size)
        assertEquals("Token 1", state.tokens[0].name)
    }

    @Test
    fun `load failure surfaces the error`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery { repository.list() } returns Result.failure(ApiError.Server(500, "boom"))
        val vm = ApiTokensViewModel(repository, auth)
        advanceUntilIdle()

        assertTrue(vm.uiState.value.error is ApiError.Server)
    }

    @Test
    fun `create reveals the new plaintext once and refreshes the list`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { repository.list() } returnsMany listOf(
                Result.success(emptyList()),
                Result.success(listOf(token(9, name = "New")))
            )
            coEvery { repository.create(any()) } returns Result.success(
                ApiTokenCreateResponse(id = 9, name = "New", scope = "full", token = "s3cret")
            )
            val vm = ApiTokensViewModel(repository, auth)
            advanceUntilIdle()

            vm.create("New", expiresInDays = 90, scope = "full")
            advanceUntilIdle()

            val state = vm.uiState.value
            assertEquals("s3cret", state.revealedToken?.token)
            assertFalse(state.revealedIsRotation)
            assertEquals(1, state.tokens.size)
            assertFalse(state.isSaving)
        }

    @Test
    fun `create sends an explicit scope set when a preset is chosen`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { repository.list() } returns Result.success(emptyList())
            val captured = slot<com.mycorrhizal.crm.model.network.ApiTokenInput>()
            coEvery { repository.create(capture(captured)) } returns Result.success(
                ApiTokenCreateResponse(id = 9, name = "New", scope = "custom", token = "s3cret")
            )
            val vm = ApiTokensViewModel(repository, auth)
            advanceUntilIdle()

            vm.create("New", expiresInDays = 90, scopes = listOf("carddav", "caldav"))
            advanceUntilIdle()

            assertEquals(listOf("carddav", "caldav"), captured.captured.scopes)
            assertNull(captured.captured.scope)
        }

    @Test
    fun `create sends the legacy scope when the server predates scopes`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { repository.list() } returns Result.success(emptyList())
            val captured = slot<com.mycorrhizal.crm.model.network.ApiTokenInput>()
            coEvery { repository.create(capture(captured)) } returns Result.success(
                ApiTokenCreateResponse(
                    id = 9,
                    name = "Old server",
                    scope = "carddav",
                    token = "s3cret"
                )
            )
            val vm = ApiTokensViewModel(repository, auth)
            advanceUntilIdle()

            vm.create("Old server", expiresInDays = 90, scope = "carddav")
            advanceUntilIdle()

            assertEquals("carddav", captured.captured.scope)
            assertNull(captured.captured.scopes)
        }

    @Test
    fun `create ignores a blank name without calling the repository`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { repository.list() } returns Result.success(emptyList())
            val vm = ApiTokensViewModel(repository, auth)
            advanceUntilIdle()

            vm.create("   ")
            advanceUntilIdle()

            coVerify(exactly = 0) { repository.create(any()) }
        }

    @Test
    fun `create failure surfaces the error and does not reveal a token`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { repository.list() } returns Result.success(emptyList())
            coEvery {
                repository.create(
                    any()
                )
            } returns Result.failure(ApiError.Server(400, "bad input"))
            val vm = ApiTokensViewModel(repository, auth)
            advanceUntilIdle()

            vm.create("New", scope = "full")
            advanceUntilIdle()

            val state = vm.uiState.value
            assertTrue(state.error is ApiError.Server)
            assertNull(state.revealedToken)
        }

    @Test
    fun `revoke calls the repository and reloads the list`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { repository.list() } returnsMany listOf(
            Result.success(listOf(token(1))),
            Result.success(listOf(token(1, revokedAt = "2026-01-02T00:00:00Z")))
        )
        coEvery { repository.revoke(1) } returns Result.success(Unit)
        val vm = ApiTokensViewModel(repository, auth)
        advanceUntilIdle()

        vm.revoke(vm.uiState.value.tokens[0])
        advanceUntilIdle()

        coVerify { repository.revoke(1) }
        assertNotNull(vm.uiState.value.tokens[0].revokedAt)
        assertNull(vm.uiState.value.revokingId)
    }

    @Test
    fun `revoke failure surfaces the error`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery { repository.list() } returns Result.success(listOf(token(1)))
        coEvery { repository.revoke(1) } returns Result.failure(ApiError.Server(404, "not found"))
        val vm = ApiTokensViewModel(repository, auth)
        advanceUntilIdle()

        vm.revoke(vm.uiState.value.tokens[0])
        advanceUntilIdle()

        assertTrue(vm.uiState.value.error is ApiError.Server)
    }

    @Test
    fun `revoke-all surfaces the revoked count and reloads the list`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { repository.list() } returnsMany listOf(
                Result.success(listOf(token(1), token(2))),
                Result.success(
                    listOf(
                        token(1, revokedAt = "2026-01-02T00:00:00Z"),
                        token(2, revokedAt = "2026-01-02T00:00:00Z")
                    )
                )
            )
            coEvery { repository.revokeAll() } returns Result.success(
                RevokeAllApiTokensResponse(revoked = 2)
            )
            val vm = ApiTokensViewModel(repository, auth)
            advanceUntilIdle()

            vm.revokeAll()
            advanceUntilIdle()

            val state = vm.uiState.value
            assertEquals(2, state.revokedAllCount)
            assertTrue(state.tokens.all { it.revokedAt != null })
            assertFalse(state.isRevokingAll)
        }

    @Test
    fun `revoke-all failure surfaces the error`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery { repository.list() } returns Result.success(listOf(token(1)))
        coEvery { repository.revokeAll() } returns Result.failure(ApiError.Server(500, "boom"))
        val vm = ApiTokensViewModel(repository, auth)
        advanceUntilIdle()

        vm.revokeAll()
        advanceUntilIdle()

        assertTrue(vm.uiState.value.error is ApiError.Server)
        assertNull(vm.uiState.value.revokedAllCount)
    }

    @Test
    fun `rotate reveals the new plaintext as a rotation and reloads the list`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { repository.list() } returnsMany listOf(
                Result.success(listOf(token(4, name = "Long runner"))),
                Result.success(
                    listOf(
                        token(8, name = "Long runner"),
                        token(4, name = "Long runner", revokedAt = "2026-01-02T00:00:00Z")
                    )
                )
            )
            coEvery { repository.rotate(4) } returns Result.success(
                ApiTokenCreateResponse(
                    id = 8,
                    name = "Long runner",
                    scope = "full",
                    token = "rotated456"
                )
            )
            val vm = ApiTokensViewModel(repository, auth)
            advanceUntilIdle()

            vm.rotate(vm.uiState.value.tokens[0])
            advanceUntilIdle()

            coVerify { repository.rotate(4) }
            val state = vm.uiState.value
            assertEquals("rotated456", state.revealedToken?.token)
            assertTrue(state.revealedIsRotation)
            assertEquals(2, state.tokens.size)
            assertNull(state.rotatingId)
        }

    @Test
    fun `rotate failure surfaces the error and does not reveal a token`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { repository.list() } returns Result.success(listOf(token(4)))
            coEvery {
                repository.rotate(
                    4
                )
            } returns Result.failure(ApiError.Server(409, "already revoked"))
            val vm = ApiTokensViewModel(repository, auth)
            advanceUntilIdle()

            vm.rotate(vm.uiState.value.tokens[0])
            advanceUntilIdle()

            val state = vm.uiState.value
            assertTrue(state.error is ApiError.Server)
            assertNull(state.revealedToken)
        }

    @Test
    fun `dismissRevealedToken clears both the token and the rotation flag`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { repository.list() } returns Result.success(emptyList())
            coEvery { repository.create(any()) } returns Result.success(
                ApiTokenCreateResponse(id = 1, name = "New", scope = "full", token = "s3cret")
            )
            val vm = ApiTokensViewModel(repository, auth)
            advanceUntilIdle()
            vm.create("New", scope = "full")
            advanceUntilIdle()

            vm.dismissRevealedToken()

            val state = vm.uiState.value
            assertNull(state.revealedToken)
            assertFalse(state.revealedIsRotation)
        }

    // --- ApiToken.isActive()/isExpired() -----------------------------------

    @Test
    fun `a revoked token is neither active nor merely expired`() {
        val revoked = token(1, revokedAt = "2026-01-02T00:00:00Z")
        assertFalse(revoked.isActive())
    }

    @Test
    fun `a token past its expiry is expired and not active`() {
        val expired = token(1, expiresAt = "2020-01-01T00:00:00Z")
        assertTrue(expired.isExpired())
        assertFalse(expired.isActive())
    }

    @Test
    fun `a token with no expiry and no revocation is active`() {
        val active = token(1)
        assertFalse(active.isExpired())
        assertTrue(active.isActive())
    }

    @Test
    fun `activeCount only counts tokens that are neither revoked nor expired`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { repository.list() } returns Result.success(
                listOf(
                    token(1),
                    token(2, revokedAt = "2026-01-02T00:00:00Z"),
                    token(3, expiresAt = "2020-01-01T00:00:00Z")
                )
            )
            val vm = ApiTokensViewModel(repository, auth)
            advanceUntilIdle()

            assertEquals(1, vm.uiState.value.activeCount)
        }

    @Test
    fun `a failed load sets loadError and a successful reload clears it`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { repository.list() } returnsMany listOf(
                Result.failure(ApiError.Network(java.io.IOException("offline"))),
                Result.success(listOf(token(1)))
            )
            val vm = ApiTokensViewModel(repository, auth)
            advanceUntilIdle()
            assertTrue(vm.uiState.value.loadError is ApiError.Network)

            vm.load()
            advanceUntilIdle()

            assertNull(vm.uiState.value.loadError)
            assertEquals(1, vm.uiState.value.tokens.size)
        }

    // --- Issue #4039: a create or rotation without a definite answer.

    @Test
    fun `a lost answer to a create warns and reloads the list`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { repository.list() } returnsMany listOf(
                Result.success(emptyList()),
                Result.success(listOf(token(9, name = "New")))
            )
            coEvery { repository.create(any()) } returns
                Result.failure(ApiError.Network(IOException("reset")))
            val vm = ApiTokensViewModel(repository, auth)
            advanceUntilIdle()

            vm.create("New", scope = "full")
            advanceUntilIdle()

            val state = vm.uiState.value
            assertEquals(LostAnswer(), state.lostAnswer)
            assertEquals(1, state.tokens.size)
            assertFalse(state.isSaving)

            vm.dismissLostAnswer()
            assertNull(vm.uiState.value.lostAnswer)
        }

    @Test
    fun `a server error on a rotation warns about the token by name and reloads`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { repository.list() } returns Result.success(listOf(token(1, name = "Deploy")))
            coEvery { repository.rotate(1) } returns Result.failure(ApiError.Server(502, "bad"))
            val vm = ApiTokensViewModel(repository, auth)
            advanceUntilIdle()

            vm.rotate(token(1, name = "Deploy"))
            advanceUntilIdle()

            assertEquals(LostAnswer(rotatedName = "Deploy"), vm.uiState.value.lostAnswer)
            coVerify(exactly = 2) { repository.list() }
        }

    @Test
    fun `a refusal or an unreachable server does not warn`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { repository.list() } returns Result.success(emptyList())
            coEvery { repository.create(any()) } returnsMany listOf(
                Result.failure(ApiError.Client(400, "no")),
                Result.failure(ApiError.Network(ConnectException("refused")))
            )
            coEvery { repository.rotate(1) } returns
                Result.failure(ApiError.Network(UnknownHostException("nope")))
            val vm = ApiTokensViewModel(repository, auth)
            advanceUntilIdle()

            vm.create("New", scope = "full")
            advanceUntilIdle()
            assertNull(vm.uiState.value.lostAnswer)
            vm.create("New", scope = "full")
            advanceUntilIdle()
            assertNull(vm.uiState.value.lostAnswer)
            vm.rotate(token(1))
            advanceUntilIdle()

            assertNull(vm.uiState.value.lostAnswer)
            coVerify(exactly = 1) { repository.list() }
        }

    @Test
    fun `the reload after a lost answer replaces a load already running`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { repository.list() } coAnswers {
                awaitCancellation()
            } andThen Result.success(listOf(token(9)))
            coEvery { repository.create(any()) } returns
                Result.failure(ApiError.Network(IOException("reset")))
            val vm = ApiTokensViewModel(repository, auth)
            advanceUntilIdle()

            vm.create("New", scope = "full")
            advanceUntilIdle()

            assertEquals(1, vm.uiState.value.tokens.size)
            assertFalse(vm.uiState.value.isLoading)
        }

    // --- Issue #4194: concurrent actions and superseded list loads.

    private fun created(id: Int, secret: String = "s3cret") =
        ApiTokenCreateResponse(id = id, name = "New", scope = "full", token = secret)

    /** Holds the first list answer ([first]) until completed; later calls get [later]. */
    private fun gateFirstList(vararg later: ApiToken): CompletableDeferred<List<ApiToken>> {
        val first = CompletableDeferred<List<ApiToken>>()
        var calls = 0
        coEvery { repository.list() } coAnswers {
            Result.success(if (calls++ == 0) first.await() else later.toList())
        }
        return first
    }

    @Test
    fun `create during an in-flight load keeps the created token after the old list arrives`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val old = gateFirstList(token(9))
            coEvery { repository.create(any()) } returns Result.success(created(9))
            val vm = ApiTokensViewModel(repository, auth)
            advanceUntilIdle()

            vm.create("New", scope = "full")
            advanceUntilIdle()
            old.complete(emptyList())
            advanceUntilIdle()

            val state = vm.uiState.value
            assertEquals(listOf(9), state.tokens.map { it.id })
            assertEquals("s3cret", state.revealedToken?.token)
            assertFalse(state.isLoading)
        }

    @Test
    fun `a rotate during an in-flight load keeps the secret and the new list`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val old = gateFirstList(token(8))
            coEvery { repository.rotate(1) } returns Result.success(created(8, "rotated"))
            val vm = ApiTokensViewModel(repository, auth)
            advanceUntilIdle()

            vm.rotate(token(1))
            advanceUntilIdle()
            old.complete(listOf(token(1)))
            advanceUntilIdle()

            val state = vm.uiState.value
            assertEquals(listOf(8), state.tokens.map { it.id })
            assertEquals("rotated", state.revealedToken?.token)
        }

    @Test
    fun `a revoke during an in-flight load is not undone by the old list`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val revoked = token(1, revokedAt = "2026-01-02T00:00:00Z")
            val old = gateFirstList(revoked)
            coEvery { repository.revoke(1) } returns Result.success(Unit)
            val vm = ApiTokensViewModel(repository, auth)
            advanceUntilIdle()

            vm.revoke(token(1))
            advanceUntilIdle()
            old.complete(listOf(token(1)))
            advanceUntilIdle()

            assertEquals(listOf(revoked), vm.uiState.value.tokens)
        }

    @Test
    fun `a revoke-all during an in-flight load is not undone by the old list`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val revoked = token(1, revokedAt = "2026-01-02T00:00:00Z")
            val old = gateFirstList(revoked)
            coEvery { repository.revokeAll() } returns
                Result.success(RevokeAllApiTokensResponse(revoked = 1))
            val vm = ApiTokensViewModel(repository, auth)
            advanceUntilIdle()

            vm.revokeAll()
            advanceUntilIdle()
            old.complete(listOf(token(1)))
            advanceUntilIdle()

            assertEquals(listOf(revoked), vm.uiState.value.tokens)
        }

    @Test
    fun `a failed superseded load is ignored`() = runTest(mainDispatcherRule.testDispatcher) {
        val old = CompletableDeferred<Result<List<ApiToken>>>()
        coEvery { repository.list() } coAnswers { old.await() } andThen
            Result.success(listOf(token(9)))
        coEvery { repository.create(any()) } returns Result.success(created(9))
        val vm = ApiTokensViewModel(repository, auth)
        advanceUntilIdle()

        vm.create("New", scope = "full")
        advanceUntilIdle()
        old.complete(Result.failure(ApiError.Server(500, "boom")))
        advanceUntilIdle()

        assertNull(vm.uiState.value.error)
        assertNull(vm.uiState.value.loadError)
    }

    @Test
    fun `a second rotate or a create while a rotation is in flight is ignored`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val answer = CompletableDeferred<Result<ApiTokenCreateResponse>>()
            coEvery { repository.list() } returns Result.success(listOf(token(1), token(2)))
            coEvery { repository.rotate(1) } coAnswers { answer.await() }
            coEvery { repository.rotate(2) } returns Result.success(created(3, "second"))
            coEvery { repository.create(any()) } returns Result.success(created(4, "third"))
            val vm = ApiTokensViewModel(repository, auth)
            advanceUntilIdle()

            vm.rotate(token(1))
            vm.rotate(token(2))
            vm.create("New", scope = "full")
            advanceUntilIdle()
            answer.complete(Result.success(created(5, "first")))
            advanceUntilIdle()

            coVerify(exactly = 0) { repository.rotate(2) }
            coVerify(exactly = 0) { repository.create(any()) }
            assertEquals("first", vm.uiState.value.revealedToken?.token)
        }

    @Test
    fun `a rotate while a create is in flight is ignored`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { repository.list() } returns Result.success(listOf(token(1)))
            coEvery { repository.create(any()) } coAnswers { awaitCancellation() }
            coEvery { repository.rotate(1) } returns Result.success(created(3))
            val vm = ApiTokensViewModel(repository, auth)
            advanceUntilIdle()

            vm.create("New", scope = "full")
            vm.create("Again", scope = "full")
            vm.rotate(token(1))
            advanceUntilIdle()

            coVerify(exactly = 1) { repository.create(any()) }
            coVerify(exactly = 0) { repository.rotate(1) }
        }
}
