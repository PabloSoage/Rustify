// shared/src/androidMain/kotlin/com/varuna/rustify/platform/KeystoreSecrets.kt
package com.varuna.rustify.platform

import android.annotation.SuppressLint
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * [SecretStorage] on Android: each value sealed with AES-256-GCM under a key the Android Keystore
 * holds and never hands out, in a preferences file of its own that backups leave out (the key does not
 * travel, so on another phone the file would be noise).
 *
 * The preferences file used to hold the Spotify cookie as it was: anything that read the app's folder
 * — a root shell, a copied image of the phone — had the account. The Keystore is what the system has
 * for that; it does not protect from code running as the app, and nothing here claims to.
 *
 * One per process ([of]): values are remembered once opened, since a Keystore call is a trip to another
 * process and the Spotify token is read often.
 */
class KeystoreSecrets private constructor(context: Context) : SecretStorage {
    private val file = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    private val opened = HashMap<String, String>()

    @Synchronized
    override fun secretFor(key: String): String? {
        opened[key]?.let { return it }
        val sealed = file.getString(key, null) ?: return null
        return try {
            open(key, Base64.decode(sealed, Base64.NO_WRAP)).also { opened[key] = it }
        } catch (e: AEADBadTagException) {
            // Sealed with a key this phone no longer has: it will never open. Sign in again.
            Log.w(TAG, "$key cannot be opened with this phone's key; forgotten", e)
            file.edit().remove(key).apply()
            null
        } catch (e: Exception) {
            Log.w(TAG, "$key could not be read", e)
            null
        }
    }

    // commit(), not apply(): the caller deletes the plain copy as soon as this says it is stored.
    @SuppressLint("ApplySharedPref", "UseKtx")
    @Synchronized
    override fun storeSecret(key: String, value: String): Boolean = try {
        if (opened[key] == value) {
            true
        } else {
            val stored = file.edit().putString(key, Base64.encodeToString(seal(key, value), Base64.NO_WRAP)).commit()
            if (stored) opened[key] = value
            stored
        }
    } catch (e: Exception) {
        Log.w(TAG, "$key could not be sealed", e)
        false
    }

    @SuppressLint("ApplySharedPref", "UseKtx")
    @Synchronized
    override fun removeSecret(key: String): Boolean {
        opened.remove(key)
        return !file.contains(key) || file.edit().remove(key).commit()
    }

    // The name is authenticated with the value, so one entry cannot be put in another's place.
    private fun seal(name: String, value: String): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(name.toByteArray())
        return cipher.iv + cipher.doFinal(value.toByteArray())
    }

    private fun open(name: String, sealed: ByteArray): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, sealed, 0, IV_BYTES))
        cipher.updateAAD(name.toByteArray())
        return String(cipher.doFinal(sealed, IV_BYTES, sealed.size - IV_BYTES))
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).apply { init(spec) }.generateKey()
    }

    companion object {
        /** Excluded in `backup_rules.xml` and `data_extraction_rules.xml`. */
        const val FILE = "rustify_secrets"
        private const val KEYSTORE = "AndroidKeyStore"
        private const val ALIAS = "rustify.secrets"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val TAG_BITS = 128
        private const val IV_BYTES = 12
        private const val TAG = "KeystoreSecrets"

        // Holds the application's context only, through its preferences file.
        @SuppressLint("StaticFieldLeak")
        @Volatile
        private var instance: KeystoreSecrets? = null

        fun of(context: Context): KeystoreSecrets =
            instance ?: synchronized(this) { instance ?: KeystoreSecrets(context).also { instance = it } }

        /** The preferences file [name] as every reader of it must open it, with its secrets sealed. */
        fun prefs(context: Context, name: String): KeyValueStore {
            val plain = SharedPreferencesStore(context.applicationContext.getSharedPreferences(name, Context.MODE_PRIVATE))
            return when (name) {
                "rustify_spotify_prefs" -> SecretKeyValueStore(SecretKeyValueStore.SPOTIFY_SECRETS, of(context), plain)
                "rustify_settings" -> SecretKeyValueStore(SecretKeyValueStore.SETTINGS_SECRETS, of(context), plain)
                else -> plain
            }
        }
    }
}
