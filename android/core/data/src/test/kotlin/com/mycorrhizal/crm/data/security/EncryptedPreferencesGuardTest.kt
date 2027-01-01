package com.mycorrhizal.crm.data.security

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Issue #4555: [openEncryptedPreferences] needs the Android Keystore, which
 * Robolectric lacks, so this pins its source. Every name here is on disk in
 * existing installs: changing one orphans their stored secrets.
 */
class EncryptedPreferencesGuardTest {

    private val source =
        File("src/main/kotlin/com/mycorrhizal/crm/data/security/TinkEncryptedPreferences.kt").readText()

    private fun assertContains(expected: String) =
        assertTrue("missing $expected", source.contains(expected))

    @Test
    fun `the keysets are wrapped by the same Keystore master key`() {
        assertContains("\"_androidx_security_master_key_\"")
        assertContains("\"android-keystore://")
        assertContains("withMasterKeyUri")
        assertContains("KeyProperties.BLOCK_MODE_GCM")
        assertContains("setKeySize(MASTER_KEY_BITS)")
        assertContains("MASTER_KEY_BITS = 256")
    }

    @Test
    fun `the keyset slots and key templates match the androidx envelope`() {
        assertContains("\"__androidx_security_crypto_encrypted_prefs_key_keyset__\"")
        assertContains("\"__androidx_security_crypto_encrypted_prefs_value_keyset__\"")
        assertContains("\"AES256_SIV\"")
        assertContains("\"AES256_GCM\"")
    }
}
