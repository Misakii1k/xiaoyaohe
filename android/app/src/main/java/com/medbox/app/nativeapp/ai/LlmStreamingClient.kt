package com.medbox.app.nativeapp.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

data class LlmChatMessage(
    val role: String, // "system" | "user" | "assistant" | "tool"
    val content: String,
    val imageDataUrls: List<String> = emptyList(),
    val toolCallId: String? = null,
    val toolName: String? = null
)

data class LlmToolCallRequest(
    val id: String,
    val name: String,
    val argumentsJson: String
)

data class LlmStreamResult(
    val content: String,
    val reasoning: String,
    val toolCalls: List<LlmToolCallRequest>
)

sealed interface LlmStreamEvent {
    data class ContentDelta(val delta: String) : LlmStreamEvent
    data class ReasoningDelta(val delta: String) : LlmStreamEvent
}

class LlmClientException(val httpCode: Int?, message: String) : IllegalStateException(message)

/**
 * Dual-protocol OpenAI-compatible streaming client supporting BOTH:
 * - Chat Completions SSE (`/chat/completions`)
 * - Responses API SSE (`/responses`)
 * with multimodal image attachments (up to 9), reasoning deltas, tool call assembly, and coroutine cancellation.
 */
class LlmStreamingClient(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(45, TimeUnit.SECONDS)
        .build()
) {
    suspend fun streamChat(
        baseUrl: String,
        apiKey: String,
        model: String,
        messages: List<LlmChatMessage>,
        tools: JSONArray,
        useResponsesApi: Boolean = false,
        onEvent: (LlmStreamEvent) -> Unit
    ): LlmStreamResult = withContext(Dispatchers.IO) {
        val cleanBase = baseUrl.trim().trimEnd('/')
        require(cleanBase.startsWith("http://") || cleanBase.startsWith("https://")) {
            "请先在 AI 设置中填写有效的接口地址"
        }
        require(apiKey.isNotBlank()) { "请先在 AI 设置中配置 API Key" }
        require(model.isNotBlank()) { "请先在 AI 设置中填写模型名称" }

        val endpoint = if (useResponsesApi) {
            if (cleanBase.endsWith("/responses")) cleanBase else "$cleanBase/responses"
        } else {
            if (cleanBase.endsWith("/chat/completions")) cleanBase else "$cleanBase/chat/completions"
        }

        val payload = if (useResponsesApi) {
            buildResponsesPayload(model, messages, tools)
        } else {
            buildChatCompletionsPayload(model, messages, tools)
        }

        val request = Request.Builder()
            .url(endpoint)
            .header("Authorization", "Bearer $apiKey")
            .header("Accept", "text/event-stream, application/json")
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        val call = httpClient.newCall(request)
        try {
            call.execute().use { resp ->
                if (!resp.isSuccessful) {
                    val errText = resp.body?.string().orEmpty().take(240)
                    val friendly = when (resp.code) {
                        401, 403 -> "模型密钥无效或权限不足（${resp.code}），请在 AI 设置核对密钥。"
                        429 -> "模型请求频率受限（429），请稍后再试。"
                        in 500..599 -> "模型服务暂时不可用（${resp.code}），请稍后重试。"
                        else -> "模型请求失败（${resp.code}）：$errText"
                    }
                    throw LlmClientException(resp.code, friendly)
                }

                val body = resp.body ?: throw LlmClientException(resp.code, "模型返回空响应")
                val contentType = resp.header("Content-Type").orEmpty().lowercase()

                if ("text/event-stream" in contentType) {
                    parseSseStream(BufferedReader(InputStreamReader(body.byteStream(), Charsets.UTF_8)), onEvent)
                } else {
                    parseSingleJsonResponse(body.string(), onEvent)
                }
            }
        } catch (err: LlmClientException) {
            throw err
        } catch (err: Throwable) {
            if (call.isCanceled()) throw err
            throw LlmClientException(null, "无法连接模型服务，请检查网络或接口地址。")
        }
    }

    internal suspend fun parseSseStream(
        reader: BufferedReader,
        onEvent: (LlmStreamEvent) -> Unit
    ): LlmStreamResult {
        val contentBuf = StringBuilder()
        val reasoningBuf = StringBuilder()
        val toolCallBuilders = LinkedHashMap<String, ToolCallBuilder>()

        reader.useLines { lines ->
            for (rawLine in lines) {
                coroutineContext.ensureActive()
                val line = rawLine.trim()
                if (!line.startsWith("data:")) continue
                val data = line.removePrefix("data:").trim()
                if (data.isEmpty() || data == "[DONE]") continue
                val json = runCatching { JSONObject(data) }.getOrNull() ?: continue

                // 1) OpenAI Responses API SSE format
                val eventType = json.optString("type")
                when (eventType) {
                    "response.output_text.delta" -> {
                        val delta = json.optString("delta")
                        if (delta.isNotEmpty()) {
                            contentBuf.append(delta)
                            onEvent(LlmStreamEvent.ContentDelta(delta))
                        }
                        continue
                    }
                    "response.reasoning_summary_text.delta" -> {
                        val delta = json.optString("delta")
                        if (delta.isNotEmpty()) {
                            reasoningBuf.append(delta)
                            onEvent(LlmStreamEvent.ReasoningDelta(delta))
                        }
                        continue
                    }
                    "response.output_item.added" -> {
                        val item = json.optJSONObject("item")
                        if (item?.optString("type") == "function_call") {
                            val callId = item.optString("call_id", item.optString("id", "call_${toolCallBuilders.size}"))
                            toolCallBuilders[callId] = ToolCallBuilder(callId, item.optString("name"))
                        }
                        continue
                    }
                    "response.function_call_arguments.delta" -> {
                        val callId = json.optString("item_id", toolCallBuilders.keys.lastOrNull().orEmpty())
                        val b = toolCallBuilders[callId] ?: toolCallBuilders.values.lastOrNull()
                        b?.args?.append(json.optString("delta"))
                        continue
                    }
                    "response.completed" -> {
                        break
                    }
                    "response.failed" -> {
                        val errMsg = json.optJSONObject("response")
                            ?.optJSONObject("error")
                            ?.optString("message")
                            ?.takeIf { it.isNotBlank() }
                            ?: "模型生成失败，请稍后重试"
                        throw LlmClientException(null, errMsg)
                    }
                }

                // 2) OpenAI Chat Completions SSE format
                val choices = json.optJSONArray("choices") ?: continue
                val choice0 = choices.optJSONObject(0) ?: continue
                val delta = choice0.optJSONObject("delta") ?: continue

                val rDelta = delta.optString("reasoning_content").ifEmpty { delta.optString("reasoning") }
                if (rDelta.isNotEmpty()) {
                    reasoningBuf.append(rDelta)
                    onEvent(LlmStreamEvent.ReasoningDelta(rDelta))
                }
                val cDelta = delta.optString("content")
                if (cDelta.isNotEmpty()) {
                    contentBuf.append(cDelta)
                    onEvent(LlmStreamEvent.ContentDelta(cDelta))
                }
                val tcArr = delta.optJSONArray("tool_calls")
                if (tcArr != null) {
                    for (i in 0 until tcArr.length()) {
                        val tc = tcArr.optJSONObject(i) ?: continue
                        val key = tc.optInt("index", i).toString()
                        val b = toolCallBuilders.getOrPut(key) {
                            ToolCallBuilder(tc.optString("id", "call_$key"), "")
                        }
                        val id = tc.optString("id")
                        if (id.isNotEmpty()) b.id = id
                        val fn = tc.optJSONObject("function")
                        if (fn != null) {
                            val name = fn.optString("name")
                            if (name.isNotEmpty()) b.name += name
                            val argDelta = fn.optString("arguments")
                            if (argDelta.isNotEmpty()) b.args.append(argDelta)
                        }
                    }
                }
            }
        }

        return LlmStreamResult(
            content = contentBuf.toString(),
            reasoning = reasoningBuf.toString(),
            toolCalls = toolCallBuilders.values.filter { it.name.isNotBlank() }.map {
                LlmToolCallRequest(it.id, it.name, it.args.toString().ifBlank { "{}" })
            }
        )
    }

    private fun parseSingleJsonResponse(raw: String, onEvent: (LlmStreamEvent) -> Unit): LlmStreamResult {
        val json = JSONObject(raw)
        val contentBuf = StringBuilder()
        val reasoningBuf = StringBuilder()
        val calls = mutableListOf<LlmToolCallRequest>()

        // Chat Completions non-stream fallback
        val msg = json.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")
        if (msg != null) {
            val content = msg.optString("content")
            if (content.isNotEmpty()) {
                contentBuf.append(content)
                onEvent(LlmStreamEvent.ContentDelta(content))
            }
            val reasoning = msg.optString("reasoning_content")
            if (reasoning.isNotEmpty()) {
                reasoningBuf.append(reasoning)
                onEvent(LlmStreamEvent.ReasoningDelta(reasoning))
            }
            val tcArr = msg.optJSONArray("tool_calls")
            if (tcArr != null) {
                for (i in 0 until tcArr.length()) {
                    val tc = tcArr.optJSONObject(i) ?: continue
                    val fn = tc.optJSONObject("function") ?: continue
                    calls.add(
                        LlmToolCallRequest(
                            id = tc.optString("id", "call_$i"),
                            name = fn.optString("name"),
                            argumentsJson = fn.optString("arguments", "{}")
                        )
                    )
                }
            }
            return LlmStreamResult(contentBuf.toString(), reasoningBuf.toString(), calls)
        }

        // Responses API non-stream fallback
        val outputText = json.optString("output_text")
        if (outputText.isNotEmpty()) {
            contentBuf.append(outputText)
            onEvent(LlmStreamEvent.ContentDelta(outputText))
        }
        return LlmStreamResult(contentBuf.toString(), reasoningBuf.toString(), calls)
    }

    private fun buildChatCompletionsPayload(model: String, messages: List<LlmChatMessage>, tools: JSONArray): JSONObject {
        val msgArr = JSONArray()
        for (m in messages) {
            val obj = JSONObject().put("role", m.role)
            if (m.imageDataUrls.isNotEmpty()) {
                val parts = JSONArray().put(JSONObject().put("type", "text").put("text", m.content))
                m.imageDataUrls.take(9).forEach { url ->
                    parts.put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", url)))
                }
                obj.put("content", parts)
            } else {
                obj.put("content", m.content)
            }
            if (!m.toolCallId.isNullOrBlank()) obj.put("tool_call_id", m.toolCallId)
            if (!m.toolName.isNullOrBlank()) obj.put("name", m.toolName)
            msgArr.put(obj)
        }
        return JSONObject().apply {
            put("model", model)
            put("stream", true)
            put("messages", msgArr)
            if (tools.length() > 0) put("tools", tools)
        }
    }

    internal fun buildResponsesPayload(model: String, messages: List<LlmChatMessage>, tools: JSONArray): JSONObject {
        val inputArr = JSONArray()
        for (m in messages) {
            if (m.role == "tool" && !m.toolCallId.isNullOrBlank()) {
                inputArr.put(
                    JSONObject().apply {
                        put("type", "function_call_output")
                        put("call_id", m.toolCallId)
                        put("output", m.content)
                    }
                )
                continue
            }
            val obj = JSONObject().put("role", m.role)
            if (m.imageDataUrls.isNotEmpty()) {
                val parts = JSONArray()
                if (m.content.isNotEmpty()) {
                    parts.put(JSONObject().put("type", "input_text").put("text", m.content))
                }
                m.imageDataUrls.take(9).forEach { url ->
                    parts.put(JSONObject().put("type", "input_image").put("image_url", url))
                }
                obj.put("content", parts)
            } else {
                obj.put("content", m.content)
            }
            inputArr.put(obj)
        }
        val flatTools = flattenToolsForResponses(tools)
        return JSONObject().apply {
            put("model", model)
            put("stream", true)
            put("input", inputArr)
            if (flatTools.length() > 0) put("tools", flatTools)
        }
    }

    private fun flattenToolsForResponses(tools: JSONArray): JSONArray {
        val out = JSONArray()
        for (i in 0 until tools.length()) {
            val item = tools.optJSONObject(i) ?: continue
            val fn = item.optJSONObject("function")
            if (fn != null) {
                out.put(
                    JSONObject().apply {
                        put("type", item.optString("type", "function"))
                        put("name", fn.optString("name"))
                        val desc = fn.optString("description")
                        if (desc.isNotEmpty()) put("description", desc)
                        fn.optJSONObject("parameters")?.let { put("parameters", it) }
                    }
                )
            } else {
                out.put(item)
            }
        }
        return out
    }

    private class ToolCallBuilder(var id: String, var name: String) {
        val args = StringBuilder()
    }
}
