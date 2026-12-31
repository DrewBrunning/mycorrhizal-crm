package com.mycorrhizal.crm.data.auth

import com.mycorrhizal.crm.data.session.DeviceGrantTokenStorage
import com.mycorrhizal.crm.data.session.SessionManager
import com.mycorrhizal.crm.domain.profile.ServerProfile
import com.mycorrhizal.crm.domain.profile.ServerProfileKind
import com.mycorrhizal.crm.domain.repository.BiometricEnrollmentStatus
import com.mycorrhizal.crm.domain.repository.DeviceGrantCreated
import com.mycorrhizal.crm.domain.repository.DeviceGrantReauth
import com.mycorrhizal.crm.domain.repository.DeviceGrantSummary
import com.mycorrhizal.crm.domain.repository.LocalAuthSettingsRepository
import com.mycorrhizal.crm.domain.repository.SecondFactorProof
import com.mycorrhizal.crm.domain.repository.SessionState
import com.mycorrhizal.crm.model.network.DeviceGrant
import com.mycorrhizal.crm.model.network.DeviceGrantCreateResponse
import com.mycorrhizal.crm.network.ApiClient
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceGrantManagerTest {

    private class Harness(
        val api: ApiClient = mockk(),
        val storage: DeviceGrantTokenStorage = mockk(),
        val settings: LocalAuthSettingsRepository = mockk(),
        val sessionManager: SessionManager = mockk(),
        val profileId: String? = "profile-1",
        sessionUserId: Int = 7
    ) {
        val manager = DeviceGrantManager(api, storage, settings, sessionManager)

        fun profileAt(url: String) {
            coEvery { sessionManager.activeProfile() } returns ServerProfile(
                id = "profile-1",
                kind = ServerProfileKind.Remote(url),
                label = "server"
            )
        }

        init {
            coEvery { sessionManager.activeProfile() } returns profileId?.let {
                ServerProfile(
                    id = it,
                    kind = ServerProfileKind.Remote("https://crm.example.com"),
                    label = "server"
                )
            }
            // ADR 0028 Decision 1: per-profile grants target the active profile.
            coEvery { sessionManager.activeProfileId() } returns profileId
            // Default: a grant with no recorded server (stored by a released version).
            coEvery { storage.loadServerUrl(any()) } returns null
            coEvery { storage.saveServerUrl(any(), any()) } returns Unit
            every { sessionManager.sessionGeneration() } returns 0L
            every { sessionManager.observeSession() } returns
                MutableStateFlow(SessionState(userId = sessionUserId))
        }
    }

    @Test
    fun `enroll stores the grant under the active profile and marks it enrolled`() = runTest {
        val h = Harness()
        coEvery { h.api.createDeviceGrant("Pixel", null, null) } returns
            Result.success(
                DeviceGrantCreateResponse(id = 7, label = "Pixel", token = "grant-token")
            )
        coEvery { h.storage.save("profile-1", "grant-token", 7L) } returns Unit
        coEvery { h.storage.saveServerUrl(any(), any()) } returns Unit
        coEvery { h.storage.saveOwnerUserId("profile-1", 7) } returns Unit
        coEvery {
            h.settings.setBiometricEnrollmentStatus(
                BiometricEnrollmentStatus.ENROLLED
            )
        } returns Unit

        val result = h.manager.enroll("Pixel")

        assertTrue(result.isSuccess)
        coVerify { h.storage.save("profile-1", "grant-token", 7L) }
        coVerify { h.storage.saveOwnerUserId("profile-1", 7) }
        coVerify { h.storage.saveServerUrl("profile-1", "https://crm.example.com") }
        coVerify { h.settings.setBiometricEnrollmentStatus(BiometricEnrollmentStatus.ENROLLED) }
    }

    @Test
    fun `enroll without a user id stores the grant but no owner`() = runTest {
        val h = Harness(sessionUserId = 0)
        coEvery { h.api.createDeviceGrant("Pixel", null, null) } returns
            Result.success(
                DeviceGrantCreateResponse(id = 7, label = "Pixel", token = "grant-token")
            )
        coEvery { h.storage.save("profile-1", "grant-token", 7L) } returns Unit
        coEvery { h.storage.saveServerUrl(any(), any()) } returns Unit
        coEvery { h.settings.setBiometricEnrollmentStatus(any()) } returns Unit

        val result = h.manager.enroll("Pixel")

        assertTrue(result.isSuccess)
        coVerify { h.storage.save("profile-1", "grant-token", 7L) }
        coVerify(exactly = 0) { h.storage.saveOwnerUserId(any(), any()) }
    }

    @Test
    fun `enroll fails without an active profile and stores nothing`() = runTest {
        val h = Harness(profileId = null)

        val result = h.manager.enroll("Pixel")

        assertTrue(result.isFailure)
        coVerify(exactly = 0) { h.storage.save(any(), any(), any()) }
        coVerify(exactly = 0) { h.api.createDeviceGrant(any(), any(), any()) }
    }

    @Test
    fun `enroll propagates a server failure and stores nothing`() = runTest {
        val h = Harness()
        coEvery {
            h.api.createDeviceGrant(
                any(),
                any(),
                any()
            )
        } returns Result.failure(Exception("network"))

        val result = h.manager.enroll("Pixel")

        assertTrue(result.isFailure)
        coVerify(exactly = 0) { h.storage.save(any(), any(), any()) }
        coVerify(exactly = 0) { h.settings.setBiometricEnrollmentStatus(any()) }
    }

    @Test
    fun `refresh succeeds when a grant is stored and the exchange succeeds`() = runTest {
        val h = Harness()
        coEvery { h.storage.loadToken("profile-1") } returns "grant-token"
        coEvery { h.api.exchangeDeviceSession("grant-token") } returns Result.success("fresh-jwt")
        coEvery { h.sessionManager.setTokenIfCurrent("fresh-jwt", 0L) } returns true

        val refreshed = h.manager.refreshSessionFromStoredGrant()

        assertTrue(refreshed)
        coVerify { h.sessionManager.setTokenIfCurrent("fresh-jwt", 0L) }
    }

    // Issue #2051: the direct exchange path also writes through the epoch guard,
    // so a response that lands after the session ended is discarded.
    @Test
    fun `exchangeDeviceSession persists the token under the current epoch`() = runTest {
        val h = Harness()
        coEvery { h.api.exchangeDeviceSession("grant-token") } returns Result.success("fresh-jwt")
        coEvery { h.sessionManager.setTokenIfCurrent("fresh-jwt", 0L) } returns true

        val result = h.manager.exchangeDeviceSession("grant-token")

        assertTrue(result.isSuccess)
        coVerify { h.sessionManager.setTokenIfCurrent("fresh-jwt", 0L) }
    }

    @Test
    fun `a stale exchange is reported as handled without storing its token`() = runTest {
        val h = Harness()
        coEvery { h.storage.loadToken("profile-1") } returns "grant-token"
        coEvery { h.api.exchangeDeviceSession("grant-token") } returns Result.success("fresh-jwt")
        coEvery { h.sessionManager.setTokenIfCurrent("fresh-jwt", 0L) } returns false

        val refreshed = h.manager.refreshSessionFromStoredGrant()

        assertTrue("a superseded refresh must not trigger the clear fallback", refreshed)
        coVerify(exactly = 1) { h.sessionManager.setTokenIfCurrent("fresh-jwt", 0L) }
    }

    @Test
    fun `refresh is a no-op when no grant is stored`() = runTest {
        val h = Harness()
        coEvery { h.storage.loadToken("profile-1") } returns null

        val refreshed = h.manager.refreshSessionFromStoredGrant()

        assertFalse(refreshed)
        coVerify(exactly = 0) { h.api.exchangeDeviceSession(any()) }
    }

    @Test
    fun `refresh falls back to clearing when the exchange fails`() = runTest {
        val h = Harness()
        coEvery { h.storage.loadToken("profile-1") } returns "grant-token"
        coEvery { h.api.exchangeDeviceSession(any()) } returns Result.failure(Exception("revoked"))

        val refreshed = h.manager.refreshSessionFromStoredGrant()

        assertFalse(refreshed)
    }

    @Test
    fun `remove enrollment revokes by stored grant id and clears local state`() = runTest {
        val h = Harness()
        coEvery { h.storage.loadGrantId("profile-1") } returns 7L
        coEvery { h.api.revokeDeviceGrant(7L) } returns Result.success(Unit)
        coEvery { h.storage.clear("profile-1") } returns Unit
        coEvery {
            h.settings.setBiometricEnrollmentStatus(
                BiometricEnrollmentStatus.OPTED_OUT
            )
        } returns Unit

        val result = h.manager.removeEnrollment()

        assertTrue(result.isSuccess)
        coVerify { h.api.revokeDeviceGrant(7L) }
        coVerify { h.storage.clear("profile-1") }
        coVerify { h.settings.setBiometricEnrollmentStatus(BiometricEnrollmentStatus.OPTED_OUT) }
    }

    @Test
    fun `remove enrollment falls back to revoke-all when the grant id is missing`() = runTest {
        val h = Harness()
        coEvery { h.storage.loadGrantId("profile-1") } returns null
        coEvery { h.api.revokeAllDeviceGrants() } returns Result.success(
            com.mycorrhizal.crm.model.network.RevokeAllDeviceGrantsResponse(1)
        )
        coEvery { h.storage.clear("profile-1") } returns Unit
        coEvery { h.settings.setBiometricEnrollmentStatus(any()) } returns Unit

        val result = h.manager.removeEnrollment()

        assertTrue(result.isSuccess)
        coVerify { h.api.revokeAllDeviceGrants() }
    }

    @Test
    fun `remove enrollment reports a revoke-all failure when the grant id is missing`() = runTest {
        val h = Harness()
        coEvery { h.storage.loadGrantId("profile-1") } returns null
        coEvery { h.api.revokeAllDeviceGrants() } returns
            Result.failure(IllegalStateException("offline"))

        val result = h.manager.removeEnrollment()

        assertTrue(result.isFailure)
    }

    @Test
    fun `4430 revokeAllDeviceGrants returns the count the server reported`() = runTest {
        val h = Harness()
        coEvery { h.api.revokeAllDeviceGrants() } returns Result.success(
            com.mycorrhizal.crm.model.network.RevokeAllDeviceGrantsResponse(3)
        )

        assertEquals(3, h.manager.revokeAllDeviceGrants().getOrThrow())
    }

    @Test
    fun `revokeAllDeviceGrants propagates a server failure`() = runTest {
        val h = Harness()
        coEvery { h.api.revokeAllDeviceGrants() } returns
            Result.failure(IllegalStateException("offline"))

        assertTrue(h.manager.revokeAllDeviceGrants().isFailure)
    }

    @Test
    fun `createDeviceGrant maps the one-time token to the domain type`() = runTest {
        val h = Harness()
        coEvery { h.api.createDeviceGrant("Tablet", null, null) } returns
            Result.success(DeviceGrantCreateResponse(id = 3, label = "Tablet", token = "tok"))

        val created = h.manager.createDeviceGrant("Tablet", null).getOrThrow()

        assertEquals(DeviceGrantCreated(id = 3, label = "Tablet", token = "tok"), created)
    }

    @Test
    fun `hasStoredGrantFor requires the matching profile url and a stored token`() = runTest {
        val h = Harness()
        coEvery { h.sessionManager.activeProfile() } returns ServerProfile(
            id = "profile-1",
            kind = ServerProfileKind.Remote("https://crm.example.com"),
            label = "Home"
        )
        coEvery { h.storage.loadToken("profile-1") } returns "grant-token"

        assertTrue(h.manager.hasStoredGrantFor("https://crm.example.com/"))
        assertFalse(h.manager.hasStoredGrantFor("https://other.example.com"))
    }

    @Test
    fun `hasStoredGrantFor is false without a token or a remote profile`() = runTest {
        val h = Harness()
        coEvery { h.sessionManager.activeProfile() } returns ServerProfile(
            id = "profile-1",
            kind = ServerProfileKind.Remote("https://crm.example.com"),
            label = "Home"
        )
        coEvery { h.storage.loadToken("profile-1") } returns null

        assertFalse(h.manager.hasStoredGrantFor("https://crm.example.com"))

        coEvery { h.sessionManager.activeProfile() } returns ServerProfile(
            id = "local",
            kind = ServerProfileKind.Local,
            label = "On this device"
        )
        assertFalse(h.manager.hasStoredGrantFor("https://crm.example.com"))
    }

    @Test
    fun `a different signed-in user clears the local grant and re-opens enrollment`() = runTest {
        val h = Harness()
        coEvery { h.storage.loadToken("profile-1") } returns "grant-token"
        coEvery { h.storage.loadOwnerUserId("profile-1") } returns 7
        coEvery { h.storage.clear("profile-1") } returns Unit
        coEvery {
            h.settings.setBiometricEnrollmentStatus(BiometricEnrollmentStatus.UNASKED)
        } returns Unit

        h.manager.clearIfOwnedByOtherUser(8)

        coVerify { h.storage.clear("profile-1") }
        coVerify {
            h.settings.setBiometricEnrollmentStatus(BiometricEnrollmentStatus.UNASKED)
        }
    }

    // Issue #4284: user ids are per server, so a different id on another server says nothing
    // about the owner of a grant enrolled elsewhere.
    @Test
    fun `another server's grant survives a sign-in by a different user id`() = runTest {
        val h = grantEnrolledOn("https://a.example.com", owner = 7)
        h.profileAt("https://b.example.com")

        h.manager.clearIfOwnedByOtherUser(8)

        coVerify(exactly = 0) { h.storage.clear(any()) }
        coVerify(exactly = 0) { h.storage.loadOwnerUserId(any()) }
        coVerify(exactly = 0) { h.storage.saveOwnerUserId(any(), any()) }
        coVerify(exactly = 1) {
            h.settings.setBiometricEnrollmentStatus(BiometricEnrollmentStatus.UNASKED)
        }
    }

    @Test
    fun `an ownerless grant from another server is not adopted`() = runTest {
        val h = grantEnrolledOn("https://a.example.com", owner = null)
        h.profileAt("https://b.example.com")

        h.manager.clearIfOwnedByOtherUser(8)

        coVerify(exactly = 0) { h.storage.saveOwnerUserId(any(), any()) }
        coVerify(exactly = 0) { h.storage.clear(any()) }
        coVerify(exactly = 1) {
            h.settings.setBiometricEnrollmentStatus(BiometricEnrollmentStatus.UNASKED)
        }
    }

    @Test
    fun `the enrolling server still clears another user's grant`() = runTest {
        val h = grantEnrolledOn("https://a.example.com", owner = 7)
        h.profileAt("https://a.example.com/")

        h.manager.clearIfOwnedByOtherUser(8)

        coVerify(exactly = 1) { h.storage.clear("profile-1") }
    }

    @Test
    fun `a grant with no recorded server is still cleared for another user`() = runTest {
        val h = grantEnrolledOn(server = null, owner = 7)
        h.profileAt("https://b.example.com")

        h.manager.clearIfOwnedByOtherUser(8)

        coVerify(exactly = 1) { h.storage.clear("profile-1") }
    }

    @Test
    fun `a grant with a recorded server is kept when no profile url can be read`() = runTest {
        val h = grantEnrolledOn("https://a.example.com", owner = 7)
        coEvery { h.sessionManager.activeProfile() } returns null

        h.manager.clearIfOwnedByOtherUser(8)

        coVerify(exactly = 0) { h.storage.clear(any()) }
    }

    private fun grantEnrolledOn(server: String?, owner: Int?) = Harness().also { h ->
        coEvery { h.storage.loadToken("profile-1") } returns "grant-token"
        coEvery { h.storage.loadServerUrl("profile-1") } returns server
        coEvery { h.storage.loadOwnerUserId("profile-1") } returns owner
        coEvery { h.storage.saveOwnerUserId(any(), any()) } returns Unit
        coEvery { h.storage.clear("profile-1") } returns Unit
        coEvery { h.settings.setBiometricEnrollmentStatus(any()) } returns Unit
    }

    @Test
    fun `a deleted account clears its stored grant and re-opens enrollment`() = runTest {
        val h = Harness()
        coEvery { h.storage.loadToken("profile-1") } returns "grant-token"
        coEvery { h.storage.clear("profile-1") } returns Unit
        coEvery {
            h.settings.setBiometricEnrollmentStatus(BiometricEnrollmentStatus.UNASKED)
        } returns Unit

        h.manager.clearStoredGrantAfterAccountDeletion("profile-1")

        coVerify(exactly = 1) { h.storage.clear("profile-1") }
        coVerify {
            h.settings.setBiometricEnrollmentStatus(BiometricEnrollmentStatus.UNASKED)
        }
    }

    @Test
    fun `a deleted account without a stored grant leaves the storage untouched`() = runTest {
        val h = Harness()
        coEvery { h.storage.loadToken("profile-1") } returns null

        h.manager.clearStoredGrantAfterAccountDeletion("profile-1")

        coVerify(exactly = 0) { h.storage.clear(any()) }
        coVerify(exactly = 0) { h.settings.setBiometricEnrollmentStatus(any()) }
    }

    @Test
    fun `a grant deleted for a profile that is no longer active leaves enrollment alone`() =
        runTest {
            val h = Harness()
            coEvery { h.storage.loadToken("profile-2") } returns "grant-token"
            coEvery { h.storage.clear("profile-2") } returns Unit

            h.manager.clearStoredGrantAfterAccountDeletion("profile-2")

            coVerify(exactly = 1) { h.storage.clear("profile-2") }
            coVerify(exactly = 0) { h.settings.setBiometricEnrollmentStatus(any()) }
        }

    @Test
    fun `clear is a no-op without an active profile`() = runTest {
        val h = Harness(profileId = null)

        h.manager.clearIfOwnedByOtherUser(7)

        coVerify(exactly = 0) { h.storage.loadToken(any()) }
        coVerify(exactly = 0) { h.storage.clear(any()) }
    }

    @Test
    fun `clear is a no-op without a stored grant`() = runTest {
        val h = Harness()
        coEvery { h.storage.loadToken("profile-1") } returns null

        h.manager.clearIfOwnedByOtherUser(7)

        coVerify(exactly = 0) { h.storage.loadOwnerUserId(any()) }
        coVerify(exactly = 0) { h.storage.clear(any()) }
    }

    @Test
    fun `a legacy grant is not adopted without a signed-in user id`() = runTest {
        val h = Harness()
        coEvery { h.storage.loadToken("profile-1") } returns "grant-token"
        coEvery { h.storage.loadOwnerUserId("profile-1") } returns null

        h.manager.clearIfOwnedByOtherUser(0)

        coVerify(exactly = 0) { h.storage.saveOwnerUserId(any(), any()) }
        coVerify(exactly = 0) { h.storage.clear(any()) }
    }

    @Test
    fun `the grant owner signing in keeps the local grant`() = runTest {
        val h = Harness()
        coEvery { h.storage.loadToken("profile-1") } returns "grant-token"
        coEvery { h.storage.loadOwnerUserId("profile-1") } returns 7

        h.manager.clearIfOwnedByOtherUser(7)

        coVerify(exactly = 0) { h.storage.clear(any()) }
    }

    @Test
    fun `a legacy grant without an owner is adopted by the signed-in user`() = runTest {
        val h = Harness()
        coEvery { h.storage.loadToken("profile-1") } returns "grant-token"
        coEvery { h.storage.loadOwnerUserId("profile-1") } returns null
        coEvery { h.storage.saveOwnerUserId("profile-1", 8) } returns Unit

        h.manager.clearIfOwnedByOtherUser(8)

        coVerify { h.storage.saveOwnerUserId("profile-1", 8) }
        coVerify(exactly = 0) { h.storage.clear(any()) }
    }

    @Test
    fun `isEnrolled reflects a stored grant`() = runTest {
        val h = Harness()
        coEvery { h.storage.loadToken("profile-1") } returns "grant-token"
        assertTrue(h.manager.isEnrolled())

        coEvery { h.storage.loadToken("profile-1") } returns null
        assertFalse(h.manager.isEnrolled())
    }

    @Test
    fun `storedGrantToken and enrollmentStatus delegate to their stores`() = runTest {
        val h = Harness()
        coEvery { h.storage.loadToken("profile-1") } returns "grant-token"
        assertEquals("grant-token", h.manager.storedGrantToken())

        val statusFlow = MutableStateFlow(BiometricEnrollmentStatus.ENROLLED)
        coEvery { h.settings.biometricEnrollmentStatus() } returns statusFlow
        assertEquals(BiometricEnrollmentStatus.ENROLLED, h.manager.enrollmentStatus().first())
    }

    @Test
    fun `createDeviceGrant fails when the server returns no token`() = runTest {
        val h = Harness()
        coEvery { h.api.createDeviceGrant("Pixel", null, null) } returns
            Result.success(DeviceGrantCreateResponse(id = 1, token = null))

        val result = h.manager.createDeviceGrant("Pixel", null)

        assertTrue(result.isFailure)
    }

    @Test
    fun `listDeviceGrants maps server rows to the management summaries`() = runTest {
        val h = Harness()
        coEvery { h.api.listDeviceGrants() } returns Result.success(
            listOf(
                DeviceGrant(
                    id = 7,
                    label = "Pixel 8a",
                    createdAt = "2026-11-01T10:00:00Z",
                    lastUsedAt = "2026-12-01T09:00:00Z"
                ),
                DeviceGrant(id = 8, label = null, createdAt = "2026-10-01T10:00:00Z")
            )
        )

        val result = h.manager.listDeviceGrants().getOrThrow()

        assertEquals(
            listOf(
                DeviceGrantSummary(
                    id = 7,
                    label = "Pixel 8a",
                    createdAt = "2026-11-01T10:00:00Z",
                    lastUsedAt = "2026-12-01T09:00:00Z",
                    revokedAt = null
                ),
                DeviceGrantSummary(
                    id = 8,
                    label = "",
                    createdAt = "2026-10-01T10:00:00Z",
                    lastUsedAt = null,
                    revokedAt = null
                )
            ),
            result
        )
    }

    @Test
    fun `listDeviceGrants propagates a server failure`() = runTest {
        val h = Harness()
        coEvery { h.api.listDeviceGrants() } returns Result.failure(Exception("network"))

        assertTrue(h.manager.listDeviceGrants().isFailure)
    }

    @Test
    fun `revokeDeviceGrant delegates to the network and propagates its result`() = runTest {
        val h = Harness()
        coEvery { h.api.revokeDeviceGrant(7L) } returns Result.success(Unit)

        assertTrue(h.manager.revokeDeviceGrant(7L).isSuccess)
        coVerify { h.api.revokeDeviceGrant(7L) }

        coEvery { h.api.revokeDeviceGrant(8L) } returns Result.failure(Exception("revoked"))
        assertTrue(h.manager.revokeDeviceGrant(8L).isFailure)
    }

    // Enabling biometric sign-in from Settings re-authenticates: the password and (TOTP on) code
    // travel with the grant request; the post-login offer sends neither and rides the server's
    // single-use post-login window.
    @Test
    fun `enroll forwards the re-authentication to the server`() = runTest {
        val h = Harness()
        coEvery { h.api.createDeviceGrant("Pixel", "hunter22", "123456") } returns
            Result.success(DeviceGrantCreateResponse(id = 9, label = "Pixel", token = "t"))
        coEvery { h.storage.save(any(), any(), any()) } returns Unit
        coEvery { h.storage.saveOwnerUserId(any(), any()) } returns Unit
        coEvery { h.settings.setBiometricEnrollmentStatus(any()) } returns Unit

        coEvery { h.storage.saveServerUrl(any(), any()) } returns Unit

        val result =
            h.manager.enroll(
                "Pixel",
                DeviceGrantReauth("hunter22", SecondFactorProof.Code("123456"))
            )

        assertTrue(result.isSuccess)
        coVerify(exactly = 1) { h.api.createDeviceGrant("Pixel", "hunter22", "123456") }
    }

    // Issue #4378: a passkey proof travels as the assertion, with no code.
    @Test
    fun `a passkey proof is sent as the assertion`() = runTest {
        val h = Harness()
        val assertion = """{"id":"a"}"""
        coEvery { h.api.createDeviceGrant("Pixel", "hunter22", null, assertion) } returns
            Result.success(DeviceGrantCreateResponse(id = 9, label = "Pixel", token = "t"))

        val result = h.manager.createDeviceGrant(
            "Pixel",
            DeviceGrantReauth("hunter22", SecondFactorProof.Assertion(assertion))
        )

        assertTrue(result.isSuccess)
        coVerify(exactly = 1) { h.api.createDeviceGrant("Pixel", "hunter22", null, assertion) }
    }

    @Test
    fun `a refresh does not send a grant enrolled on a different server`() = runTest {
        val h = Harness()
        coEvery { h.storage.loadToken("profile-1") } returns "grant-token"
        coEvery { h.storage.loadServerUrl("profile-1") } returns "https://old.example.com"
        coEvery { h.api.exchangeDeviceSession(any()) } returns Result.success("fresh-jwt")
        coEvery { h.sessionManager.setTokenIfCurrent(any(), any()) } returns true

        val refreshed = h.manager.refreshSessionFromStoredGrant()

        assertFalse(refreshed)
        coVerify(exactly = 0) { h.api.exchangeDeviceSession(any()) }
        coVerify(exactly = 0) { h.sessionManager.setTokenIfCurrent(any(), any()) }
        coVerify(exactly = 0) { h.storage.clear(any()) }
    }

    @Test
    fun `a grant enrolled on the same server is refreshed, ignoring a trailing slash`() = runTest {
        val h = Harness()
        h.profileAt("https://crm.example.com/")
        coEvery { h.storage.loadToken("profile-1") } returns "grant-token"
        coEvery { h.storage.loadServerUrl("profile-1") } returns "https://crm.example.com"
        coEvery { h.api.exchangeDeviceSession("grant-token") } returns Result.success("fresh-jwt")
        coEvery { h.sessionManager.setTokenIfCurrent("fresh-jwt", 0L) } returns true

        assertTrue(h.manager.hasStoredGrantFor("https://crm.example.com"))
        assertEquals("grant-token", h.manager.storedGrantToken())
        assertTrue(h.manager.refreshSessionFromStoredGrant())
        coVerify { h.sessionManager.setTokenIfCurrent("fresh-jwt", 0L) }
        coVerify(exactly = 0) { h.storage.saveServerUrl(any(), any()) }
    }

    @Test
    fun `a grant for another server is not offered for biometric sign-in`() = runTest {
        val h = Harness()
        coEvery { h.storage.loadToken("profile-1") } returns "grant-token"
        coEvery { h.storage.loadServerUrl("profile-1") } returns "https://old.example.com"

        assertFalse(h.manager.hasStoredGrantFor("https://crm.example.com"))
        assertNull(h.manager.storedGrantToken())
        assertFalse(h.manager.isEnrolled())
        coVerify(exactly = 0) { h.storage.clear(any()) }
    }

    @Test
    fun `a grant with no recorded server is bound after a successful refresh`() = runTest {
        val h = Harness()
        h.profileAt("https://crm.example.com/")
        coEvery { h.storage.loadToken("profile-1") } returns "grant-token"
        coEvery { h.api.exchangeDeviceSession("grant-token") } returns Result.success("fresh-jwt")
        coEvery { h.sessionManager.setTokenIfCurrent("fresh-jwt", 0L) } returns true

        assertTrue(h.manager.refreshSessionFromStoredGrant())

        coVerify(exactly = 1) {
            h.storage.saveServerUrl("profile-1", "https://crm.example.com")
        }
    }

    @Test
    fun `a grant with no recorded server stays unbound after a failed refresh`() = runTest {
        val h = Harness()
        coEvery { h.storage.loadToken("profile-1") } returns "grant-token"
        coEvery { h.api.exchangeDeviceSession(any()) } returns Result.failure(Exception("offline"))

        assertFalse(h.manager.refreshSessionFromStoredGrant())

        coVerify(exactly = 0) { h.storage.saveServerUrl(any(), any()) }
    }

    @Test
    fun `removing a grant of another server clears it without a revoke request`() = runTest {
        for (grantId in listOf(7L, null)) {
            val h = Harness()
            coEvery { h.storage.loadGrantId("profile-1") } returns grantId
            coEvery { h.storage.loadServerUrl("profile-1") } returns "https://old.example.com"
            coEvery { h.api.revokeDeviceGrant(any()) } returns Result.success(Unit)
            coEvery { h.api.revokeAllDeviceGrants() } returns Result.success(
                com.mycorrhizal.crm.model.network.RevokeAllDeviceGrantsResponse(1)
            )
            coEvery { h.storage.clear("profile-1") } returns Unit
            coEvery { h.settings.setBiometricEnrollmentStatus(any()) } returns Unit

            assertTrue(h.manager.removeEnrollment().isSuccess)

            coVerify(exactly = 0) { h.api.revokeDeviceGrant(any()) }
            coVerify(exactly = 0) { h.api.revokeAllDeviceGrants() }
            coVerify { h.storage.clear("profile-1") }
            coVerify {
                h.settings.setBiometricEnrollmentStatus(BiometricEnrollmentStatus.OPTED_OUT)
            }
        }
    }

    @Test
    fun `a local profile is never offered a stored grant`() = runTest {
        val h = Harness()
        coEvery { h.sessionManager.activeProfile() } returns ServerProfile(
            id = "profile-1",
            kind = ServerProfileKind.Local,
            label = "On this device"
        )
        coEvery { h.storage.loadToken("profile-1") } returns "grant-token"

        assertNull(h.manager.storedGrantToken())
        assertFalse(h.manager.refreshSessionFromStoredGrant())
        coVerify(exactly = 0) { h.api.exchangeDeviceSession(any()) }
    }
}
