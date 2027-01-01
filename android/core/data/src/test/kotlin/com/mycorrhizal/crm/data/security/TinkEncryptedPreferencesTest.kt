package com.mycorrhizal.crm.data.security

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import com.google.crypto.tink.Aead
import com.google.crypto.tink.DeterministicAead
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.daead.DeterministicAeadConfig
import com.google.crypto.tink.subtle.Base64
import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Issue #4555: the envelope logic of [TinkEncryptedPreferences] with real Tink
 * keysets held in memory. Keystore wrapping and byte compatibility with the
 * androidx library need a device (`EncryptedPreferencesCompatibilityTest`).
 */
@RunWith(RobolectricTestRunner::class)
class TinkEncryptedPreferencesTest {

    private lateinit var backing: SharedPreferences
    private lateinit var keyAead: DeterministicAead
    private lateinit var valueAead: Aead
    private lateinit var prefs: TinkEncryptedPreferences

    @Before
    fun setUp() {
        DeterministicAeadConfig.register()
        AeadConfig.register()
        val context = ApplicationProvider.getApplicationContext<Context>()
        backing = context.getSharedPreferences("envelope", Context.MODE_PRIVATE)
        backing.edit(commit = true) { clear() }
        keyAead = KeysetHandle.generateNew(KeyTemplates.get("AES256_SIV"))
            .getPrimitive(DeterministicAead::class.java)
        valueAead = KeysetHandle.generateNew(KeyTemplates.get("AES256_GCM"))
            .getPrimitive(Aead::class.java)
        prefs = open("envelope")
    }

    private fun open(fileName: String) =
        TinkEncryptedPreferences(fileName, backing, keyAead, valueAead)

    private fun encryptedName(key: String): String =
        Base64.encode(keyAead.encryptDeterministically(key.toByteArray(), "envelope".toByteArray()))

    private fun plainBytes(key: String): ByteArray {
        val name = encryptedName(key)
        val stored = backing.getString(name, null)!!
        return valueAead.decrypt(Base64.decode(stored, Base64.DEFAULT), name.toByteArray())
    }

    @Test
    fun `every type round-trips`() {
        prefs.edit {
            putString("s", "héllo")
            putStringSet("set", mutableSetOf("a", "bb"))
            putInt("i", 7)
            putLong("l", 1L shl 40)
            putFloat("f", 1.5f)
            putBoolean("b", true)
        }

        assertEquals("héllo", prefs.getString("s", null))
        assertEquals(setOf("a", "bb"), prefs.getStringSet("set", null))
        assertEquals(7, prefs.getInt("i", 0))
        assertEquals(1L shl 40, prefs.getLong("l", 0L))
        assertEquals(1.5f, prefs.getFloat("f", 0f), 0f)
        assertTrue(prefs.getBoolean("b", false))
        assertEquals(
            mapOf(
                "s" to "héllo",
                "set" to setOf("a", "bb"),
                "i" to 7,
                "l" to (1L shl 40),
                "f" to 1.5f,
                "b" to true
            ),
            prefs.all
        )
    }

    @Test
    fun `absent keys, mismatched types and null values yield the default`() {
        prefs.edit {
            putString("s", "text")
            putString("nulled", null)
            putStringSet("nulledSet", null)
            putString(null, "under the null key")
        }

        assertEquals("d", prefs.getString("absent", "d"))
        assertEquals(3, prefs.getInt("s", 3))
        assertEquals(4L, prefs.getLong("s", 4L))
        assertEquals(2f, prefs.getFloat("s", 2f), 0f)
        assertFalse(prefs.getBoolean("s", false))
        assertNull(prefs.getStringSet("s", null))
        assertEquals("d", prefs.getString("nulled", "d"))
        assertNull(prefs.getStringSet("nulledSet", null))
        assertEquals("under the null key", prefs.getString(null, null))
        assertEquals("under the null key", prefs.all[null])
    }

    @Test
    fun `neither names nor values are stored in the clear`() {
        prefs.edit { putString("jwt:profile", "secret-token") }

        val onDisk = backing.all.entries.joinToString()
        assertFalse(onDisk.contains("jwt:profile"))
        assertFalse(onDisk.contains("secret-token"))
    }

    @Test
    fun `values use the androidx security-crypto byte layout`() {
        prefs.edit {
            putString("s", "ab")
            putLong("l", 9L)
            putInt("i", 5)
            putBoolean("b", true)
        }

        assertArrayEquals(
            ByteBuffer.allocate(10).putInt(0).putInt(2).put("ab".toByteArray()).array(),
            plainBytes("s")
        )
        assertArrayEquals(ByteBuffer.allocate(8).putInt(2).putInt(5).array(), plainBytes("i"))
        assertArrayEquals(ByteBuffer.allocate(12).putInt(3).putLong(9L).array(), plainBytes("l"))
        assertArrayEquals(ByteBuffer.allocate(5).putInt(5).put(1).array(), plainBytes("b"))
    }

    @Test
    fun `a value moved under another name does not decrypt`() {
        prefs.edit {
            putString("a", "for a")
            putString("b", "for b")
        }
        backing.edit { putString(encryptedName("b"), backing.getString(encryptedName("a"), null)) }

        assertThrows(SecurityException::class.java) { prefs.getString("b", null) }
    }

    @Test
    fun `entries written for another file name are not readable`() {
        prefs.edit { putString("a", "value") }
        val other = open("other")

        assertNull(other.getString("a", null))
        assertThrows(SecurityException::class.java) { other.all }
    }

    @Test
    fun `the keyset slots are reserved and hidden`() {
        val reserved = TinkEncryptedPreferences.KEY_KEYSET_ALIAS
        backing.edit {
            putString(TinkEncryptedPreferences.KEY_KEYSET_ALIAS, "keyset")
            putString(TinkEncryptedPreferences.VALUE_KEYSET_ALIAS, "keyset")
        }

        assertTrue(prefs.all.isEmpty())
        assertThrows(SecurityException::class.java) { prefs.getString(reserved, null) }
        assertThrows(SecurityException::class.java) { prefs.contains(reserved) }
        assertThrows(SecurityException::class.java) { prefs.edit().putString(reserved, "x") }
        assertThrows(SecurityException::class.java) { prefs.edit().remove(reserved) }
    }

    @Test
    fun `remove and clear drop entries but keep the keysets and this edit's writes`() {
        backing.edit { putString(TinkEncryptedPreferences.KEY_KEYSET_ALIAS, "keyset") }
        prefs.edit {
            putString("gone", "1")
            putString("removed", "2")
        }
        prefs.edit { remove("removed") }
        assertFalse(prefs.contains("removed"))

        val committed = prefs.edit().putString("kept", "3").clear().commit()

        assertTrue(committed)
        assertEquals(mapOf("kept" to "3"), prefs.all)
        assertEquals("keyset", backing.getString(TinkEncryptedPreferences.KEY_KEYSET_ALIAS, null))
    }

    @Test
    fun `change listeners are refused rather than silently ignored`() {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> }

        assertThrows(UnsupportedOperationException::class.java) {
            prefs.registerOnSharedPreferenceChangeListener(listener)
        }
        assertThrows(UnsupportedOperationException::class.java) {
            prefs.unregisterOnSharedPreferenceChangeListener(listener)
        }
    }
}
