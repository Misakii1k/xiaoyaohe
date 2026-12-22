package com.medbox.app.nativeapp.data.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.nio.ByteBuffer
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encryption abstraction so unit tests can verify ciphertext isolation and tamper rejection on JVM
 * while production code binds directly to hardware-backed AndroidKeyStore AES-256-GCM keys.
 */
interface SecretCipher {
    fun encrypt(aad: ByteArray, plaintext: ByteArray): ByteArray
    fun decrypt(aad: ByteArray, ciphertext: ByteArray): ByteArray
}

class AndroidKeystoreSecretCipher(
    private val keyAlias: String = DEFAULT_KEY_ALIAS
) : SecretCipher {

    override fun encrypt(aad: ByteArray, plaintext: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
        cipher.updateAAD(aad)
        val iv = cipher.iv
        val encrypted = cipher.doFinal(plaintext)
        return ByteBuffer.allocate(1 + iv.size + encrypted.size)
            .put(iv.size.toByte())
            .put(iv)
            .put(encrypted)
            .array()
    }

    override fun decrypt(aad: ByteArray, ciphertext: ByteArray): ByteArray {
        require(ciphertext.size > 13) { "Malformed secret envelope" }
        val ivLen = ciphertext[0].toInt() and 0xFF
        require(ivLen in 12..16 && ciphertext.size > 1 + ivLen + 16) { "Invalid GCM IV length" }
        val iv = ciphertext.copyOfRange(1, 1 + ivLen)
        val body = ciphertext.copyOfRange(1 + ivLen, ciphertext.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(aad)
        return cipher.doFinal(body)
    }

    private fun getOrCreateSecretKey(): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val existing = ks.getKey(keyAlias, null) as? SecretKey
        if (existing != null) return existing
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    companion object {
        const val DEFAULT_KEY_ALIAS = "com.medbox.app.native_secret_master_v1"
        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
    }
}

/**
 * Hardware-keystore-backed secret vault for AI keys, cloud auth tokens, encryption master keys,
 * and LAN pairing shared secrets.
 *
 * Stored under `noBackupFilesDir` (never included in Android Auto Backup, DataStore, or plaintext Room).
 */
class NativeSecretStore(
    private val vaultDir: File,
    private val cipher: SecretCipher
) {
    constructor(context: Context) : this(
        vaultDir = File(context.applicationContext.noBackupFilesDir, VAULT_DIR_NAME),
        cipher = AndroidKeystoreSecretCipher()
    )

    private val lock = Any()

    fun put(key: String, value: String) {
        validateKey(key)
        synchronized(lock) {
            if (!vaultDir.exists()) {
                vaultDir.mkdirs()
            }
            val aad = aadForKey(key)
            val encrypted = cipher.encrypt(aad, value.toByteArray(Charsets.UTF_8))
            val target = fileForKey(key)
            val temp = File(vaultDir, "${target.name}.tmp")
            temp.writeBytes(encrypted)
            if (target.exists()) {
                target.delete()
            }
            if (!temp.renameTo(target)) {
                target.writeBytes(encrypted)
                temp.delete()
            }
        }
    }

    fun get(key: String): String? {
        validateKey(key)
        synchronized(lock) {
            val target = fileForKey(key)
            if (!target.exists() || !target.isFile) return null
            val bytes = target.readBytes()
            val plaintext = cipher.decrypt(aadForKey(key), bytes)
            return String(plaintext, Charsets.UTF_8)
        }
    }

    fun remove(key: String): Boolean {
        validateKey(key)
        synchronized(lock) {
            val target = fileForKey(key)
            return !target.exists() || target.delete()
        }
    }

    fun contains(key: String): Boolean {
        validateKey(key)
        synchronized(lock) {
            return fileForKey(key).isFile
        }
    }

    fun clearAll() {
        synchronized(lock) {
            vaultDir.listFiles()?.forEach { it.delete() }
        }
    }

    private fun validateKey(key: String) {
        require(key.isNotBlank() && key.length <= 128 && !key.contains('/') && !key.contains('\\')) {
            "Invalid secret key"
        }
    }

    private fun aadForKey(key: String): ByteArray =
        "medbox.native.secret.v1:$key".toByteArray(Charsets.UTF_8)

    private fun fileForKey(key: String): File {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(key.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return File(vaultDir, "$digest.enc")
    }

    object Keys {
        const val AI_API_KEY_LEGACY = "ai-api-key"
        const val AI_LLM_CONFIG = "ai-llm-config-v1"
        const val AI_IMAGE_CONFIG = "ai-image-config-v2"
        const val AI_IMAGE_PROFILES = "ai-image-profiles-v1"
        const val CLOUD_ACCOUNT = "cloud-account-v1"
        const val LAN_KNOWN_PEERS = "lan-known-peers-v1"
        const val LAN_LOCAL_AUTO_IDENTITY = "lan-local-auto-identity-v1"
    }

    companion object {
        private const val VAULT_DIR_NAME = "medbox_secret_vault_v1"
    }
}
