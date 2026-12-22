package com.medbox.app.nativeapp.ui.settings

import com.medbox.app.nativeapp.ai.ReasoningEffort
import com.medbox.app.nativeapp.data.repository.MedboxJson
import com.medbox.app.nativeapp.data.security.NativeSecretStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.TimeUnit

enum class AiTask { Chat, Vision, Enhance }

data class AiProvider(
    val id: String, val label: String, val baseUrl: String, val hasKey: Boolean,
    val defaultModel: String = ""
)

@Serializable
data class AiRoute(val providerId: String, val model: String, val reasoningEffort: ReasoningEffort = ReasoningEffort.Default)

data class AiProviderState(
    val providers: List<AiProvider> = emptyList(),
    val routes: Map<AiTask, AiRoute> = emptyMap()
)

@Serializable
private class SavedProvider(
    val id: String, val label: String, val baseUrl: String, val apiKey: String,
    val defaultModel: String = ""
) {
    fun summary() = AiProvider(id, label, baseUrl, apiKey.isNotBlank(), defaultModel)
}

@Serializable
private data class ProviderVault(
    val providers: List<SavedProvider> = emptyList(),
    val routes: Map<AiTask, AiRoute> = emptyMap()
)

/** Keep credentials and routing together. UI state only gets public summaries. */
class AiProviders(
    private val store: NativeSecretStore,
    private val client: OkHttpClient = modelClient
) {
    companion object {
        const val STORAGE_KEY = "ai-providers-v2"
        private const val MAX_BYTES = 2L * 1024 * 1024
        private val modelClient by lazy { OkHttpClient() }
        private val suffix = Regex("/(?:chat/completions|responses|images/(?:generations|edits)|models)$")
        private fun root(url: String) = url.replace(suffix, "")

        private fun normalize(input: String): String {
            val raw = input.trim().trim('"', '\'').trim()
            val url = raw.toHttpUrlOrNull()
            require(url != null && url.isHttps && url.username.isEmpty() && url.password.isEmpty() &&
                url.query == null && url.fragment == null && raw.none { it.isWhitespace() || it.isISOControl() } &&
                raw.length <= 2048) { "请填写不含凭据和参数的 HTTPS 地址" }
            val clean = url.toString().trimEnd('/')
            return if (clean.endsWith("/responses") || clean.endsWith("/chat/completions")) clean else root(clean)
        }

        private fun modelValid(value: String) = value.isNotBlank() && value.length <= 256 &&
            value.none { it.isISOControl() }

        private fun validKey(value: String) = value.isNotEmpty() && value.all { it.code in 33..126 }
    }

    // Synchronize the complete read-modify-write, including callers with different repository instances.
    private fun load(): ProviderVault = try {
        store.get(STORAGE_KEY)?.let { MedboxJson.decodeFromString<ProviderVault>(it) } ?: legacyVault()
    } catch (_: Exception) {
        throw IllegalStateException("无法读取服务商设置")
    }

    private fun save(vault: ProviderVault) {
        try {
            store.put(STORAGE_KEY, MedboxJson.encodeToString(vault))
        } catch (_: Exception) {
            throw IllegalStateException("无法保存服务商设置")
        }
    }

    fun read(): AiProviderState = synchronized(store) {
        val vault = load()
        AiProviderState(vault.providers.map { it.summary() }, vault.routes)
    }

    fun resolve(task: AiTask): SecureAiLlmConfig? = synchronized(store) {
        val vault = load()
        val route = vault.routes[task] ?: return@synchronized null
        val item = vault.providers.find { it.id == route.providerId } ?: return@synchronized null
        if (!validKey(item.apiKey) || !modelValid(route.model)) return@synchronized null
        val url = normalize(item.baseUrl)
        SecureAiLlmConfig(item.label, if (task == AiTask.Enhance) root(url) else url, route.model, item.apiKey,
            if (task == AiTask.Chat) route.reasoningEffort else ReasoningEffort.Default)
    }

    private fun keyFor(item: SavedProvider?, normalized: String, key: String): String {
        if (key.isBlank() && item != null) {
            require(item.baseUrl == normalized) { "更换地址请重新填写密钥" }
        }
        val value = key.trim().ifBlank { item?.apiKey.orEmpty() }
        require(validKey(value)) { "请填写有效密钥" }
        return value
    }

    fun upsert(id: String?, label: String, baseUrl: String, apiKey: String, chatModel: String = "",
        reasoningEffort: ReasoningEffort = ReasoningEffort.Default): AiProvider = synchronized(store) {
        val vault = load()
        val old = vault.providers.find { it.id == id }
        require(id.isNullOrBlank() || old != null) { "服务商已移除" }
        require(old != null || vault.providers.size < 8) { "最多添加 8 家服务商" }
        val url = normalize(baseUrl)
        val name = label.trim().ifBlank { requireNotNull(url.toHttpUrlOrNull()).host }
        require(name.length <= 128 && name.none { it.isISOControl() }) { "请检查服务商名称" }
        val chat = chatModel.trim()
        require(chat.isEmpty() || modelValid(chat)) { "请检查模型名称" }
        val item = SavedProvider(
            old?.id ?: UUID.randomUUID().toString(), name, url, keyFor(old, url, apiKey),
            chat.ifBlank { old?.takeIf { it.baseUrl == url }?.defaultModel.orEmpty() }
        )
        val next = if (old == null) vault.providers + item else vault.providers.map { if (it.id == id) item else it }
        var routes = if (old != null && old.baseUrl != url) vault.routes.filterValues { it.providerId != id } else vault.routes
        if (chat.isNotEmpty()) routes = routes + (AiTask.Chat to AiRoute(item.id, chat, reasoningEffort))
        save(ProviderVault(next, routes))
        item.summary()
    }

    fun remove(id: String) = synchronized(store) {
        val vault = load()
        save(ProviderVault(vault.providers.filterNot { it.id == id }, vault.routes.filterValues { it.providerId != id }))
    }

    fun select(task: AiTask, providerId: String, model: String,
        reasoningEffort: ReasoningEffort = ReasoningEffort.Default) = synchronized(store) {
        val vault = load()
        val provider = vault.providers.find { it.id == providerId }
        require(provider != null && validKey(provider.apiKey)) { "请先保存服务商和密钥" }
        val name = model.trim()
        require(modelValid(name)) { "请填写模型名称" }
        val effort = if (task == AiTask.Chat) reasoningEffort else ReasoningEffort.Default
        save(vault.copy(routes = vault.routes + (task to AiRoute(providerId, name, effort))))
    }

    fun clear(task: AiTask) = synchronized(store) {
        val vault = load()
        save(vault.copy(routes = vault.routes - task))
    }

    suspend fun listModels(id: String?, baseUrl: String, apiKey: String): List<String> = withContext(Dispatchers.IO) {
        val url = normalize(baseUrl)
        val key = keyFor(if (id.isNullOrBlank()) null else synchronized(store) {
            load().providers.find { it.id == id }
        }, url, apiKey)
        val request = Request.Builder().url(root(url) + "/models")
            .header("Authorization", "Bearer $key").header("Accept", "application/json").build()
        try {
            client.newBuilder().followRedirects(false).followSslRedirects(false)
                .callTimeout(20, TimeUnit.SECONDS).build().newCall(request).execute().use { response ->
                    if (!response.isSuccessful) throw ModelListFailure(when (response.code) {
                        401, 403 -> "请检查服务地址和密钥"
                        429 -> "请求过于频繁，请稍后再试"
                        else -> "无法获取模型列表，可手动填写"
                    })
                    val body = response.body ?: throw ModelListFailure("未返回模型列表")
                    val source = body.source()
                    if (body.contentLength() > MAX_BYTES || source.request(MAX_BYTES + 1)) {
                        throw ModelListFailure("模型列表过大，请手动填写")
                    }
                    val data = JSONObject(source.readUtf8()).getJSONArray("data")
                    (0 until data.length()).mapNotNull { index ->
                        val name = data.optJSONObject(index)?.opt("id") as? String
                        name?.trim()?.takeIf { modelValid(it) && key !in it }
                    }.distinct().sorted()
                }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: ModelListFailure) {
            throw error
        } catch (_: Exception) {
            // Never surface network exception details or upstream bodies containing credentials.
            throw ModelListFailure("无法获取模型列表，可手动填写")
        }
    }

    private class ModelListFailure(message: String) : IllegalStateException(message)

    // Read the original Android record and the Web profiles without rewriting them.
    // A saved v2 vault, even when empty, always takes precedence.
    private fun legacyVault(): ProviderVault {
        val providers = mutableListOf<SavedProvider>()
        val routes = mutableMapOf<AiTask, AiRoute>()
        fun imported(obj: JSONObject, id: String, image: Boolean): SavedProvider? {
            val raw = obj.optString("baseUrl")
            val url = runCatching { normalize(raw) }.getOrNull() ?: return null
            val endpoint = if (!image && obj.optString("protocol") == "responses") root(url) + "/responses" else url
            val label = listOf("label", "name", "provider").firstNotNullOfOrNull {
                obj.optString(it).trim().takeIf(String::isNotBlank)
            } ?: requireNotNull(url.toHttpUrlOrNull()).host
            val key = (obj.opt("apiKey") as? String).orEmpty().trim().takeIf(::validKey).orEmpty()
            val model = obj.optString("model").trim().takeIf(::modelValid) ?: if (image) "gpt-image-1" else "gpt-4o-mini"
            return SavedProvider(id, label, endpoint, key, model).also { providers.add(it) }
        }
        fun json(key: String): JSONObject? = store.get(key)?.let { runCatching { JSONObject(it) }.getOrNull() }
        val llm = json(NativeSecretStore.Keys.AI_LLM_CONFIG)
        val entries = llm?.optJSONArray("providers")
        var active: SavedProvider? = null
        if (entries != null) {
            for (i in 0 until entries.length()) {
                val obj = entries.optJSONObject(i) ?: continue
                val provider = imported(obj, "legacy-llm-$i", false) ?: continue
                if (active == null && (llm.optString("activeId").isBlank() || obj.optString("id") == llm.optString("activeId"))) active = provider
            }
        } else if (llm != null) active = imported(llm, "legacy-llm-0", false)
        active?.takeIf { it.apiKey.isNotBlank() }?.let {
            routes[AiTask.Chat] = AiRoute(it.id, it.defaultModel)
            routes[AiTask.Vision] = AiRoute(it.id, it.defaultModel)
        }

        val profiles = store.get(NativeSecretStore.Keys.AI_IMAGE_PROFILES)?.let {
            runCatching { JSONArray(it) }.getOrNull()
        }
        if (profiles != null) for (i in 0 until profiles.length()) {
            val obj = profiles.optJSONObject(i) ?: continue
            imported(obj, "legacy-profile-$i", true)
        }
        json(NativeSecretStore.Keys.AI_IMAGE_CONFIG)?.let { image ->
            val raw = image.optString("baseUrl")
            val key = image.optString("apiKey")
            val model = image.optString("model").trim().takeIf(::modelValid) ?: "gpt-image-1"
            val target = if (raw.isBlank() && key.isBlank()) active else {
                val url = runCatching { normalize(raw) }.getOrNull()
                providers.firstOrNull { it.baseUrl == url && it.apiKey == key && it.defaultModel == model }
                    ?: imported(image, "legacy-image", true)
            }
            if (image.optBoolean("enabled", true) && target != null && target.apiKey.isNotBlank()) {
                routes[AiTask.Enhance] = AiRoute(target.id, model)
            }
        }
        return ProviderVault(providers, routes)
    }
}
