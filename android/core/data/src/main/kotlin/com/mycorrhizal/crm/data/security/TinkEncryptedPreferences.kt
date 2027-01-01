package com.mycorrhizal.crm.data.security

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.google.crypto.tink.Aead
import com.google.crypto.tink.DeterministicAead
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.daead.DeterministicAeadConfig
import com.google.crypto.tink.integration.android.AndroidKeysetManager
import com.google.crypto.tink.subtle.Base64
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import javax.crypto.KeyGenerator

private const val ANDROID_KEYSTORE = "AndroidKeyStore"
private const val MASTER_KEY_ALIAS = "_androidx_security_master_key_"
private const val MASTER_KEY_URI = "android-keystore://$MASTER_KEY_ALIAS"
private const val MASTER_KEY_BITS = 256

private val openLock = Any()

/**
 * Keystore-backed encrypted [SharedPreferences] (issue #4555): the replacement
 * for the deprecated androidx `EncryptedSharedPreferences` + `MasterKey`, reading
 * and writing the same envelope, so what an install already stored needs no
 * migration and stays readable after a rollback.
 *
 * Two Tink keysets live in [fileName] itself, each wrapped by an AES-256-GCM
 * Android Keystore key: AES256-SIV encrypts the entry names and AES256-GCM the
 * values. The first call for any file creates the Keystore key.
 */
fun openEncryptedPreferences(context: Context, fileName: String): SharedPreferences =
    // One lock for all stores: two threads generating the Keystore key at once
    // would leave the first keyset wrapped by an overwritten key.
    synchronized(openLock) { // # pragma: no cover — needs a real Android Keystore (see EncryptedPreferencesGuardTest)
        DeterministicAeadConfig.register() // # pragma: no cover
        AeadConfig.register() // # pragma: no cover
        createMasterKeyIfMissing() // # pragma: no cover
        val appContext = context.applicationContext // # pragma: no cover
        fun keyset(alias: String, template: String) =
            AndroidKeysetManager.Builder() // # pragma: no cover
                .withKeyTemplate(KeyTemplates.get(template)) // # pragma: no cover
                .withSharedPref(appContext, alias, fileName) // # pragma: no cover
                .withMasterKeyUri(MASTER_KEY_URI) // # pragma: no cover
                .build() // # pragma: no cover
                .keysetHandle // # pragma: no cover

        val keys = keyset(TinkEncryptedPreferences.KEY_KEYSET_ALIAS, "AES256_SIV") // # pragma: no cover
        val values = keyset(TinkEncryptedPreferences.VALUE_KEYSET_ALIAS, "AES256_GCM") // # pragma: no cover
        TinkEncryptedPreferences( // # pragma: no cover
            fileName = fileName, // # pragma: no cover
            backing = appContext.getSharedPreferences(fileName, Context.MODE_PRIVATE), // # pragma: no cover
            keyAead = keys.getPrimitive(DeterministicAead::class.java), // # pragma: no cover
            valueAead = values.getPrimitive(Aead::class.java) // # pragma: no cover
        ) // # pragma: no cover
    }

private fun createMasterKeyIfMissing() { // # pragma: no cover — needs a real Android Keystore
    val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) } // # pragma: no cover
    if (keyStore.containsAlias(MASTER_KEY_ALIAS)) return // # pragma: no cover
    val spec = KeyGenParameterSpec.Builder( // # pragma: no cover
        MASTER_KEY_ALIAS, // # pragma: no cover
        KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT // # pragma: no cover
    ) // # pragma: no cover
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM) // # pragma: no cover
        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE) // # pragma: no cover
        .setKeySize(MASTER_KEY_BITS) // # pragma: no cover
        .build() // # pragma: no cover
    try { // # pragma: no cover
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE) // # pragma: no cover
            .apply { init(spec) } // # pragma: no cover
            .generateKey() // # pragma: no cover
    } catch (e: ProviderException) { // # pragma: no cover
        // Some Android 10 devices report Keystore failures this way.
        throw GeneralSecurityException(e.message, e) // # pragma: no cover
    } // # pragma: no cover
}

/** The first four bytes of every decrypted value. The order is the stored format. */
private enum class ValueType { STRING, STRING_SET, INT, LONG, FLOAT, BOOLEAN }

/** Stands in for a null name, string or set in the stored format. */
private const val NULL_MARKER = "__NULL__"

/**
 * The envelope behind [openEncryptedPreferences]. Each entry is
 * `base64(SIV(name, ad = fileName)) -> base64(GCM(type + payload, ad = stored name))`,
 * so a value cannot be moved to another name or file. Change listeners are not
 * supported.
 */
internal class TinkEncryptedPreferences(
    private val fileName: String,
    private val backing: SharedPreferences,
    private val keyAead: DeterministicAead,
    private val valueAead: Aead
) : SharedPreferences {

    override fun getAll(): Map<String?, Any?> =
        backing.all.keys.filterNot(::isReserved).associate { stored ->
            val name = decryptName(stored)
            name to read(name)
        }

    override fun getString(key: String?, defValue: String?): String? =
        read(key) as? String ?: defValue

    override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? {
        @Suppress("UNCHECKED_CAST")
        val set = read(key) as? MutableSet<String>
        return if (set.isNullOrEmpty()) defValues else set
    }

    override fun getInt(key: String?, defValue: Int): Int = read(key) as? Int ?: defValue

    override fun getLong(key: String?, defValue: Long): Long = read(key) as? Long ?: defValue

    override fun getFloat(key: String?, defValue: Float): Float = read(key) as? Float ?: defValue

    override fun getBoolean(key: String?, defValue: Boolean): Boolean =
        read(key) as? Boolean ?: defValue

    override fun contains(key: String?): Boolean {
        requireNotReserved(key)
        return backing.contains(encryptName(key))
    }

    override fun edit(): SharedPreferences.Editor = Editor(backing.edit())

    override fun registerOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?
    ): Unit = throw UnsupportedOperationException("change listeners are not supported")

    override fun unregisterOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?
    ): Unit = throw UnsupportedOperationException("change listeners are not supported")

    private fun isReserved(key: String?): Boolean =
        key == KEY_KEYSET_ALIAS || key == VALUE_KEYSET_ALIAS

    private fun requireNotReserved(key: String?) {
        if (isReserved(key)) throw SecurityException("$key is reserved for a keyset")
    }

    private fun encryptName(key: String?): String = secured("encrypt a name") {
        Base64.encode(
            keyAead.encryptDeterministically(
                (key ?: NULL_MARKER).toByteArray(),
                fileName.toByteArray()
            )
        )
    }

    private fun decryptName(stored: String): String? = secured("decrypt a name") {
        String(
            keyAead.decryptDeterministically(
                Base64.decode(stored, Base64.DEFAULT),
                fileName.toByteArray()
            )
        ).takeUnless { it == NULL_MARKER }
    }

    private fun read(key: String?): Any? {
        requireNotReserved(key)
        val name = encryptName(key)
        val stored = backing.getString(name, null) ?: return null
        val plain = secured("decrypt a value") {
            valueAead.decrypt(Base64.decode(stored, Base64.DEFAULT), name.toByteArray())
        }
        return decode(ByteBuffer.wrap(plain))
    }

    private fun decode(buffer: ByteBuffer): Any? {
        val id = buffer.int
        return when (ValueType.entries.getOrNull(id)) {
            ValueType.STRING -> buffer.readString().takeUnless { it == NULL_MARKER }

            ValueType.STRING_SET -> {
                val set = mutableSetOf<String>()
                while (buffer.hasRemaining()) set += buffer.readString()
                set.takeUnless { it == setOf(NULL_MARKER) }
            }

            ValueType.INT -> buffer.int

            ValueType.LONG -> buffer.long

            ValueType.FLOAT -> buffer.float

            ValueType.BOOLEAN -> buffer.get() != 0.toByte()

            null -> throw SecurityException("unknown stored value type $id")
        }
    }

    private fun ByteBuffer.readString(): String = ByteArray(int).also { get(it) }.decodeToString()

    private inline fun <T> secured(action: String, block: () -> T): T = try {
        block()
    } catch (e: GeneralSecurityException) {
        throw SecurityException("could not $action", e)
    }

    private inner class Editor(private val editor: SharedPreferences.Editor) :
        SharedPreferences.Editor {
        private val written = mutableSetOf<String>()
        private var clearRequested = false

        override fun putString(key: String?, value: String?): SharedPreferences.Editor {
            val bytes = (value ?: NULL_MARKER).toByteArray()
            return put(key, ValueType.STRING, Int.SIZE_BYTES + bytes.size) {
                putInt(bytes.size).put(bytes)
            }
        }

        override fun putStringSet(
            key: String?,
            values: MutableSet<String>?
        ): SharedPreferences.Editor {
            val items = (values ?: setOf(NULL_MARKER)).map { it.toByteArray() }
            return put(key, ValueType.STRING_SET, items.sumOf { Int.SIZE_BYTES + it.size }) {
                items.forEach { putInt(it.size).put(it) }
            }
        }

        override fun putInt(key: String?, value: Int): SharedPreferences.Editor =
            put(key, ValueType.INT, Int.SIZE_BYTES) { putInt(value) }

        override fun putLong(key: String?, value: Long): SharedPreferences.Editor =
            put(key, ValueType.LONG, Long.SIZE_BYTES) { putLong(value) }

        override fun putFloat(key: String?, value: Float): SharedPreferences.Editor =
            put(key, ValueType.FLOAT, Float.SIZE_BYTES) { putFloat(value) }

        override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor =
            put(key, ValueType.BOOLEAN, Byte.SIZE_BYTES) { put(if (value) 1.toByte() else 0) }

        override fun remove(key: String?): SharedPreferences.Editor {
            requireNotReserved(key)
            editor.remove(encryptName(key))
            return this
        }

        // The backing clear() would delete the keysets, so entries are removed one by one.
        override fun clear(): SharedPreferences.Editor {
            clearRequested = true
            return this
        }

        override fun commit(): Boolean {
            applyClear()
            return editor.commit()
        }

        override fun apply() {
            applyClear()
            editor.apply()
        }

        private fun applyClear() {
            if (!clearRequested) return
            clearRequested = false
            backing.all.keys
                .filterNot { isReserved(it) || it in written }
                .forEach { editor.remove(it) }
        }

        private inline fun put(
            key: String?,
            type: ValueType,
            size: Int,
            payload: ByteBuffer.() -> Unit
        ): SharedPreferences.Editor {
            requireNotReserved(key)
            val name = encryptName(key)
            val plain = ByteBuffer.allocate(Int.SIZE_BYTES + size)
                .putInt(type.ordinal)
                .apply(payload)
                .array()
            val sealed = secured("encrypt a value") {
                valueAead.encrypt(plain, name.toByteArray())
            }
            written += name
            editor.putString(name, Base64.encode(sealed))
            return this
        }
    }

    companion object {
        const val KEY_KEYSET_ALIAS = "__androidx_security_crypto_encrypted_prefs_key_keyset__"
        const val VALUE_KEYSET_ALIAS = "__androidx_security_crypto_encrypted_prefs_value_keyset__"
    }
}
