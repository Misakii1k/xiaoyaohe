package com.medbox.app.nativeapp.sync.cloud

import com.medbox.app.nativeapp.data.preferences.NativePreferencesStore
import com.medbox.app.nativeapp.data.repository.MedboxJson
import com.medbox.app.nativeapp.data.security.NativeSecretStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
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
        val creds = CloudCrypto.deriveCredentials(normalized, password)
        val deviceId = prefs.cloudDeviceId.ifBlank { UUID.randomUUID().toString() }
        val resp = postJson(
            path = "/auth/login",
            body = JSONObject().apply {
                put("username", normalized)
                put("proof", creds.loginProof)
                put("device", deviceName.take(50))
                put("deviceId", deviceId)
            }
        )
        val token = resp.getString("token")
        val accountObj = resp.optJSONObject("account") ?: resp
        val accountId = accountObj.getString("id")
        if (prefs.cloudOwnerId.isNotBlank() && prefs.cloudOwnerId != accountId) {
            runCatching { postJson("/auth/revoke", JSONObject(), token) }
            throw CloudApiException(409, OWNER_MISMATCH_MESSAGE)
        }
        val wrapped = accountObj.getString("wrapped")
        val unwrapped = JSONObject(CloudCrypto.unwrapSecretsJson(creds.wrappingKey, wrapped))
        val session = CloudSession(
            id = accountId,
            username = accountObj.optString("username", normalized),
            publicKey = accountObj.optString("publicKey", ""),
            admin = accountObj.optBoolean("admin", false),
            token = token,
            key = unwrapped.getString("key"),
            privateKey = unwrapped.getString("privateKey")
        )
        secretStore.put(NativeSecretStore.Keys.CLOUD_ACCOUNT, MedboxJson.encodeToString(session))
        if (prefs.cloudOwnerId.isBlank()) {
            preferencesStore.setCloudIdentity(accountId, session.username.lowercase(), deviceId)
        }
        return session
    }

    suspend fun logout() {
        val session = getStoredSession()
        if (session != null) {
            runCatching { postJson("/auth/revoke", JSONObject(), session.token) }
        }
        secretStore.remove(NativeSecretStore.Keys.CLOUD_ACCOUNT)
    }

    suspend fun pull(cursor: Long = 0L): CloudSyncPullResult {
        val session = getStoredSession() ?: throw CloudApiException(401, "请先登录云端账号")
        val resp = postJson(
            path = "/sync/pull",
            body = JSONObject().apply { put("cursor", cursor) },
            token = session.token
        )
        val arr = resp.optJSONArray("entries") ?: JSONArray()
        val list = mutableListOf<CloudSyncPullEntry>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            list.add(
                CloudSyncPullEntry(
                    key = item.getString("key"),
                    rev = item.optLong("rev", 0L),
                    ciphertext = item.optString("ciphertext", "")
                )
            )
        }
        return CloudSyncPullResult(
            cursor = resp.optLong("cursor", cursor),
            entries = list,
            hasMore = resp.optBoolean("hasMore", false)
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
                        else -> "云服务暂时不可用（${resp.code}），请稍后重试"
                    }
                throw CloudApiException(resp.code, errMsg)
            }
            parsed
        }
    }

    companion object {
        const val DEFAULT_CLOUD_API_BASE = "https://xiaoyaohe.pages.dev/api/cloud"
        const val OWNER_MISMATCH_MESSAGE = "本机药箱已关联其他账号。请登录原账号，或使用另一台设备。"
    }
}
