package dev.flecart.reading.data.repo

import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import dev.flecart.reading.model.AiConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** AES-256/GCM with a non-exportable key in the AndroidKeyStore. Output: Base64(iv || ciphertext+tag). */
class KeystoreCipher(private val alias: String = DEFAULT_ALIAS) {

    private fun key(): SecretKey = synchronized(LOCK) { keyLocked() }

    private fun keyLocked(): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        gen.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val iv = cipher.iv
        val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(iv + ct, Base64.NO_WRAP)
    }

    fun decrypt(encoded: String): String {
        val all = Base64.decode(encoded, Base64.NO_WRAP)
        require(all.size > IV_BYTES) { "ciphertext too short" }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, all, 0, IV_BYTES))
        return String(cipher.doFinal(all, IV_BYTES, all.size - IV_BYTES), Charsets.UTF_8)
    }

    fun deleteKey() {
        KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }.deleteEntry(alias)
    }

    companion object {
        private val LOCK = Any()
        const val DEFAULT_ALIAS = "shudeng_ai_api_key"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_BYTES = 12
        private const val TAG_BITS = 128
    }
}

/** AI settings in SharedPreferences; the API key is stored only encrypted (see [KeystoreCipher]). */
class AiSettingsRepositoryImpl(
    private val prefs: SharedPreferences,
    private val cipher: KeystoreCipher = KeystoreCipher(),
) : AiSettingsRepository {

    // The listener only signals; decryption happens on IO, not on the main thread that delivers prefs callbacks.
    override fun config(): Flow<AiConfig?> = callbackFlow {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> trySend(Unit) }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        trySend(Unit)
        awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }.conflate().map { read() }.distinctUntilChanged().flowOn(Dispatchers.IO)

    override suspend fun save(config: AiConfig) = withContext(Dispatchers.IO) {
        val enc = cipher.encrypt(config.apiKey)
        prefs.edit()
            .putString(KEY_BASE_URL, config.baseUrl.trim())
            .putString(KEY_MODEL, config.model)
            .putInt(KEY_MAX_TOKENS, config.maxTokens)
            .putString(KEY_API_KEY_ENC, enc)
            .commit()
        Unit
    }

    /** Current config, or null if not configured or the key cannot be decrypted (e.g. Keystore reset). */
    fun read(): AiConfig? {
        val baseUrl = prefs.getString(KEY_BASE_URL, null)?.takeIf { it.isNotBlank() } ?: return null
        val enc = prefs.getString(KEY_API_KEY_ENC, null) ?: return null
        val apiKey = runCatching { cipher.decrypt(enc) }.getOrNull() ?: return null
        val defaults = AiConfig(baseUrl = baseUrl, apiKey = apiKey)
        return defaults.copy(
            model = prefs.getString(KEY_MODEL, null)?.takeIf { it.isNotBlank() } ?: defaults.model,
            maxTokens = prefs.getInt(KEY_MAX_TOKENS, defaults.maxTokens),
        )
    }

    companion object {
        const val PREFS_NAME = "ai_settings"
        internal const val KEY_BASE_URL = "base_url"
        internal const val KEY_MODEL = "model"
        internal const val KEY_MAX_TOKENS = "max_tokens"
        internal const val KEY_API_KEY_ENC = "api_key_enc"
    }
}
