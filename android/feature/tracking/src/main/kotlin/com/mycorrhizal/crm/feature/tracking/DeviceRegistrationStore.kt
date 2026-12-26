package com.mycorrhizal.crm.feature.tracking

import android.content.Context
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/**
 * Remembers the server-side id of this install's device registration, so logout
 * can `DELETE /notifications/devices/:id`. Plain SharedPreferences (not a
 * credential); lost rows are harmless because re-registering the same token
 * returns the same server row.
 *
 * Issue #4032: an id means something only to the server that issued it, so every
 * entry is keyed by `owner` — the server profile and its origin.
 */
interface DeviceRegistrationStore {
    fun loadDeviceId(owner: String): Int?
    fun saveDeviceId(owner: String, id: Int)
    fun clearDeviceId(owner: String)
}

/** SharedPreferences-backed [DeviceRegistrationStore]. */
class SharedPrefsDeviceRegistrationStore @Inject constructor(
    @ApplicationContext private val context: Context
) : DeviceRegistrationStore {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    init {
        // The pre-#4032 single id does not say which server issued it, so it must
        // not be sent anywhere. The next registration of the same token gets the
        // same row id back from its server.
        if (prefs.contains(KEY_LEGACY_DEVICE_ID)) prefs.edit { remove(KEY_LEGACY_DEVICE_ID) }
    }

    override fun loadDeviceId(owner: String): Int? = prefs.getInt(key(owner), -1).takeIf { it > 0 }

    override fun saveDeviceId(owner: String, id: Int) {
        prefs.edit { putInt(key(owner), id) }
    }

    override fun clearDeviceId(owner: String) {
        prefs.edit { remove(key(owner)) }
    }

    private fun key(owner: String) = "$KEY_LEGACY_DEVICE_ID:$owner"

    private companion object {
        const val PREFS_NAME = "device_registration"
        const val KEY_LEGACY_DEVICE_ID = "fcm_device_registration_id"
    }
}
