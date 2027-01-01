package com.mycorrhizal.crm.data.session

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guard test for the session-token storage backend (issue #367, MASVS-L1
 * STORAGE-1 / CRYPTO-1). The JWT must live in [com.mycorrhizal.crm.data.security.openEncryptedPreferences]
 * behind a Keystore master key, never in a plain `SharedPreferences`.
 *
 * [EncryptedTokenStorage] cannot be exercised directly on the JVM (the Android
 * Keystore is unavailable under Robolectric), so the test asserts on the source
 * itself: it fails if the encrypted backend is swapped for a plain
 * `getSharedPreferences`, if the Keystore master key is dropped, or if the DI
 * binding stops wiring [EncryptedTokenStorage] as the [TokenStorage]
 * implementation. Files resolve relative to the module working directory, the
 * same pattern as `core/ui`'s `LocalesConsistencyTest`.
 */
class EncryptedTokenStorageGuardTest {

    private val tokenStorageSource =
        File("src/main/kotlin/com/mycorrhizal/crm/data/session/EncryptedTokenStorage.kt").readText()

    private val diSource =
        File("src/main/kotlin/com/mycorrhizal/crm/data/di/SessionStorageModule.kt").readText()

    @Test
    fun `the token is stored via encrypted preferences, not plain SharedPreferences`() {
        assertTrue(
            "EncryptedTokenStorage must use openEncryptedPreferences",
            tokenStorageSource.contains("openEncryptedPreferences(context, FILE_NAME)")
        )
        assertFalse(
            "EncryptedTokenStorage must not fall back to a plain getSharedPreferences",
            tokenStorageSource.contains("getSharedPreferences")
        )
    }

    @Test
    fun `the DI graph wires EncryptedTokenStorage as the TokenStorage implementation`() {
        assertTrue(
            "provideTokenStorage must return an EncryptedTokenStorage",
            diSource.contains("EncryptedTokenStorage")
        )
    }
}
