package com.mycorrhizal.crm.data.session

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Exercises the per-profile key/read/clear logic of [EncryptedTokenStorage]
 * on the Robolectric JVM. The Android Keystore is not available here, so the
 * test injects a plain in-memory [android.content.SharedPreferences] through
 * the internal constructor; [EncryptedTokenStorageGuardTest] pins that the
 * production constructor still wraps it in EncryptedSharedPreferences + a
 * Keystore master key.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EncryptedTokenStorageTest {

    private lateinit var storage: EncryptedTokenStorage

    @Before
    fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        storage = EncryptedTokenStorage(
            context.getSharedPreferences("token-storage-test", Context.MODE_PRIVATE)
        )
    }

    @Test
    fun `save then load returns the profile's token`() = runTest {
        storage.save("p1", "jwt-one")

        assertEquals("jwt-one", storage.load("p1"))
    }

    @Test
    fun `clear removes only the named profile's token`() = runTest {
        storage.save("p1", "jwt-one")
        storage.save("p2", "jwt-two")

        storage.clear("p1")

        assertNull(storage.load("p1"))
        assertEquals("jwt-two", storage.load("p2"))
    }

    @Test
    fun `the legacy slot is readable and clearable independently`() = runTest {
        storage.save("p1", "jwt-profile")
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("token-storage-test", Context.MODE_PRIVATE)
            .edit().putString("jwt", "legacy-token").commit()

        assertEquals("legacy-token", storage.loadLegacy())

        storage.clearLegacy()

        assertNull(storage.loadLegacy())
        // The profile-scoped slot is untouched by the legacy migration.
        assertEquals("jwt-profile", storage.load("p1"))
    }
}
