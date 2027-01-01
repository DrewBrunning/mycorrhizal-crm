// The androidx library is the reference implementation here: its deprecated API
// is what wrote the data in existing installs, and production no longer uses it.
@file:Suppress("DEPRECATION")

package com.mycorrhizal.crm.storage

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mycorrhizal.crm.data.security.openEncryptedPreferences
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Issue #4555: on a real Keystore, the replacement for the deprecated
 * `EncryptedSharedPreferences` reads what an existing install stored, and what it
 * writes stays readable by the library (an app downgrade or rollback).
 */
@RunWith(AndroidJUnit4::class)
class EncryptedPreferencesCompatibilityTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before
    @After
    fun deleteFile() {
        context.deleteSharedPreferences(FILE)
    }

    private fun library(): SharedPreferences = EncryptedSharedPreferences.create(
        context,
        FILE,
        MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )

    private fun write(prefs: SharedPreferences) {
        prefs.edit(commit = true) {
            putString("jwt:profile", "token")
            putStringSet("set", mutableSetOf("a", "b"))
            putInt("owner", 42)
            putLong("id", 1L shl 40)
            putFloat("float", 1.5f)
            putBoolean("flag", true)
            putString("nulled", null)
        }
    }

    private fun assertReads(prefs: SharedPreferences) {
        assertEquals("token", prefs.getString("jwt:profile", null))
        assertEquals(setOf("a", "b"), prefs.getStringSet("set", null))
        assertEquals(42, prefs.getInt("owner", 0))
        assertEquals(1L shl 40, prefs.getLong("id", 0L))
        assertEquals(1.5f, prefs.getFloat("float", 0f), 0f)
        assertEquals(true, prefs.getBoolean("flag", false))
        assertNull(prefs.getString("nulled", null))
    }

    @Test
    fun dataWrittenByTheLibraryIsReadByTheReplacement() {
        write(library())

        assertReads(openEncryptedPreferences(context, FILE))
    }

    @Test
    fun dataWrittenByTheReplacementIsReadByTheLibrary() {
        write(openEncryptedPreferences(context, FILE))

        assertReads(library())
    }

    private companion object {
        const val FILE = "secure_compat_test"
    }
}
