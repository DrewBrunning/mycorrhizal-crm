package com.mycorrhizal.crm.data.session

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.mycorrhizal.crm.data.security.openEncryptedPreferences

/**
 * Encrypted-preferences [TokenStorage] ([openEncryptedPreferences]) (ticket §9.1: AES-256-GCM,
 * key in Android Keystore). The JWT is a credential — this file never logs it.
 *
 * ADR 0028 Decision 1: each server profile's JWT lives under its own
 * `jwt:<profileId>` key, so switching profiles keeps the sessions isolated.
 * [loadLegacy]/[clearLegacy] expose the pre-profiles single `jwt` slot for the
 * one-time migration only.
 *
 * The internal constructor lets the JVM test exercise the key/read/clear logic
 * with a plain in-memory [SharedPreferences]; [EncryptedTokenStorageGuardTest]
 * pins that the production one stays encrypted.
 */
class EncryptedTokenStorage internal constructor(private val prefs: SharedPreferences) :
    TokenStorage {

    constructor(context: Context) : this(openEncryptedPreferences(context, FILE_NAME)) // # pragma: no cover — needs a real Android Keystore (see EncryptedTokenStorageGuardTest)

    override suspend fun save(profileId: String, token: String) {
        prefs.edit {
            putString(keyFor(profileId), token)
        }
    }

    override suspend fun load(profileId: String): String? = prefs.getString(keyFor(profileId), null)

    override suspend fun clear(profileId: String) {
        prefs.edit {
            remove(keyFor(profileId))
        }
    }

    override suspend fun loadLegacy(): String? = prefs.getString(KEY_LEGACY_JWT, null)

    override suspend fun clearLegacy() {
        prefs.edit {
            remove(KEY_LEGACY_JWT)
        }
    }

    private fun keyFor(profileId: String): String = "$KEY_JWT_PREFIX$profileId"

    companion object {
        private const val FILE_NAME = "secure_session"

        /** The pre-profiles single JWT slot. */
        private const val KEY_LEGACY_JWT = "jwt"

        /** Per-profile JWT slot prefix (ADR 0028 Decision 1). */
        private const val KEY_JWT_PREFIX = "jwt:"
    }
}
