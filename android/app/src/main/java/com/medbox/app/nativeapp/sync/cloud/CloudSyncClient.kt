package com.medbox.app.nativeapp.sync.cloud

import com.medbox.app.nativeapp.data.preferences.NativePreferencesStore
import com.medbox.app.nativeapp.data.repository.MedboxJson
import com.medbox.app.nativeapp.data.security.NativeSecretStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.TimeUnit

@Serializable
data class CloudSession(
    val id: String,
    val username: String,
    val publicKey: String,
    val admin: Boolean = false,
    val token: String,
    val key: String,
    val privateKey: String
)

data class CloudSyncPushResult(
    val ok: Boolean,
    val cursor: Long,
    val conflicts: List<String> = emptyList()
)

data class CloudRecordPushResult(
    val conflict: Boolean,
    val rev: Long
)

data class CloudAuthPolicy(
    val allowRegister: Boolean = true,
    val emailVerify: Boolean = true,
    val inviteRequired: Boolean = false
)

data class CloudDeviceInfo(
    val id: String,
    val device: String,
    val lastSeenAt: Long,
    val current: Boolean = false
)

data class CloudSyncPullEntry(
    val key: String,
    val rev: Long,
    val ciphertext: String
)

data class CloudSyncPullResult(
    val cursor: Long,
    val entries: List<CloudSyncPullEntry>,
    val hasMore: Boolean = false
)

class CloudApiException(val httpCode: Int, message: String) : IllegalStateException(message)

/**
 * Pure Kotlin OkHttp client for the Medbox E2EE Cloud Sync & Family Worker API (`https://xiaoyaohe.pages.dev/api/cloud`).
 * Enforces owner-mismatch protection, Keystore-only token/key persistence, and deterministic E2EE payload encryption.
 */
class CloudSyncClient(
    private val preferencesStore: NativePreferencesStore,
    private val secretStore: NativeSecretStore,
    private val baseUrl: String = DEFAULT_CLOUD_API_BASE,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .followRedirects(false)
        .build()
) {
    internal val authChanges = MutableStateFlow(0L)

    internal fun live(session: CloudSession, listener: WebSocketListener): WebSocket {
        val request = Request.Builder().url("${baseUrl.trimEnd('/')}/live")
            .header("Sec-WebSocket-Protocol", "medbox, ${session.token}").build()
        return httpClient.newWebSocket(request, listener)
    }

    fun getStoredSession(): CloudSession? {
        val raw = runCatching { secretStore.get(NativeSecretStore.Keys.CLOUD_ACCOUNT) }.getOrNull() ?: return null
        return runCatching { MedboxJson.decodeFromString<CloudSession>(raw) }.getOrNull()
    }

    suspend fun login(username: String, password: String, deviceName: String): CloudSession {
        val normalized = username.trim().lowercase()
        val prefs = preferencesStore.snapshot()
        if (prefs.cloudOwnerId.isNotBlank() && prefs.cloudOwnerName.isNotBlank() && prefs.cloudOwnerName != normalized) {
            throw CloudApiException(409, OWNER_MISMATCH_MESSAGE)
        }
        val creds = withContext(Dispatchers.Default) { CloudCrypto.deriveCredentials(normalized, password) }
        val token = CloudCrypto.randomSecretBase64Url()
        val deviceId = prefs.cloudDeviceId.ifBlank { UUID.randomUUID().toString() }
        val resp = postJson(
            path = "/auth/login",
            body = JSONObject().apply {
                put("username", normalized)
                put("proof", creds.loginProof)
                put("token", token)
                put("device", deviceName.take(50))
                put("deviceId", deviceId)
            }
        )
        return saveAccount(resp, token, creds.wrappingKey, deviceId)
    }

    suspend fun newTicket(device: String): LoginTicket {
        val id = preferencesStore.snapshot().cloudDeviceId.ifBlank { UUID.randomUUID().toString() }
        return LoginTicket(device, id)
    }

    suspend fun claim(ticket: LoginTicket): CloudSession? {
        ticket.checkTime()
        val response = postJson("/auth/claim", JSONObject()
            .put("device", ticket.device).put("deviceId", ticket.deviceId), ticket.token)
        if (response.optBoolean("pending")) return null
        ticket.checkTime()
        check(getStoredSession() == null) { "本机已登录" }
        return saveAccount(response, ticket.token, ticket.secret, ticket.deviceId)
    }

    suspend fun approve(code: String, username: String) {
        val session = getStoredSession()
        check(session != null && session.username == username) { "账号已变更，请重新扫码" }
        val request = LoginRequest.parse(code)
        val secrets = JSONObject().put("key", session.key).put("privateKey", session.privateKey)
        val body = JSONObject().put("digest", request.digest).put("device", request.device)
            .put("wrapped", CloudCrypto.wrapSecretsJson(request.secret, secrets.toString()))
        if (request.deviceId.isNotEmpty()) body.put("deviceId", request.deviceId)
        postJson("/auth/approve", body, session.token)
    }

    private suspend fun saveAccount(resp: JSONObject, token: String, wrappingKey: String, deviceId: String): CloudSession {
        val prefs = preferencesStore.snapshot()
        val accountObj = resp.optJSONObject("account") ?: resp
        val accountId = accountObj.getString("id")
        if (prefs.cloudOwnerId.isNotBlank() && prefs.cloudOwnerId != accountId) {
            runCatching { postJson("/auth/revoke", JSONObject(), token) }
            throw CloudApiException(409, OWNER_MISMATCH_MESSAGE)
        }
        val wrapped = accountObj.getString("wrapped")
        val unwrapped = JSONObject(CloudCrypto.unwrapSecretsJson(wrappingKey, wrapped))
        val session = CloudSession(
            id = accountId,
            username = accountObj.getString("username"),
            publicKey = accountObj.optString("publicKey", ""),
            admin = accountObj.optBoolean("admin", false) || accountObj.optInt("admin") == 1,
            token = token,
            key = unwrapped.getString("key"),
            privateKey = unwrapped.getString("privateKey")
        )
        secretStore.put(NativeSecretStore.Keys.CLOUD_ACCOUNT, MedboxJson.encodeToString(session))
        if (prefs.cloudOwnerId.isBlank() || prefs.cloudDeviceId.isBlank()) {
            preferencesStore.setCloudIdentity(accountId, session.username.lowercase(), deviceId)
        }
        authChanges.update { it + 1 }
        return session
    }

    suspend fun logout() {
        val session = getStoredSession()
        if (session != null) {
            runCatching { postJson("/auth/revoke", JSONObject(), session.token) }
        }
        secretStore.remove(NativeSecretStore.Keys.CLOUD_ACCOUNT)
        authChanges.update { it + 1 }
    }

    suspend fun fetchAuthPolicy(): CloudAuthPolicy {
        val resp = getJson("/auth/policy")
        return CloudAuthPolicy(
            allowRegister = resp.optBoolean("allowRegister", resp.optInt("allow_register", 1) == 1),
            emailVerify = resp.optBoolean("emailVerify", resp.optInt("email_verify", 1) == 1),
            inviteRequired = resp.optBoolean("inviteRequired", resp.optInt("invite_required", 0) == 1)
        )
    }

    suspend fun sendEmailCode(email: String) {
        postJson("/auth/send-code", JSONObject().put("email", email.trim().lowercase()))
    }

    suspend fun register(
        username: String,
        password: String,
        deviceName: String,
        emailCode: String = "",
        inviteCode: String = ""
    ): CloudSession {
        val normalized = username.trim().lowercase()
        val prefs = preferencesStore.snapshot()
        if (prefs.cloudOwnerId.isNotBlank() && prefs.cloudOwnerName.isNotBlank() && prefs.cloudOwnerName != normalized) {
            throw CloudApiException(409, OWNER_MISMATCH_MESSAGE)
        }
        val creds = withContext(Dispatchers.Default) { CloudCrypto.deriveCredentials(normalized, password) }
        val keyPair = withContext(Dispatchers.Default) { CloudCrypto.generateEcdhP256KeyPair() }
        val masterKey = CloudCrypto.randomSecretBase64Url(32)
        val secrets = JSONObject().put("key", masterKey).put("privateKey", keyPair.privateKeyPkcs8Base64Url)
        val wrapped = CloudCrypto.wrapSecretsJson(creds.wrappingKey, secrets.toString())
        val token = CloudCrypto.randomSecretBase64Url()
        val deviceId = prefs.cloudDeviceId.ifBlank { UUID.randomUUID().toString() }
        val body = JSONObject().apply {
            put("username", normalized)
            put("proof", creds.loginProof)
            put("publicKey", keyPair.publicKeyBase64Url)
            put("wrapped", wrapped)
            put("token", token)
            put("device", deviceName.take(50))
            put("deviceId", deviceId)
            if (emailCode.isNotBlank()) put("code", emailCode.trim())
            if (inviteCode.isNotBlank()) put("invite", inviteCode.trim())
        }
        val resp = postJson("/auth/register", body)
        return saveAccount(resp, token, creds.wrappingKey, deviceId)
    }

    suspend fun listDevices(): List<CloudDeviceInfo> {
        val session = getStoredSession() ?: throw CloudApiException(401, "请先登录云端账号")
        val resp = getJson("/auth/devices", session.token)
        val arr = resp.optJSONArray("devices") ?: resp.optJSONArray("items") ?: JSONArray()
        return buildList {
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                add(
                    CloudDeviceInfo(
                        id = item.optString("id"),
                        device = item.optString("device", "未知设备"),
                        lastSeenAt = item.optLong("seen", item.optLong("lastSeenAt", 0L)),
                        current = item.optBoolean("current", false)
                    )
                )
            }
        }
    }

    suspend fun revokeDevice(sessionId: String) {
        val session = getStoredSession() ?: throw CloudApiException(401, "请先登录云端账号")
        postJson("/auth/revoke", JSONObject().put("id", sessionId), session.token)
    }

    suspend fun pull(cursor: Long = 0L, skipRevs: List<Long> = emptyList(), expected: CloudSession? = null): CloudSyncPullResult {
        val session = checkedSession(expected)
        val resp = postJson(
            path = "/sync/pull",
            body = JSONObject().apply {
                put("cursor", cursor)
                if (skipRevs.isNotEmpty()) {
                    put("skipRevs", JSONArray(skipRevs.take(200)))
                }
            },
            token = session.token
        )
        val arr = resp.optJSONArray("items") ?: resp.getJSONArray("entries")
        val list = mutableListOf<CloudSyncPullEntry>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            list.add(
                CloudSyncPullEntry(
                    key = if (item.has("id")) item.getString("id") else item.getString("key"),
                    rev = item.optLong("rev", 0L),
                    ciphertext = if (item.has("data")) item.getString("data") else item.getString("ciphertext")
                )
            )
        }
        return CloudSyncPullResult(
            cursor = resp.optLong("cursor", cursor),
            entries = list,
            hasMore = resp.optBoolean("more", resp.optBoolean("hasMore", false))
        )
    }

    /**
     * Single-record optimistic concurrency push matching production Worker `cloud/sync.ts` `/sync/push`.
     */
    private fun checkedSession(expected: CloudSession?): CloudSession {
        val current = getStoredSession() ?: throw CloudApiException(401, "请先登录云端账号")
        if (expected != null && expected != current) throw CloudApiException(401, "登录已变更")
        return current
    }

    suspend fun pushRecord(id: String, rev: Long, data: String, expected: CloudSession? = null): CloudRecordPushResult {
        val session = checkedSession(expected)
        val resp = postJson(
            path = "/sync/push",
            body = JSONObject().apply {
                put("id", id)
                put("rev", rev)
                put("data", data)
            },
            token = session.token
        )
        return CloudRecordPushResult(
            conflict = resp.optBoolean("conflict", false),
            rev = resp.optLong("rev", rev)
        )
    }

    suspend fun push(entries: List<Triple<String, Long, String>>): CloudSyncPushResult {
        val session = getStoredSession() ?: throw CloudApiException(401, "请先登录云端账号")
        val arr = JSONArray()
        entries.forEach { (key, baseRev, ciphertext) ->
            arr.put(
                JSONObject().apply {
                    put("key", key)
                    put("baseRev", baseRev)
                    put("ciphertext", ciphertext)
                }
            )
        }
        val resp = postJson(
            path = "/sync/push",
            body = JSONObject().apply { put("entries", arr) },
            token = session.token
        )
        val conflictsArr = resp.optJSONArray("conflicts") ?: JSONArray()
        val conflicts = (0 until conflictsArr.length()).mapNotNull { conflictsArr.optString(it).takeIf(String::isNotBlank) }
        return CloudSyncPushResult(
            ok = resp.optBoolean("ok", true),
            cursor = resp.optLong("cursor", 0L),
            conflicts = conflicts
        )
    }

    suspend fun getJson(path: String, token: String? = null): JSONObject = withContext(Dispatchers.IO) {
        val reqBuilder = Request.Builder()
            .url("${baseUrl.trimEnd('/')}$path")
            .get()
            .header("Accept", "application/json")
        if (!token.isNullOrBlank()) {
            reqBuilder.header("Authorization", "Bearer $token")
        }
        httpClient.newCall(reqBuilder.build()).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            val parsed = runCatching { JSONObject(text) }.getOrNull()
            if (!resp.isSuccessful || parsed == null) {
                val errMsg = parsed?.optString("error")?.takeIf { it.isNotBlank() }
                    ?: when (resp.code) {
                        401 -> "登录已过期，请重新登录"
                        429 -> "请求过于频繁，请稍后再试"
                        else -> "云服务暂时不可用，请稍后重试"
                    }
                throw CloudApiException(resp.code, errMsg)
            }
            parsed
        }
    }

    suspend fun postJson(path: String, body: JSONObject, token: String? = null): JSONObject = withContext(Dispatchers.IO) {
        val reqBuilder = Request.Builder()
            .url("${baseUrl.trimEnd('/')}$path")
            .post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .header("Accept", "application/json")
        if (!token.isNullOrBlank()) {
            reqBuilder.header("Authorization", "Bearer $token")
        }
        httpClient.newCall(reqBuilder.build()).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            val parsed = runCatching { JSONObject(text) }.getOrNull()
            if (!resp.isSuccessful || parsed == null) {
                val errMsg = parsed?.optString("error")?.takeIf { it.isNotBlank() }
                    ?: when (resp.code) {
                        401 -> "登录已过期，请重新登录"
                        429 -> "请求过于频繁，请稍后再试"
                        else -> "云服务暂时不可用，请稍后重试"
                    }
                throw CloudApiException(resp.code, errMsg)
            }
            parsed
        }
    }

    companion object {
        const val DEFAULT_CLOUD_API_BASE = "https://xiaoyaohe.pages.dev/api/cloud"
        const val OWNER_MISMATCH_MESSAGE = "这台设备已绑定其他账号，请登录原账号。"
    }
}
