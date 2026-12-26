package com.mycorrhizal.crm.data.session

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/** The pre-profiles device grant (issue #722), read once for the migration. */
data class LegacyDeviceGrant(val token: String, val id: Long?)

/**
 * Stores the plaintext device grant (issue #722's fully-biometric-login
 * layer), keyed by server-profile ID (ADR 0028 Decision 1: the device-grant
 * token and the OIDC pending request are keyed the same way as `jwt:<id>`).
 * The grant is a long-lived credential — "possession of this token"
 * is what the server accepts as proof the enrolled device is present — so it
 * gets the same EncryptedSharedPreferences + Keystore `MasterKey` envelope the
 * session JWT already uses (`EncryptedTokenStorage`), never plaintext prefs.
 */
interface DeviceGrantTokenStorage {
    suspend fun save(profileId: String, token: String, id: Long)
    suspend fun loadToken(profileId: String): String?
    suspend fun loadGrantId(profileId: String): Long?

    /**
     * The user the grant belongs to. Recorded at enrollment so a later
     * interactive login as a different account on the same server profile can
     * remove this local credential instead of leaving it usable by the other
     * account. Null for grants stored before this field existed; those are
     * adopted by the first signed-in user seen (see DeviceGrantManager).
     */
    suspend fun loadOwnerUserId(profileId: String): Int?
    suspend fun saveOwnerUserId(profileId: String, userId: Int)

    /**
     * The server the grant was enrolled on. A profile's URL can be edited in place, and the grant
     * must not follow it to another server. Null for grants stored before this field existed.
     */
    suspend fun loadServerUrl(profileId: String): String?
    suspend fun saveServerUrl(profileId: String, serverUrl: String)
    suspend fun clear(profileId: String)

    /** The pre-profiles `device_grant` / `device_grant_id` pair, or null. */
    suspend fun loadLegacy(): LegacyDeviceGrant?

    /** Removes the pre-profiles grant slots once migrated. */
    suspend fun clearLegacy()
}

/**
 * EncryptedSharedPreferences-backed [DeviceGrantTokenStorage]. Every method is
 * exercised only via instrumented tests on a real Keystore (the same reason
 * `EncryptedTokenStorage` and `RoomPassphraseStore` cannot run under
 * Robolectric); the backend is pinned by [EncryptedDeviceGrantStorageGuardTest].
 */
class EncryptedDeviceGrantTokenStorage internal constructor(private val prefs: SharedPreferences) :
    DeviceGrantTokenStorage {

    constructor(context: Context) : this(createPrefs(context))

    override suspend fun save(profileId: String, token: String, id: Long) { // # pragma: no cover — needs a real Android Keystore (see EncryptedDeviceGrantStorageGuardTest)
        prefs.edit { // # pragma: no cover
            putString(tokenKey(profileId), token) // # pragma: no cover
            putLong(idKey(profileId), id) // # pragma: no cover
            remove(serverKey(profileId)) // # pragma: no cover
        } // # pragma: no cover
    }

    override suspend fun loadToken(profileId: String): String? =
        prefs.getString(tokenKey(profileId), null) // # pragma: no cover — needs a real Android Keystore

    override suspend fun loadGrantId(profileId: String): Long? =
        prefs.getLong(idKey(profileId), 0L).takeIf {
            it != 0L
        } // # pragma: no cover — needs a real Android Keystore

    override suspend fun loadOwnerUserId(profileId: String): Int? = try {
        prefs.getInt(ownerKey(profileId), 0).takeIf { it != 0 }
    } catch (_: ClassCastException) {
        // Issue #4168: development builds could leave the server URL (a string) in this slot.
        // Drop it, so the next sign-in records the owner again.
        prefs.edit { remove(ownerKey(profileId)) }
        null
    }

    override suspend fun saveOwnerUserId(profileId: String, userId: Int) { // # pragma: no cover — needs a real Android Keystore
        prefs.edit { putInt(ownerKey(profileId), userId) } // # pragma: no cover
    }

    override suspend fun loadServerUrl(profileId: String): String? =
        prefs.getString(serverKey(profileId), null) // # pragma: no cover — needs a real Android Keystore

    override suspend fun saveServerUrl(profileId: String, serverUrl: String) { // # pragma: no cover — needs a real Android Keystore
        prefs.edit { putString(serverKey(profileId), serverUrl) } // # pragma: no cover
    }

    override suspend fun clear(profileId: String) { // # pragma: no cover — needs a real Android Keystore (see EncryptedDeviceGrantStorageGuardTest)
        prefs.edit { // # pragma: no cover
            remove(tokenKey(profileId)) // # pragma: no cover
            remove(idKey(profileId)) // # pragma: no cover
            remove(ownerKey(profileId)) // # pragma: no cover
            remove(serverKey(profileId)) // # pragma: no cover
        } // # pragma: no cover
    }

    override suspend fun loadLegacy(): LegacyDeviceGrant? { // # pragma: no cover — needs a real Android Keystore
        val token = prefs.getString(KEY_LEGACY_GRANT, null) ?: return null // # pragma: no cover
        val id = prefs.getLong(KEY_LEGACY_GRANT_ID, 0L).takeIf { it != 0L } // # pragma: no cover
        return LegacyDeviceGrant(token = token, id = id) // # pragma: no cover
    }

    override suspend fun clearLegacy() { // # pragma: no cover — needs a real Android Keystore
        prefs.edit { // # pragma: no cover
            remove(KEY_LEGACY_GRANT) // # pragma: no cover
            remove(KEY_LEGACY_GRANT_ID) // # pragma: no cover
        } // # pragma: no cover
    }

    private fun tokenKey(profileId: String): String = "$KEY_GRANT_PREFIX$profileId"
    private fun idKey(profileId: String): String = "$KEY_GRANT_ID_PREFIX$profileId"
    private fun ownerKey(profileId: String): String = "$KEY_GRANT_OWNER_PREFIX$profileId"
    private fun serverKey(profileId: String): String = "$KEY_GRANT_SERVER_PREFIX$profileId"

    companion object {
        private const val FILE_NAME = "secure_device_grant"
        private const val KEY_LEGACY_GRANT = "device_grant"
        private const val KEY_LEGACY_GRANT_ID = "device_grant_id"
        private const val KEY_GRANT_PREFIX = "device_grant:"
        private const val KEY_GRANT_ID_PREFIX = "device_grant_id:"
        private const val KEY_GRANT_OWNER_PREFIX = "device_grant_owner:"
        private const val KEY_GRANT_SERVER_PREFIX = "device_grant_server:"

        /**
         * The production envelope: AES-256-GCM values behind an Android
         * Keystore master key. The internal constructor lets the JVM test
         * exercise the key/read/clear logic with a plain in-memory
         * [SharedPreferences]; [EncryptedDeviceGrantStorageGuardTest] pins
         * that this production path stays encrypted.
         */
        private fun createPrefs(context: Context): SharedPreferences {
            val masterKey = MasterKey.Builder(context)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            return EncryptedSharedPreferences.create(
                context,
                FILE_NAME,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        }
    }
}
