package com.medbox.app.nativeapp.ai

import com.medbox.app.nativeapp.ui.settings.SecureAiLlmConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.toByteString
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal class PhotoEditFailure(val hint: String) : IOException(hint)

/** Only reference-image requests. Never substitute a text-only generated medicine package. */
internal class PackagePhotoClient(http: OkHttpClient = OkHttpClient()) {
    private val client = http.newBuilder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).callTimeout(100, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS).build()

    suspend fun enhance(cfg: SecureAiLlmConfig, jpeg: ByteArray): ByteArray = withContext(Dispatchers.IO) {
        require(cfg.apiKey.isNotBlank() && cfg.model.isNotBlank() && jpeg.isNotEmpty())
        val root = cfg.baseUrl.trim().trimEnd('/').toHttpUrl()
        require(root.isHttps && root.username.isEmpty() && root.password.isEmpty() && root.query == null && root.fragment == null)
        val reference = cfg.model.contains("agnes", true) || root.encodedPath.endsWith("/images/generations")
        val endpoint = root.toString().trimEnd('/').removeSuffix("/images/edits").removeSuffix("/images/generations")
            .removeSuffix("/chat/completions").removeSuffix("/responses") +
            if (reference) "/images/generations" else "/images/edits"
        val instruction = "仅校正原图透视、曝光和背景，完整保留真实包装、颜色、药名、规格、所有文字和标识。不得生成、修补或猜测文字，不可改变药品。"
        val body = if (reference) {
            val image = "data:image/jpeg;base64," + jpeg.toByteString().base64()
            JSONObject().put("model", cfg.model).put("prompt", instruction)
                .put("size", "1K").put("ratio", "1:1").put("return_base64", true)
                .put("extra_body", JSONObject().put("image", JSONArray().put(image)).put("response_format", "b64_json"))
                .toString().toRequestBody("application/json".toMediaType())
        } else {
            MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("model", cfg.model).addFormDataPart("prompt", instruction)
                .addFormDataPart("image", "package.jpg", jpeg.toRequestBody("image/jpeg".toMediaType()))
                .addFormDataPart("size", "1024x1024").addFormDataPart("n", "1").build()
        }
        val request = Request.Builder().url(endpoint).header("Authorization", "Bearer ${cfg.apiKey}").post(body).build()
        val data = JSONObject(fetch(request, 16L * 1024 * 1024).decodeToString())
            .optJSONArray("data")?.optJSONObject(0) ?: throw PhotoEditFailure("未返回图片")
        val encoded = data.optString("b64_json").takeUnless { it.isBlank() || it == "null" }
        if (encoded != null) {
            encoded.substringAfter("base64,").decodeBase64()?.toByteArray()?.takeIf { it.isNotEmpty() }
                ?: throw PhotoEditFailure("图片格式无效")
        } else {
            val url = data.getString("url").toHttpUrl()
            require(url.isHttps && url.username.isEmpty() && url.password.isEmpty())
            // An image CDN never receives the model provider's key.
            fetch(Request.Builder().url(url).get().build(), 12L * 1024 * 1024)
        }
    }

    private suspend fun fetch(request: Request, limit: Long): ByteArray = suspendCancellableCoroutine { cont ->
        val call = client.newCall(request)
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = cont.resumeWithException(e)
            override fun onResponse(call: Call, response: Response) {
                val result = runCatching {
                    response.use {
                        if (!it.isSuccessful) throw PhotoEditFailure(when (it.code) {
                            401, 403 -> "请检查服务商密钥和权限"
                            400, 404, 405, 422 -> "请检查模型是否支持图片编辑"
                            429 -> "请求频繁，请稍后重试"
                            else -> "图片服务暂不可用（${it.code}）"
                        })
                        val source = requireNotNull(it.body).source()
                        if (source.request(limit + 1)) throw PhotoEditFailure("返回的图片太大")
                        source.readByteArray()
                    }
                }
                cont.resumeWith(result)
            }
        })
    }
}
