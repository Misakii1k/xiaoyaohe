package com.medbox.app.nativeapp.domain.pills

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class PillCountMode(val wireName: String, val label: String) {
    Loose("loose", "散装药片"),
    Blister("blister", "铝箔板装")
}

data class PillPoint(
    val id: Int,
    val x: Int,
    val y: Int,
    val isManual: Boolean = false,
    val confidence: Double? = null
)

data class PillCountPipelineOutcome(
    val points: List<PillPoint> = emptyList(),
    val degradedReason: String? = null
) {
    // An inconclusive response must never clear inventory.
    val count: Int? get() = points.size.takeIf { it > 0 }
}

interface CloudPillCounterClient {
    suspend fun countPills(jpegDataUrl: String, mode: PillCountMode, width: Int, height: Int): CloudPillResponse
}

sealed interface CloudPillResponse {
    data class Success(val points: List<PillPoint>) : CloudPillResponse
    data class HttpError(val code: Int) : CloudPillResponse
    data class NetworkFailure(val reason: String) : CloudPillResponse
}

class OkHttpCloudPillCounterClient(
    private val endpointUrl: String = DEFAULT_ENDPOINT,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .callTimeout(35, TimeUnit.SECONDS)
        .build()
) : CloudPillCounterClient {

    override suspend fun countPills(
        jpegDataUrl: String,
        mode: PillCountMode,
        width: Int,
        height: Int
    ): CloudPillResponse = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().apply {
                put("image", jpegDataUrl)
                put("mode", mode.wireName)
            }.toString()
            val req = Request.Builder()
                .url(endpointUrl)
                .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .header("Accept", "application/json")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext CloudPillResponse.HttpError(resp.code)
                }
                val body = resp.body?.string().orEmpty()
                val json = JSONObject(body)
                val arr: JSONArray = json.optJSONArray("points")
                    ?: return@withContext CloudPillResponse.NetworkFailure("云端返回格式异常")
                val points = mutableListOf<PillPoint>()
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val rawX = obj.optDouble("x", Double.NaN)
                    val rawY = obj.optDouble("y", Double.NaN)
                    if (rawX !in 0.0..1.0 || rawY !in 0.0..1.0) {
                        return@withContext CloudPillResponse.NetworkFailure("云端坐标异常")
                    }
                    val px = (rawX * (width - 1)).roundToInt()
                    val py = (rawY * (height - 1)).roundToInt()
                    val conf = obj.optDouble("confidence", Double.NaN).takeIf { it.isFinite() }
                    points.add(
                        PillPoint(
                            id = points.size + 1,
                            x = px.coerceIn(0, max(0, width - 1)),
                            y = py.coerceIn(0, max(0, height - 1)),
                            isManual = false,
                            confidence = conf
                        )
                    )
                }
                CloudPillResponse.Success(points)
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (err: Exception) {
            CloudPillResponse.NetworkFailure(
                if (err.message?.contains("timeout", ignoreCase = true) == true) {
                    "云端识别超时"
                } else {
                    "网络连接失败"
                }
            )
        }
    }

    companion object {
        const val DEFAULT_ENDPOINT = "https://xiaoyaohe.pages.dev/api/count-pills"
    }
}

class PillCounterOrchestrator(
    private val cloudClient: CloudPillCounterClient = OkHttpCloudPillCounterClient()
) {
    suspend fun detect(
        width: Int,
        height: Int,
        jpegDataUrl: String,
        mode: PillCountMode,
        allowCloud: Boolean
    ): PillCountPipelineOutcome {
        fun unavailable(reason: String) = PillCountPipelineOutcome(degradedReason = reason)
        if (!allowCloud) return unavailable("未授权上传")
        if (width <= 0 || height <= 0 || jpegDataUrl.isBlank()) return unavailable("图片无效")
        return when (val response = cloudClient.countPills(jpegDataUrl, mode, width, height)) {
            is CloudPillResponse.Success -> if (response.points.isEmpty()) {
                unavailable("未识别到药片，请重试或手动标记")
            } else PillCountPipelineOutcome(response.points)
            is CloudPillResponse.HttpError -> unavailable(when (response.code) {
                429 -> "云端繁忙，请稍后重试"
                else -> "云端识别暂不可用"
            })
            is CloudPillResponse.NetworkFailure -> unavailable(response.reason)
        }
    }

    companion object {
        const val MAX_DIM = 1024

        fun scaleBitmapForDetection(source: Bitmap, maxDim: Int = MAX_DIM): Bitmap {
            val w = source.width
            val h = source.height
            if (w <= maxDim && h <= maxDim) return source
            val scale = min(1.0, maxDim.toDouble() / max(w, h))
            val nw = max(1, (w * scale).roundToInt())
            val nh = max(1, (h * scale).roundToInt())
            return Bitmap.createScaledBitmap(source, nw, nh, true)
        }

        fun bitmapToJpegDataUrl(bitmap: Bitmap, quality: Int = 82): String {
            val out = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(45, 95), out)
            val b64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
            return "data:image/jpeg;base64,$b64"
        }

        /**
         * Renders numbered coordinate markers over the source bitmap for visual verification and audit.
         */
        fun renderPillOverlayBitmap(source: Bitmap, points: List<PillPoint>): Bitmap {
            val out = source.copy(Bitmap.Config.ARGB_8888, true)
            val canvas = Canvas(out)
            val radius = max(10f, min(out.width, out.height) * 0.022f)
            val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
            }
            val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = max(2f, radius * 0.18f)
                color = Color.WHITE
            }
            val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textAlign = Paint.Align.CENTER
                textSize = radius * 1.15f
                typeface = Typeface.DEFAULT_BOLD
            }
            for (pt in points) {
                fillPaint.color = if (pt.isManual) Color.parseColor("#B45309") else Color.parseColor("#0D9488")
                canvas.drawCircle(pt.x.toFloat(), pt.y.toFloat(), radius, fillPaint)
                canvas.drawCircle(pt.x.toFloat(), pt.y.toFloat(), radius, strokePaint)
                val baseline = pt.y - (textPaint.descent() + textPaint.ascent()) / 2f
                canvas.drawText(pt.id.toString(), pt.x.toFloat(), baseline, textPaint)
            }
            return out
        }
    }
}
