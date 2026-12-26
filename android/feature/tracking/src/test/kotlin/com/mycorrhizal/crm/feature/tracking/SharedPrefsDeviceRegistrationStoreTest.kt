package com.mycorrhizal.crm.feature.tracking

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SharedPrefsDeviceRegistrationStoreTest {

    private lateinit var context: Context
    private lateinit var store: SharedPrefsDeviceRegistrationStore

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        // SharedPreferences (unlike DataStore) is a direct, synchronous store with no
        // process-lifetime in-memory cache layer, but still clear explicitly for isolation.
        context.getSharedPreferences(
            "device_registration",
            Context.MODE_PRIVATE
        ).edit().clear().apply()
        store = SharedPrefsDeviceRegistrationStore(context)
    }

    @Test
    fun `loadDeviceId is null before anything is saved`() {
        assertNull(store.loadDeviceId(OWNER))
    }

    @Test
    fun `saveDeviceId then loadDeviceId round-trips`() {
        store.saveDeviceId(OWNER, 9)

        assertEquals(9, store.loadDeviceId(OWNER))
        assertEquals(9, SharedPrefsDeviceRegistrationStore(context).loadDeviceId(OWNER))
    }

    @Test
    fun `each owner keeps its own id`() {
        store.saveDeviceId(OWNER, 9)
        store.saveDeviceId(OTHER, 4)

        store.clearDeviceId(OTHER)

        assertEquals(9, store.loadDeviceId(OWNER))
        assertNull(store.loadDeviceId(OTHER))
    }

    @Test
    fun `an id stored without an owner is discarded on upgrade`() {
        prefs().edit().putInt(LEGACY_KEY, 7).putInt("$LEGACY_KEY:$OWNER", 9).apply()

        val upgraded = SharedPrefsDeviceRegistrationStore(context)

        assertFalse(prefs().contains(LEGACY_KEY))
        assertEquals(9, upgraded.loadDeviceId(OWNER))
        assertNull(upgraded.loadDeviceId(OTHER))
    }

    @Test
    fun `a stored value of zero or less is treated as absent`() {
        store.saveDeviceId(OWNER, 0)
        assertNull(store.loadDeviceId(OWNER))

        store.saveDeviceId(OWNER, -1)
        assertNull(store.loadDeviceId(OWNER))
    }

    private fun prefs() = context.getSharedPreferences("device_registration", Context.MODE_PRIVATE)

    private companion object {
        const val OWNER = "p1|https://a.example"
        const val OTHER = "p2|https://b.example"
        const val LEGACY_KEY = "fcm_device_registration_id"
    }
}
