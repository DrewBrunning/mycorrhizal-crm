package com.mycorrhizal.crm.data.session

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guard test for the OIDC pending-request storage backend (issue #965, same
 * rationale as [EncryptedDeviceGrantStorageGuardTest] / [EncryptedTokenStorageGuardTest]).
 * The PKCE code verifier is a short-lived credential: possession of it plus a
 * stolen deep-link code would redeem a session. It must live in
 * [com.mycorrhizal.crm.data.security.openEncryptedPreferences] behind a Keystore master key, never in a plain
 * `SharedPreferences`. [EncryptedOidcPendingRequestStore] cannot be exercised
 * directly on the JVM (no Keystore under Robolectric), so this asserts on the
 * source and the DI wiring.
 */
class EncryptedOidcPendingRequestStorageGuardTest {

    private val storageSource =
        File(
            "src/main/kotlin/com/mycorrhizal/crm/data/session/OidcPendingRequestStore.kt"
        ).readText()

    private val diSource =
        File("src/main/kotlin/com/mycorrhizal/crm/data/di/SessionStorageModule.kt").readText()

    @Test
    fun `the pending request is stored via encrypted preferences, not plain SharedPreferences`() {
        assertTrue(
            "EncryptedOidcPendingRequestStore must use openEncryptedPreferences",
            storageSource.contains("openEncryptedPreferences(context, FILE_NAME)")
        )
        assertFalse(
            "EncryptedOidcPendingRequestStore must not fall back to a plain getSharedPreferences",
            storageSource.contains("getSharedPreferences")
        )
    }

    @Test
    fun `the DI graph wires the encrypted store as the OidcPendingRequestStore implementation`() {
        assertTrue(
            "provideOidcPendingRequestStore must return an EncryptedOidcPendingRequestStore",
            diSource.contains("EncryptedOidcPendingRequestStore(context)")
        )
    }
}
