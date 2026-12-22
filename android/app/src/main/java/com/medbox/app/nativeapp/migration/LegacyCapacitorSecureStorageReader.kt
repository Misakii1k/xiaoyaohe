package com.medbox.app.nativeapp.migration

import android.content.Context
import android.util.Base64
import com.medbox.app.nativeapp.data.security.NativeSecretStore
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

interface LegacySecretSource {
    fun readLegacySecrets(): Map<String, String>
}

/**
 * Pure-Android read-only reader for legacy `@aparajita/capacitor-secure-storage` entries
 * (`WSSecureStorageSharedPreferences` + per-key AndroidKeyStore AES/GCM/NoPadding aliases).
 * Works even after Capacitor plugins are fully removed in Phase 9, and NEVER mutates legacy keys.
 */
class LegacyCapacitorSecureStorageReader(
    private val context: Context
) : LegacySecretSource {

    override fun readLegacySecrets(): Map<String, String> {
        val prefs = context.applicationContext.getSharedPreferences(
            LEGACY_SHARED_PREFS,
            Context.MODE_PRIVATE
        )
        val keyStore = runCatching {
            KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) }
        }.getOrNull() ?: return emptyMap()

        val result = linkedMapOf<String, String>()
        for (logicalKey in MIGRATABLE_KEYS) {
            val prefixed = LEGACY_KEY_PREFIX + logicalKey
            val raw = prefs.getString(prefixed, null) ?: continue
            val decrypted = runCatching { decryptLegacyEntry(keyStore, prefixed, raw) }.getOrNull()
            if (!decrypted.isNullOrBlank()) {
                result[logicalKey] = decrypted
            }
        }
        return result
    }

    private fun decryptLegacyEntry(keyStore: KeyStore, alias: String, encoded: String): String? {
        val parts = encoded.split(DATA_IV_SEPARATOR)
        if (parts.size != 2) return null
        val secretKey = keyStore.getKey(alias, null) as? SecretKey ?: return null
        val cipherBytes = Base64.decode(parts[0], BASE64_FLAGS)
        val ivBytes = Base64.decode(parts[1], BASE64_FLAGS)
        val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(128, ivBytes))
        val plain = cipher.doFinal(cipherBytes)
        return String(plain, StandardCharsets.UTF_8)
    }

    companion object {
        private const val ANDROID_KEY_STORE = "AndroidKeyStore"
        private const val CIPHER_TRANSFORMATION = "AES/GCM/NoPadding"
        private const val LEGACY_SHARED_PREFS = "WSSecureStorageSharedPreferences"
        private const val LEGACY_KEY_PREFIX = "medbox_"
        private const val DATA_IV_SEPARATOR = '\u0010'
        private const val BASE64_FLAGS = Base64.NO_PADDING or Base64.NO_WRAP

        val MIGRATABLE_KEYS = listOf(
            NativeSecretStore.Keys.AI_API_KEY_LEGACY,
            NativeSecretStore.Keys.AI_LLM_CONFIG,
            NativeSecretStore.Keys.AI_IMAGE_CONFIG,
            NativeSecretStore.Keys.AI_IMAGE_PROFILES,
            NativeSecretStore.Keys.CLOUD_ACCOUNT
        )
    }
}
