package com.bentleyplayz.streambridge

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Stores the Twitch stream key as AES-GCM ciphertext. The AES key is generated
 * and retained by Android Keystore and is not exportable from the app process.
 */
class SecureStreamKeyStore(context: Context) {
    private val preferences = context.getSharedPreferences("secure_stream_credentials", Context.MODE_PRIVATE)

    fun hasKey(): Boolean =
        !preferences.getString(CIPHERTEXT, null).isNullOrBlank() &&
            !preferences.getString(IV, null).isNullOrBlank()

    @Synchronized
    fun save(streamKey: String) {
        require(streamKey.isNotBlank()) { "Stream key must not be blank" }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
        val encrypted = cipher.doFinal(streamKey.toByteArray(StandardCharsets.UTF_8))
        preferences.edit()
            .putString(IV, Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .putString(CIPHERTEXT, Base64.encodeToString(encrypted, Base64.NO_WRAP))
            .apply()
    }

    @Synchronized
    fun read(): String? {
        val encodedIv = preferences.getString(IV, null) ?: return null
        val encodedCiphertext = preferences.getString(CIPHERTEXT, null) ?: return null
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(
            Cipher.DECRYPT_MODE,
            getOrCreateSecretKey(),
            GCMParameterSpec(128, Base64.decode(encodedIv, Base64.NO_WRAP))
        )
        return String(cipher.doFinal(Base64.decode(encodedCiphertext, Base64.NO_WRAP)), StandardCharsets.UTF_8)
    }

    @Synchronized
    fun clear() {
        preferences.edit().remove(IV).remove(CIPHERTEXT).apply()
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        if (keyStore.containsAlias(KEY_ALIAS)) keyStore.deleteEntry(KEY_ALIAS)
    }

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "bentley.streambridge.twitch.rtmp"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV = "stream_key_iv"
        private const val CIPHERTEXT = "stream_key_ciphertext"
    }
}
