package com.medbox.app.nativeapp.ui.medications

import com.medbox.app.nativeapp.ai.LlmStreamingClient
import com.medbox.app.nativeapp.ui.settings.SecureAiLlmConfig
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.Protocol
import okhttp3.ResponseBody.Companion.toResponseBody
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream

@RunWith(AndroidJUnit4::class)
class MedicineRecognitionTest {
    @Test fun cloudChineseLabelToPreview() = runBlocking {
        val label = Bitmap.createBitmap(1200, 560, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(label)
        canvas.drawColor(Color.WHITE)
        val brush = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 100f }
        canvas.drawText("布洛芬缓释胶囊", 70f, 180f, brush)
        brush.textSize = 72f
        canvas.drawText("规格 0.3g", 70f, 350f, brush)
        val bytes = ByteArrayOutputStream().use {
            label.compress(Bitmap.CompressFormat.PNG, 100, it)
            it.toByteArray()
        }
        label.recycle()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("https://example.invalid/v1/chat/completions", request.url.toString())
            val buffer = okio.Buffer()
            requireNotNull(request.body).writeTo(buffer)
            val url = org.json.JSONObject(buffer.readUtf8()).getJSONArray("messages")
                .getJSONObject(0).getJSONArray("content").getJSONObject(1).getJSONObject("image_url").getString("url")
            check(url.startsWith("data:image/jpeg;base64,"))
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200)
                .message("OK").header("Content-Type", "application/json")
                .body("""{"choices":[{"message":{"content":"布洛芬緩释胶囊\n规格 0.3g"}}]}""".toResponseBody())
                .build()
        }.build()
        val config = SecureAiLlmConfig(baseUrl = "https://example.invalid/v1", apiKey = "test")
        val client = LlmStreamingClient(http)
        check(runCatching { recognizeMedicinePhoto(bytes, config.copy(baseUrl = "http://example.invalid"), client) }
            .exceptionOrNull() is IllegalArgumentException)
        val text = recognizeMedicinePhoto(bytes, config, client)
        val candidate = MedicineLabelParser.parse(text).single()
        assertEquals("布洛芬缓释胶囊", candidate.name)
        assertEquals("0.3g", candidate.dosageText)
    }
}
