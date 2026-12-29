package com.mycorrhizal.crm.data.session

import com.mycorrhizal.crm.domain.profile.ServerProfile
import com.mycorrhizal.crm.domain.profile.ServerProfileKind
import com.mycorrhizal.crm.domain.repository.PendingInteraction
import com.mycorrhizal.crm.domain.repository.PendingInteractionRepository
import io.mockk.coEvery
import io.mockk.mockk
import java.io.IOException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Issue #4032: leaving a signed-in profile runs [SessionTeardown.beforeProfileSwitch]
 * while that profile's bearer and origin are still the active ones.
 */
class ProfileSwitchTeardownTest {

    private val events = mutableListOf<String>()
    private lateinit var manager: DefaultSessionManager

    private val teardown = object : SessionTeardown {
        override suspend fun beforeClear() {
            events += "clear"
        }

        override suspend fun beforeProfileSwitch() {
            events += "switch ${manager.bearerToken()} ${manager.baseUrl()} " +
                manager.isClearingSession()
        }
    }

    private suspend fun start(
        tokenA: String? = "jwt-a",
        pendingInteractions: PendingInteractionRepository? = null,
        sessionTeardown: SessionTeardown = teardown,
        cleaner: SessionDataCleaner = NoopSessionDataCleaner
    ) {
        val storage = FakeTokenStorage()
        tokenA?.let { storage.tokens["a"] = it }
        storage.tokens["b"] = "jwt-b"
        val prefs = FakeSessionPrefsStorage()
        prefs.snapshot = ProfilesSnapshot(listOf(profile("a"), profile("b")), "a")
        manager = DefaultSessionManager(
            storage,
            prefs,
            localDataCleaner = cleaner,
            sessionTeardown = sessionTeardown,
            pendingInteractions = pendingInteractions
        )
        manager.init()
    }

    private fun profile(id: String) =
        ServerProfile(id, ServerProfileKind.Remote("https://$id.example"), id)

    @Test
    fun `switching releases the profile being left while it is still active`() = runTest {
        start()

        manager.switchProfile("b")

        assertEquals(listOf("switch jwt-a https://a.example true"), events)
        assertEquals("jwt-b", manager.bearerToken())
        assertFalse(manager.isClearingSession())
    }

    @Test
    fun `activating the Local profile releases the remote one once`() = runTest {
        start()

        manager.activateLocalProfile("local-token")
        manager.activateLocalProfile("local-token-2")

        assertEquals(listOf("switch jwt-a https://a.example true"), events)
    }

    @Test
    fun `selecting the active profile or leaving a signed-out one releases nothing`() = runTest {
        start(tokenA = null)

        manager.switchProfile("a")
        manager.switchProfile("b")
        manager.switchProfile("b")

        assertTrue(events.isEmpty())
    }

    @Test
    fun `a switch that still needs confirmation releases nothing`() = runTest {
        val pending = mockk<PendingInteractionRepository> {
            coEvery { unsynced() } returns listOf(mockk<PendingInteraction>())
        }
        start(pendingInteractions = pending)

        manager.switchProfile("b")

        assertTrue(events.isEmpty())
        assertEquals("a", manager.activeProfileId())
    }

    /** Issue #4413: the profile stays in use, so its push registration must too. */
    @Test
    fun `a switch or Local activation whose wipe fails releases nothing`() = runTest {
        start(
            cleaner = object : SessionDataCleaner by NoopSessionDataCleaner {
                override suspend fun clear(): Unit = throw IOException("disk")
            }
        )

        val switch = runCatching { manager.switchProfile("b") }.exceptionOrNull()
        assertEquals(emptyList<String>(), events)
        val local = runCatching { manager.activateLocalProfile("local") }.exceptionOrNull()
        assertEquals(emptyList<String>(), events)

        assertTrue("$switch", switch is PendingWipeException)
        assertTrue("$local", local is PendingWipeException)
        assertEquals("a", manager.activeProfileId())
    }

    @Test
    fun `a failing release does not block the switch`() = runTest {
        start(
            sessionTeardown = object : SessionTeardown {
                override suspend fun beforeClear() = Unit
                override suspend fun beforeProfileSwitch() = error("offline")
            }
        )

        manager.switchProfile("b")

        assertEquals("b", manager.activeProfileId())
        assertFalse(manager.isClearingSession())
    }

    @Test
    fun `the lazy teardown forwards both calls`() = runTest {
        start(sessionTeardown = LazySessionTeardown { teardown })

        manager.switchProfile("b")
        manager.clearSession()

        assertEquals(listOf("switch jwt-a https://a.example true", "clear"), events)
    }
}
