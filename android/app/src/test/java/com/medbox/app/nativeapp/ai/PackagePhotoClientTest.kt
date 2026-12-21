package com.medbox.app.nativeapp.ai

import com.medbox.app.nativeapp.ui.settings.SecureAiLlmConfig
import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

class PackagePhotoClientTest {
    private val cfg = SecureAiLlmConfig(baseUrl = "https://example.invalid/v1", model = "edit", apiKey = "test")
    private fun client(handler: (Request) -> Pair<Int, String>) = PackagePhotoClient(
        OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val (code, body) = handler(request)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("mock")
                .body(body.toResponseBody()).build()
        }.build()
    )

    @Test fun multipartAndIsolatedDownload() = runBlocking {
        val requests = mutableListOf<Request>()
        val image = client {
            requests.add(it)
            200 to if (it.method == "POST") """{"data":[{"url":"https://cdn.invalid/out"}]}""" else "bytes"
        }.enhance(cfg, byteArrayOf(1))
        assertEquals("bytes", image.decodeToString())
        assertEquals("/v1/images/edits", requests.first().url.encodedPath)
        assertTrue(requests.first().body is MultipartBody)
        assertEquals("Bearer test", requests.first().header("Authorization"))
        assertNull(requests.last().header("Authorization"))
    }

    @Test fun referenceAlwaysIncludesImage() = runBlocking {
        var payload = ""
        val result = client {
            payload = okio.Buffer().apply { it.body!!.writeTo(this) }.readUtf8()
            200 to """{"data":[{"b64_json":"Ag=="}]}"""
        }.enhance(cfg.copy(model = "agnes"), byteArrayOf(1))
        assertTrue(payload.contains("AQ=="))
        assertArrayEquals(byteArrayOf(2), result)
    }

    @Test fun rejectsMissingAndUnauthorized() {
        for (status in listOf(200, 401, 302)) {
            val failure = runCatching { runBlocking {
                client { status to """{"data":[]}""" }.enhance(cfg, byteArrayOf(1))
            } }.exceptionOrNull()
            assertTrue(failure is PhotoEditFailure)
        }
    }
}
