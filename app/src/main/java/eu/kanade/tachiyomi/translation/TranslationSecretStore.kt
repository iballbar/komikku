package eu.kanade.tachiyomi.translation

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * API key and OCR token. Ciphertext lives in a private preferences file that is not part of the
 * backup, and the values are never written to logs.
 */
internal class TranslationSecretStore(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val apiKeySetFlow = MutableStateFlow(prefs.contains(KEY_API))
    private val ocrTokenSetFlow = MutableStateFlow(prefs.contains(KEY_OCR))

    val apiKeySet: StateFlow<Boolean> = apiKeySetFlow.asStateFlow()
    val ocrTokenSet: StateFlow<Boolean> = ocrTokenSetFlow.asStateFlow()

    fun apiKey(): String = read(KEY_API)

    fun ocrToken(): String = read(KEY_OCR)

    fun setApiKey(value: String) = write(KEY_API, value, apiKeySetFlow)

    fun setOcrToken(value: String) = write(KEY_OCR, value, ocrTokenSetFlow)

    private fun read(key: String): String {
        val stored = prefs.getString(key, null) ?: return ""
        return try {
            KeystoreAes.decrypt(stored)
        } catch (_: Exception) {
            prefs.edit().remove(key).apply()
            if (key == KEY_API) apiKeySetFlow.value = false else ocrTokenSetFlow.value = false
            ""
        }
    }

    private fun write(key: String, value: String, present: MutableStateFlow<Boolean>) {
        val trimmed = value.trim()
        if (trimmed.isEmpty()) {
            prefs.edit().remove(key).apply()
            present.value = false
            return
        }
        prefs.edit().putString(key, KeystoreAes.encrypt(trimmed)).apply()
        present.value = true
    }

    private object KeystoreAes {
        private const val ALIAS = "kmk_translation_secrets"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"

        fun encrypt(plain: String): String {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key())
            val iv = cipher.iv
            val encrypted = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
            return Base64.getEncoder().encodeToString(iv) + ":" + Base64.getEncoder().encodeToString(encrypted)
        }

        fun decrypt(payload: String): String {
            val parts = payload.split(":", limit = 2)
            if (parts.size != 2) throw IllegalArgumentException("bad secret")
            val cipher = Cipher.getInstance(TRANSFORMATION)
            val spec = GCMParameterSpec(128, Base64.getDecoder().decode(parts[0]))
            cipher.init(Cipher.DECRYPT_MODE, key(), spec)
            return cipher.doFinal(Base64.getDecoder().decode(parts[1])).toString(Charsets.UTF_8)
        }

        @Synchronized
        private fun key(): SecretKey {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            (keyStore.getKey(ALIAS, null) as? SecretKey)?.let { return it }
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            generator.init(
                KeyGenParameterSpec.Builder(
                    ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            return generator.generateKey()
        }
    }

    private companion object {
        const val PREFS = "kmk_translation_secrets"
        const val KEY_API = "api_key"
        const val KEY_OCR = "ocr_token"
    }
}
