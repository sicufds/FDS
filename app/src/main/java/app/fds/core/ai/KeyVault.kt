package app.fds.core.ai

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Stores the API key encrypted. The encryption key lives in the Android Keystore
 * (hardware-backed on most phones) and cannot be read out by this app or anyone else.
 */
class KeyVault(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences("fds_secure", Context.MODE_PRIVATE)

    // One key per cloud service. The empty slot is the original (DeepSeek) one.
    private fun dataKey(slot: String) = if (slot.isEmpty()) DATA else DATA + "_" + slot
    private fun ivKey(slot: String) = if (slot.isEmpty()) IV else IV + "_" + slot

    fun hasKey(slot: String = ""): Boolean = prefs.contains(dataKey(slot))

    fun save(secret: String, slot: String = "") {
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val encrypted = cipher.doFinal(secret.toByteArray(Charsets.UTF_8))
        prefs.edit()
            .putString(ivKey(slot), Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .putString(dataKey(slot), Base64.encodeToString(encrypted, Base64.NO_WRAP))
            .apply()
    }

    fun load(slot: String = ""): String? {
        val iv = prefs.getString(ivKey(slot), null) ?: return null
        val data = prefs.getString(dataKey(slot), null) ?: return null
        return try {
            val cipher = Cipher.getInstance(TRANSFORM)
            cipher.init(
                Cipher.DECRYPT_MODE,
                secretKey(),
                GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP))
            )
            String(cipher.doFinal(Base64.decode(data, Base64.NO_WRAP)), Charsets.UTF_8)
        } catch (e: Exception) {
            null
        }
    }

    fun clear(slot: String = "") {
        prefs.edit().remove(ivKey(slot)).remove(dataKey(slot)).apply()
    }

    private fun secretKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore")
        store.load(null)
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }

    private companion object {
        const val ALIAS = "fds_api_key_wrapper"
        const val TRANSFORM = "AES/GCM/NoPadding"
        const val IV = "iv"
        const val DATA = "data"
    }
}
