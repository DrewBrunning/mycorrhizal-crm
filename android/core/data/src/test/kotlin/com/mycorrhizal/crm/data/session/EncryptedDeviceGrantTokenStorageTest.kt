package com.mycorrhizal.crm.data.session

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The device-grant key/read/clear logic under Robolectric with an injected
 * in-memory prefs backend; the Keystore-backed production constructor is
 * pinned by [EncryptedDeviceGrantStorageGuardTest].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EncryptedDeviceGrantTokenStorageTest {

    private lateinit var storage: EncryptedDeviceGrantTokenStorage

    @Before
    fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        storage = EncryptedDeviceGrantTokenStorage(
            context.getSharedPreferences("device-grant-test", Context.MODE_PRIVATE)
        )
    }

    @Test
    fun `save then load returns the token grant id and owner`() = runTest {
        storage.save("p1", "grant-token", 42L)
        storage.saveOwnerUserId("p1", 7)

        assertEquals("grant-token", storage.loadToken("p1"))
        assertEquals(42L, storage.loadGrantId("p1"))
        assertEquals(7, storage.loadOwnerUserId("p1"))
    }

    @Test
    fun `clear removes the grant slots for only the named profile`() = runTest {
        storage.save("p1", "grant-one", 1L)
        storage.saveOwnerUserId("p1", 11)
        storage.saveServerUrl("p1", "https://crm.example.com")
        storage.save("p2", "grant-two", 2L)

        storage.clear("p1")

        assertNull(storage.loadToken("p1"))
        assertNull(storage.loadGrantId("p1"))
        assertNull(storage.loadOwnerUserId("p1"))
        assertNull(storage.loadServerUrl("p1"))
        assertEquals("grant-two", storage.loadToken("p2"))
        assertEquals(2L, storage.loadGrantId("p2"))
    }

    @Test
    fun `legacy grant is readable and clearable`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("device-grant-test", Context.MODE_PRIVATE).edit()
            .putString("device_grant", "legacy-grant")
            .putLong("device_grant_id", 9L)
            .commit()

        assertEquals(LegacyDeviceGrant("legacy-grant", 9L), storage.loadLegacy())

        storage.clearLegacy()

        assertNull(storage.loadLegacy())
    }

    @Test
    fun `a new grant does not inherit the old one's server`() = runTest {
        storage.save("p1", "grant-one", 1L)
        storage.saveServerUrl("p1", "https://crm.example.com")
        assertEquals("https://crm.example.com", storage.loadServerUrl("p1"))

        storage.save("p1", "grant-two", 2L)

        assertNull(storage.loadServerUrl("p1"))
    }

    @Test
    fun `owner and enrolled server url do not overwrite each other`() = runTest {
        storage.save("p1", "grant-token", 1L)
        storage.saveOwnerUserId("p1", 7)
        storage.saveServerUrl("p1", "https://crm.example.com")

        assertEquals(7, storage.loadOwnerUserId("p1"))
        assertEquals("https://crm.example.com", storage.loadServerUrl("p1"))

        storage.save("p2", "grant-two", 2L)
        storage.saveServerUrl("p2", "https://two.example.com")
        storage.saveOwnerUserId("p2", 8)

        assertEquals("https://two.example.com", storage.loadServerUrl("p2"))
        assertEquals(8, storage.loadOwnerUserId("p2"))
    }

    @Test
    fun `saving a new grant clears only its server binding, not the owner`() = runTest {
        storage.save("p1", "grant-one", 1L)
        storage.saveOwnerUserId("p1", 7)
        storage.saveServerUrl("p1", "https://crm.example.com")

        storage.save("p1", "grant-two", 2L)

        assertNull(storage.loadServerUrl("p1"))
        assertEquals(7, storage.loadOwnerUserId("p1"))
    }

    @Test
    fun `a string in the owner slot reads as no owner and is removed`() = runTest {
        val prefs = ApplicationProvider.getApplicationContext<Context>()
            .getSharedPreferences("device-grant-test", Context.MODE_PRIVATE)
        prefs.edit().putString("device_grant_owner:p1", "https://crm.example.com").commit()

        assertNull(storage.loadOwnerUserId("p1"))
        assertFalse(prefs.contains("device_grant_owner:p1"))
    }
}
