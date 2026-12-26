package com.mycorrhizal.crm.applock

import android.content.Context
import android.util.Base64
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Issue #4222: the vault's wrapped token must survive a cold start. Runs the
 * real prepare/finish round trip with a software AES key in place of the
 * AndroidKeyStore one, which Robolectric does not provide.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class BiometricUnlockVaultTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val prefs = context.getSharedPreferences("app_lock", Context.MODE_PRIVATE)

    private class SoftwareKeys : UnlockKeys {
        private var key: SecretKey? = null

        override fun getOrCreate(): SecretKey = key
            ?: KeyGenerator.getInstance("AES").apply { init(256) }.generateKey().also { key = it }

        override fun delete() {
            key = null
        }
    }

    private val keys = SoftwareKeys()

    @Before
    fun setUp() {
        prefs.edit { clear() }
    }

    /** One cold start: a fresh vault instance, then what the OS prompt success callback does. */
    private fun unlock(): Boolean {
        val vault = BiometricUnlockVault(context, keys)
        val spec = vault.prepare()
        return vault.finish(spec, spec.cipher)
    }

    @Test
    fun `every unlock after the first succeeds`() {
        assertTrue("first unlock creates the token", unlock())
        repeat(2) {
            val vault = BiometricUnlockVault(context, keys)
            val spec = vault.prepare()
            assertTrue(
                "a later unlock must decrypt the stored token",
                spec is UnlockCipherSpec.Decrypt
            )
            assertTrue(vault.finish(spec, spec.cipher))
        }
    }

    @Test
    fun `a token written without its IV is replaced instead of locking the user out`() {
        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, keys.getOrCreate())
        val withoutIv = cipher.doFinal(BiometricUnlockVault(context, keys).expectedPlaintext())
        prefs.edit {
            putString(
                "wrapped_unlock_token",
                Base64.encodeToString(withoutIv, Base64.NO_WRAP)
            )
        }

        assertTrue(unlock())
        assertTrue(unlock())
    }

    @Test
    fun `a token that fails to decrypt is dropped so the next unlock recovers`() {
        assertTrue(unlock())
        keys.delete() // a different key can no longer open the stored token

        assertFalse(unlock())
        assertTrue(unlock())
    }
}
