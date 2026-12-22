package com.medbox.app.nativeapp.sync.cloud

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

data class CloudDerivedCredentials(
    val wrappingKey: String,
    val loginProof: String
)

data class CloudKeyPair(
    val publicKeyBase64Url: String,
    val privateKeyPkcs8Base64Url: String
)

/**
 * Wire-compatible E2EE cryptography matching `src/cloud/auth.ts` and `src/cloud/familyData.ts`:
 * - PBKDF2-HMAC-SHA256 (600,000 iterations, salt `"xyh.cloud.v1:" + username`, 256-bit)
 * - AES-256-GCM key wrapping (`base64url(iv).base64url(ciphertextWithTag)`)
 * - ECDH P-256 raw uncompressed 65-byte public key + PKCS#8 private key + SHA-256 shared secret
 * - HKDF-SHA256 (RFC 5869) family message key derivation + AES-256-GCM with AAD `[sender, recipient, kind]`
 */
object CloudCrypto {

    const val PBKDF2_ITERATIONS = 600_000
    private const val GCM_TAG_BITS = 128
    private const val IV_BYTES = 12
    private val rng = SecureRandom()

    fun base64UrlEncode(bytes: ByteArray): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    fun base64UrlDecode(value: String): ByteArray {
        val clean = value.trim()
        require(clean.isNotEmpty()) { "Empty base64url input" }
        return Base64.getUrlDecoder().decode(clean)
    }

    fun randomSecretBase64Url(lengthBytes: Int = 32): String {
        val bytes = ByteArray(lengthBytes)
        rng.nextBytes(bytes)
        return base64UrlEncode(bytes)
    }

    fun sha256Base64Url(text: String): String =
        base64UrlEncode(MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)))

    fun deriveCredentials(
        username: String,
        password: String,
        iterations: Int = PBKDF2_ITERATIONS
    ): CloudDerivedCredentials {
        require(password.length in 10..128) { "密码长度为 10 至 128 位。" }
        val salt = ("xyh.cloud.v1:$username").toByteArray(Charsets.UTF_8)
        val spec = PBEKeySpec(password.toCharArray(), salt, iterations, 256)
        val skf = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val bits = skf.generateSecret(spec).encoded
        val wrapping = base64UrlEncode(bits)
        val proof = sha256Base64Url("login:$wrapping")
        return CloudDerivedCredentials(wrappingKey = wrapping, loginProof = proof)
    }

    fun wrapSecretsJson(wrappingKeyBase64Url: String, plaintextJson: String): String {
        val rawKey = base64UrlDecode(wrappingKeyBase64Url)
        val iv = ByteArray(IV_BYTES).also(rng::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(rawKey, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
        val sealed = cipher.doFinal(plaintextJson.toByteArray(Charsets.UTF_8))
        return "${base64UrlEncode(iv)}.${base64UrlEncode(sealed)}"
    }

    fun unwrapSecretsJson(wrappingKeyBase64Url: String, box: String): String {
        val parts = box.split('.')
        require(parts.size == 2 && parts[0].isNotEmpty() && parts[1].isNotEmpty()) { "密钥格式错误。" }
        val iv = base64UrlDecode(parts[0])
        val ciphertext = base64UrlDecode(parts[1])
        val rawKey = base64UrlDecode(wrappingKeyBase64Url)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(rawKey, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
        return String(cipher.doFinal(ciphertext), Charsets.UTF_8)
    }

    fun encryptAesGcmWithAad(
        rawKey: ByteArray,
        plaintext: ByteArray,
        aad: ByteArray
    ): Pair<ByteArray, ByteArray> {
        val iv = ByteArray(IV_BYTES).also(rng::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(rawKey, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
        if (aad.isNotEmpty()) cipher.updateAAD(aad)
        val sealed = cipher.doFinal(plaintext)
        return iv to sealed
    }

    fun decryptAesGcmWithAad(
        rawKey: ByteArray,
        iv: ByteArray,
        ciphertext: ByteArray,
        aad: ByteArray
    ): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(rawKey, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
        if (aad.isNotEmpty()) cipher.updateAAD(aad)
        return cipher.doFinal(ciphertext)
    }

    /**
     * RFC 5869 HKDF-SHA256 deriving [lengthBytes] bytes.
     */
    fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, lengthBytes: Int = 32): ByteArray {
        val effectiveSalt = if (salt.isEmpty()) ByteArray(32) else salt
        val prk = hmacSha256(effectiveSalt, ikm)
        val out = ByteArray(lengthBytes)
        var t = ByteArray(0)
        var pos = 0
        var counter = 1
        while (pos < lengthBytes) {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(prk, "HmacSHA256"))
            mac.update(t)
            mac.update(info)
            mac.update(counter.toByte())
            t = mac.doFinal()
            val copy = minOf(t.size, lengthBytes - pos)
            System.arraycopy(t, 0, out, pos, copy)
            pos += copy
            counter += 1
        }
        return out
    }

    private fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    fun generateEcdhP256KeyPair(): CloudKeyPair {
        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(ECGenParameterSpec("secp256r1"), rng)
        val pair = kpg.generateKeyPair()
        val pub = pair.public as ECPublicKey
        val rawUncompressed = encodeUncompressedP256PublicKey(pub)
        return CloudKeyPair(
            publicKeyBase64Url = base64UrlEncode(rawUncompressed),
            privateKeyPkcs8Base64Url = base64UrlEncode(pair.private.encoded)
        )
    }

    /**
     * Exact wire parity with WebCrypto `sharedKey(publicKey, privateKey)` in `src/cloud/auth.ts`:
     * imports raw 65-byte uncompressed P-256 point + PKCS#8 private key, derives 256-bit ECDH secret,
     * and hashes with SHA-256.
     */
    fun deriveEcdhSharedKeyBase64Url(remotePublicKeyRawBase64Url: String, localPrivateKeyPkcs8Base64Url: String): String {
        val remoteRaw = base64UrlDecode(remotePublicKeyRawBase64Url)
        val remotePub = decodeUncompressedP256PublicKey(remoteRaw)
        val kf = KeyFactory.getInstance("EC")
        val localPriv = kf.generatePrivate(PKCS8EncodedKeySpec(base64UrlDecode(localPrivateKeyPkcs8Base64Url)))
        val ka = KeyAgreement.getInstance("ECDH")
        ka.init(localPriv)
        ka.doPhase(remotePub, true)
        val sharedBits = ka.generateSecret()
        return base64UrlEncode(MessageDigest.getInstance("SHA-256").digest(sharedBits))
    }

    fun sealFamilyPayload(
        sharedKeyBase64Url: String,
        familyId: String,
        senderId: String,
        recipientId: String,
        kind: String,
        payloadJson: String
    ): String {
        val aesKey = hkdfSha256(
            ikm = base64UrlDecode(sharedKeyBase64Url),
            salt = familyId.toByteArray(Charsets.UTF_8),
            info = "medbox.family.v1".toByteArray(Charsets.UTF_8),
            lengthBytes = 32
        )
        val aad = buildFamilyAad(senderId, recipientId, kind)
        val (iv, sealed) = encryptAesGcmWithAad(aesKey, payloadJson.toByteArray(Charsets.UTF_8), aad)
        val packed = ByteArray(iv.size + sealed.size)
        System.arraycopy(iv, 0, packed, 0, iv.size)
        System.arraycopy(sealed, 0, packed, iv.size, sealed.size)
        return base64UrlEncode(packed)
    }

    fun openFamilyPayload(
        sharedKeyBase64Url: String,
        familyId: String,
        senderId: String,
        recipientId: String,
        kind: String,
        packedBase64Url: String
    ): String {
        val packed = base64UrlDecode(packedBase64Url)
        require(packed.size > IV_BYTES + 16) { "Malformed family cipher box" }
        val iv = packed.copyOfRange(0, IV_BYTES)
        val sealed = packed.copyOfRange(IV_BYTES, packed.size)
        val aesKey = hkdfSha256(
            ikm = base64UrlDecode(sharedKeyBase64Url),
            salt = familyId.toByteArray(Charsets.UTF_8),
            info = "medbox.family.v1".toByteArray(Charsets.UTF_8),
            lengthBytes = 32
        )
        val aad = buildFamilyAad(senderId, recipientId, kind)
        return String(decryptAesGcmWithAad(aesKey, iv, sealed, aad), Charsets.UTF_8)
    }

    /**
     * Wire-compatible record ID matching `src/cloud/syncEngine.ts`:
     * `sha256Hex(JSON.stringify([kind, docId]))` -> 64-char lowercase hex.
     */
    fun computeCloudRecordId(kind: String, docId: String): String {
        val canonical = buildJsonStringArray(listOf(kind, docId))
        val digest = MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    /**
     * Wire-compatible E2EE sync record encryption matching `src/cloud/syncEngine.ts`:
     * - AAD: `JSON.stringify(["medbox.sync.v1", accountId, recordId])`
     * - GZIP compresses UTF-8 payloads > 2048 bytes
     * - Returns unpadded base64url(12-byte IV || AES-256-GCM ciphertext+tag)
     */
    fun sealSyncRecord(
        accountKeyBase64Url: String,
        accountId: String,
        recordId: String,
        plaintextJson: String
    ): String {
        val rawKey = base64UrlDecode(accountKeyBase64Url)
        val rawUtf8 = plaintextJson.toByteArray(Charsets.UTF_8)
        val payloadBytes = if (rawUtf8.size > 2048) {
            ByteArrayOutputStream().use { bos ->
                GZIPOutputStream(bos).use { gzip -> gzip.write(rawUtf8) }
                bos.toByteArray()
            }
        } else {
            rawUtf8
        }
        val aad = buildJsonStringArray(listOf("medbox.sync.v1", accountId, recordId)).toByteArray(Charsets.UTF_8)
        val (iv, sealed) = encryptAesGcmWithAad(rawKey, payloadBytes, aad)
        val packed = ByteArray(iv.size + sealed.size)
        System.arraycopy(iv, 0, packed, 0, iv.size)
        System.arraycopy(sealed, 0, packed, iv.size, sealed.size)
        require(packed.size <= 14_900_000) { "单次上传超过 20 MB，请先减少照片或对话数量" }
        return base64UrlEncode(packed)
    }

    /**
     * Wire-compatible E2EE sync record decryption matching `src/cloud/syncEngine.ts`.
     * Automatically gunzips payloads starting with the GZIP magic bytes `0x1f 0x8b`.
     */
    fun openSyncRecord(
        accountKeyBase64Url: String,
        accountId: String,
        recordId: String,
        packedBase64Url: String
    ): String {
        val packed = base64UrlDecode(packedBase64Url)
        require(packed.size > IV_BYTES + 16) { "同步密文格式无效" }
        val iv = packed.copyOfRange(0, IV_BYTES)
        val sealed = packed.copyOfRange(IV_BYTES, packed.size)
        val rawKey = base64UrlDecode(accountKeyBase64Url)
        val aad = buildJsonStringArray(listOf("medbox.sync.v1", accountId, recordId)).toByteArray(Charsets.UTF_8)
        val plain = decryptAesGcmWithAad(rawKey, iv, sealed, aad)
        val uncompressed = if (plain.size >= 2 && plain[0] == 0x1f.toByte() && plain[1] == 0x8b.toByte()) {
            GZIPInputStream(ByteArrayInputStream(plain)).use { it.readBytes() }
        } else {
            plain
        }
        return String(uncompressed, Charsets.UTF_8)
    }

    private fun buildFamilyAad(sender: String, recipient: String, kind: String): ByteArray =
        buildJsonStringArray(listOf(sender, recipient, kind)).toByteArray(Charsets.UTF_8)

    private fun buildJsonStringArray(items: List<String>): String {
        val escaped = items.joinToString(",") { s ->
            "\"${s.replace("\\", "\\\\").replace("\"", "\\\"")}\""
        }
        return "[$escaped]"
    }

    private fun encodeUncompressedP256PublicKey(pub: ECPublicKey): ByteArray {
        val x = toUnsignedFixed32(pub.w.affineX)
        val y = toUnsignedFixed32(pub.w.affineY)
        return ByteArray(65).apply {
            this[0] = 0x04
            System.arraycopy(x, 0, this, 1, 32)
            System.arraycopy(y, 0, this, 33, 32)
        }
    }

    private fun decodeUncompressedP256PublicKey(raw: ByteArray): ECPublicKey {
        require(raw.size == 65 && raw[0] == 0x04.toByte()) { "Expected 65-byte uncompressed P-256 public key" }
        val x = BigInteger(1, raw.copyOfRange(1, 33))
        val y = BigInteger(1, raw.copyOfRange(33, 65))
        val params = AlgorithmParameters.getInstance("EC").apply {
            init(ECGenParameterSpec("secp256r1"))
        }.getParameterSpec(ECParameterSpec::class.java)
        val spec = ECPublicKeySpec(ECPoint(x, y), params)
        return KeyFactory.getInstance("EC").generatePublic(spec) as ECPublicKey
    }

    private fun toUnsignedFixed32(bi: BigInteger): ByteArray {
        val bytes = bi.toByteArray()
        val out = ByteArray(32)
        if (bytes.size >= 32) {
            System.arraycopy(bytes, bytes.size - 32, out, 0, 32)
        } else {
            System.arraycopy(bytes, 0, out, 32 - bytes.size, bytes.size)
        }
        return out
    }
}
