package com.medbox.app.nativeapp.sync.lan

import com.medbox.app.nativeapp.sync.cloud.CloudCrypto
import org.json.JSONObject

data class LanSyncMessageMetadata(
    val sessionId: String,
    val sender: String, // "host" | "joiner"
    val sequence: Long,
    val messageType: String // "join" | "result" | "ack" | "error"
)

/**
 * 100% wire-compatible LAN Sync AES-256-GCM + HKDF-SHA256 envelope crypto matching `src/sync/lan/crypto.ts`.
 */
object LanSyncCrypto {

    const val PROTOCOL_VERSION = 1
    const val SECRET_BYTES = 32
    const val MAX_PLAINTEXT_BYTES = 16 * 1024 * 1024
    private val SESSION_ID_REGEX = Regex("^[A-Za-z0-9_-]{22}$")
    private val VALID_SENDERS = setOf("host", "joiner")
    private val VALID_TYPES = setOf("join", "result", "ack", "error")

    fun createSessionId(): String = CloudCrypto.randomSecretBase64Url(16)

    fun deriveSessionKey(secret: ByteArray, sessionId: String): ByteArray {
        require(secret.size == SECRET_BYTES) { "连接码内容不完整。" }
        require(SESSION_ID_REGEX.matches(sessionId)) { "连接会话标识无效。" }
        return CloudCrypto.hkdfSha256(
            ikm = secret,
            salt = sessionId.toByteArray(Charsets.UTF_8),
            info = "medbox-lan-sync-v1".toByteArray(Charsets.UTF_8),
            lengthBytes = 32
        )
    }

    fun encryptMessage(key: ByteArray, metadata: LanSyncMessageMetadata, payloadJson: String): String {
        validateMetadata(metadata)
        val plainBytes = payloadJson.toByteArray(Charsets.UTF_8)
        require(plainBytes.size <= MAX_PLAINTEXT_BYTES) { "要传送的资料太多，请先减少旧记录后再试。" }
        val aad = buildAad(metadata)
        val (iv, sealed) = CloudCrypto.encryptAesGcmWithAad(key, plainBytes, aad)
        return JSONObject().apply {
            put("kind", "medbox.lan.encrypted")
            put("version", PROTOCOL_VERSION)
            put("sessionId", metadata.sessionId)
            put("sender", metadata.sender)
            put("sequence", metadata.sequence)
            put("messageType", metadata.messageType)
            put("iv", CloudCrypto.base64UrlEncode(iv))
            put("ciphertext", CloudCrypto.base64UrlEncode(sealed))
        }.toString()
    }

    fun decryptMessage(key: ByteArray, rawEnvelope: String, expected: LanSyncMessageMetadata): String {
        validateMetadata(expected)
        val env = JSONObject(rawEnvelope)
        require(env.optString("kind") == "medbox.lan.encrypted") { "收到的资料格式不正确。" }
        require(env.optInt("version", -1) == PROTOCOL_VERSION) { "不支持的局域网同步协议版本。" }
        require(
            env.optString("sessionId") == expected.sessionId &&
                env.optString("sender") == expected.sender &&
                env.optLong("sequence", -1L) == expected.sequence &&
                env.optString("messageType") == expected.messageType
        ) { "连接已经失效，请重新扫码。" }
        val iv = CloudCrypto.base64UrlDecode(env.getString("iv"))
        val ct = CloudCrypto.base64UrlDecode(env.getString("ciphertext"))
        val plain = CloudCrypto.decryptAesGcmWithAad(key, iv, ct, buildAad(expected))
        require(plain.size <= MAX_PLAINTEXT_BYTES) { "收到的资料太多，已停止同步。" }
        return String(plain, Charsets.UTF_8)
    }

    private fun validateMetadata(m: LanSyncMessageMetadata) {
        require(SESSION_ID_REGEX.matches(m.sessionId)) { "Invalid sessionId" }
        require(m.sender in VALID_SENDERS) { "Invalid sender" }
        require(m.sequence > 0L) { "Sequence must be positive" }
        require(m.messageType in VALID_TYPES) { "Invalid messageType" }
    }

    private fun buildAad(m: LanSyncMessageMetadata): ByteArray =
        """["medbox-lan-sync",$PROTOCOL_VERSION,"${m.sessionId}","${m.sender}",${m.sequence},"${m.messageType}"]"""
            .toByteArray(Charsets.UTF_8)
}
