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

enum class PillCountEngineUsed {
    Cloud,
    HeuristicLocal
}

data class PillCountPipelineOutcome(
    val points: List<PillPoint>,
    val count: Int,
    val engine: PillCountEngineUsed,
    val mode: PillCountMode,
    val imageWidth: Int,
    val imageHeight: Int,
    val clusters: List<PillAppearanceCluster>,
    val degradedReason: String? = null
)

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
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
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
                    ?: return@withContext CloudPillResponse.NetworkFailure("云端返回格式异常，已使用本地识别")
                val points = mutableListOf<PillPoint>()
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val rawX = obj.optDouble("x", Double.NaN)
                    val rawY = obj.optDouble("y", Double.NaN)
                    if (!rawX.isFinite() || !rawY.isFinite()) continue
                    val px = if (rawX in 0.0..1.0 && width > 1) (rawX * width).roundToInt() else rawX.roundToInt()
                    val py = if (rawY in 0.0..1.0 && height > 1) (rawY * height).roundToInt() else rawY.roundToInt()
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
        } catch (err: Throwable) {
            CloudPillResponse.NetworkFailure(
                if (err.message?.contains("timeout", ignoreCase = true) == true) {
                    "云端识别超时，已自动改用本地计算"
                } else {
                    "网络连接失败，已使用本地识别"
                }
            )
        }
    }

    companion object {
        const val DEFAULT_ENDPOINT = "https://xiaoyaohe.pages.dev/api/count-pills"
    }
}

/**
 * Dual-engine pill counting orchestrator matching `src/features/pillCounterClient.ts`.
 * Enforces the critical anti-empty-cloud-response invariant:
 * if cloud returns HTTP 200 with empty `points: []`, ALWAYS verifies via local `PillDetectionEngine`
 * before returning 0!
 */
class PillCounterOrchestrator(
    private val cloudClient: CloudPillCounterClient = OkHttpCloudPillCounterClient()
) {
    suspend fun detect(
        image: RgbaImage,
        jpegDataUrl: String?,
        mode: PillCountMode = PillCountMode.Loose,
        sensitivityOffset: Double = 0.0,
        allowCloud: Boolean = false
    ): PillCountPipelineOutcome {
        var degradedReason: String? = null
        var cloudReturnedEmpty = false

        if (allowCloud && !jpegDataUrl.isNullOrBlank()) {
            when (val res = cloudClient.countPills(jpegDataUrl, mode, image.width, image.height)) {
                is CloudPillResponse.Success -> {
                    if (res.points.isNotEmpty()) {
                        val clusters = PillDetectionEngine.clusterPillAppearances(image, res.points)
                        return PillCountPipelineOutcome(
                            points = res.points,
                            count = res.points.size,
                            engine = PillCountEngineUsed.Cloud,
                            mode = mode,
                            imageWidth = image.width,
                            imageHeight = image.height,
                            clusters = clusters
                        )
                    }
                    // Anti-empty-trust guard: do NOT trust cloud 0 immediately; fall back to local check.
                    cloudReturnedEmpty = true
                }
                is CloudPillResponse.HttpError -> {
                    degradedReason = when (res.code) {
                        429 -> "云端识别繁忙，已自动改用本地计算"
                        503 -> "云端识别暂未启用，已自动改用本地计算"
                        else -> "云端识别暂不可用（${res.code}），已自动改用本地计算"
                    }
                }
                is CloudPillResponse.NetworkFailure -> {
                    degradedReason = res.reason
                }
            }
        }

        val local = PillDetectionEngine.detectPills(
            image = image,
            options = PillDetectOptions(sensitivityOffset = sensitivityOffset)
        )
        val clusters = PillDetectionEngine.clusterPillAppearances(image, local.points)

        if (cloudReturnedEmpty && local.points.isEmpty()) {
            return PillCountPipelineOutcome(
                points = emptyList(),
                count = 0,
                engine = PillCountEngineUsed.Cloud,
                mode = mode,
                imageWidth = image.width,
                imageHeight = image.height,
                clusters = emptyList()
            )
        }

        val finalReason = degradedReason ?: if (cloudReturnedEmpty && local.points.isNotEmpty()) {
            "云端未检出明显药片，已自动改用本地计算"
        } else {
            null
        }

        return PillCountPipelineOutcome(
            points = local.points,
            count = local.points.size,
            engine = PillCountEngineUsed.HeuristicLocal,
            mode = mode,
            imageWidth = image.width,
            imageHeight = image.height,
            clusters = clusters,
            degradedReason = finalReason
        )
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

        fun bitmapToRgbaImage(bitmap: Bitmap): RgbaImage {
            val w = bitmap.width
            val h = bitmap.height
            val pixels = IntArray(w * h)
            bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
            val rgba = ByteArray(w * h * 4)
            for (i in pixels.indices) {
                val p = pixels[i]
                val off = i * 4
                rgba[off] = ((p ushr 16) and 0xFF).toByte()
                rgba[off + 1] = ((p ushr 8) and 0xFF).toByte()
                rgba[off + 2] = (p and 0xFF).toByte()
                rgba[off + 3] = ((p ushr 24) and 0xFF).toByte()
            }
            return RgbaImage(w, h, rgba)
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
