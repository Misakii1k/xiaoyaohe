package com.medbox.app.nativeapp.domain.inventory

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.graphics.ColorUtils
import java.io.ByteArrayOutputStream
import kotlin.math.ceil
import kotlin.math.sqrt

/** Text and PNG use the same shopping quantities. Never infer a package size from a dose. */
object RestockReceiptRenderer {
    private const val WIDTH = 1080
    private const val LEFT = 88f
    private const val RIGHT = 992f
    private const val BODY = 146f
    private const val MAX_PIXELS = 4_800_000

    private fun qty(value: Double) = value.toBigDecimal().stripTrailingZeros().toPlainString()

    private val RestockBuyItem.purchase: String
        get() = recommendedPackages?.takeIf { it > 0 }?.let { "$it ${packageUnit.ifBlank { "盒" }}" }
            ?: "${qty(recommendedQuantity)} $unit"

    private val RestockBuyItem.spec: String
        get() {
            val size = packageQuantity?.takeIf { it > 0 }?.let { "${qty(it)}$unit" }
            val pack = size?.takeUnless { Regex("(?<![0-9.])" + Regex.escape(it)).containsMatchIn(dosageText) }?.let { "$it/${packageUnit.ifBlank { "盒" }}" }
            return listOfNotNull(dosageText.trim().ifBlank { null }, pack).joinToString(" · ")
        }

    private val RestockBuyItem.alert: String?
        get() = when {
            status == StockHealthStatus.Expired -> "已过期，需更换"
            status == StockHealthStatus.Empty || remaining <= 0 -> "已用完"
            status == StockHealthStatus.Expiring -> expiryLocalDate?.let { "$it 到期" } ?: "临近过期"
            daysLeft != null && daysLeft <= 0 -> "不足 1 天"
            daysLeft != null && daysLeft <= 3 -> "仅剩 $daysLeft 天"
            else -> null
        }

    private val RestockBuyItem.balance: String
        get() = listOfNotNull(
            "现余 ${qty(remaining)}$unit",
            "缺口 ${qty(recommendedQuantity)}$unit",
            if (doseEstimated) "用量待核对" else null
        ).joinToString("   ·   ")

    fun buildRestockShareText(plan: RestockPlan): String = buildString {
        appendLine("【小药盒 · 购药清单】")
        appendLine("${plan.today}  ·  备药 ${plan.targetDays} 天  ·  共 ${plan.needToBuy.size} 种")
        if (plan.needToBuy.isEmpty()) appendLine("暂无建议补购项")
        for (item in plan.needToBuy) {
            appendLine()
            appendLine("□ ${item.medName}   建议买 ${item.purchase}")
            if (item.spec.isNotBlank()) appendLine("   ${item.spec}")
            appendLine("   ${item.balance}${item.alert?.let { "   ·   $it" }.orEmpty()}")
        }
        if (plan.uncalculated.isNotEmpty()) {
            appendLine()
            appendLine("待核对（未计入）")
            plan.uncalculated.forEach { appendLine("· ${it.medName}（${it.reason}）") }
        }
    }.trimEnd()

    fun renderRestockReceiptPng(plan: RestockPlan, accent: Int = 0xFF0B665B.toInt()): ByteArray {
        val paper = 0xFFFFFCF5.toInt()
        val ink = 0xFF25251F.toInt()
        var brand = ColorUtils.setAlphaComponent(accent, 255)
        while (ColorUtils.calculateContrast(brand, paper) < 4.5) {
            brand = ColorUtils.blendARGB(brand, ink, 0.12f)
        }
        fun paint(size: Float, tint: Int, bold: Boolean = false) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = tint
            textSize = size
            typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }
        val name = paint(41f, ink, true)
        val meta = paint(29f, 0xFF615F57.toInt())
        val quantity = paint(51f, brand, true)
        val alert = paint(28f, 0xFFAB362A.toInt(), true)
        val marker = paint(28f, brand, true)
        val rule = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFCFC8B8.toInt()
            style = Paint.Style.STROKE
            strokeWidth = 2f
            pathEffect = DashPathEffect(floatArrayOf(10f, 9f), 0f)
        }
        val check = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF999581.toInt()
            style = Paint.Style.STROKE
            strokeWidth = 3f
        }

        // Measure and draw with the same line breaker, including long names and fallback CJK fonts.
        fun rows(canvas: Canvas?): Float {
            fun block(text: String, x: Float, y: Float, width: Int, font: TextPaint, end: Boolean = false): Float {
                if (text.isBlank()) return 0f
                val layout = StaticLayout.Builder.obtain(text, 0, text.length, font, width)
                    .setAlignment(if (end) Layout.Alignment.ALIGN_OPPOSITE else Layout.Alignment.ALIGN_NORMAL)
                    .setIncludePad(false)
                    .setLineSpacing(3f, 1f)
                    .build()
                if (canvas != null) {
                    canvas.save()
                    canvas.translate(x, y)
                    layout.draw(canvas)
                    canvas.restore()
                }
                return layout.height.toFloat()
            }

            var y = 336f
            if (plan.needToBuy.isEmpty()) {
                y += block("暂无建议补购项", LEFT, y, 900, name) + 32f
            }
            for (item in plan.needToBuy) {
                val top = y
                canvas?.drawRoundRect(LEFT, y + 10f, LEFT + 34f, y + 44f, 7f, 7f, check)
                y += block(item.medName, BODY, top, 584, name)
                y = maxOf(y, top + block(item.purchase, RIGHT - 238f, top, 238, quantity, end = true))
                if (item.spec.isNotBlank()) y += block(item.spec, BODY, y + 4f, 840, meta) + 4f
                y += 10f
                val warning = item.alert
                val balanceHeight = block(item.balance, BODY, y, if (warning == null) 840 else 565, meta)
                val warningHeight = if (warning == null) 0f else block(warning, RIGHT - 265f, y, 265, alert, end = true)
                y += maxOf(balanceHeight, warningHeight) + 29f
                canvas?.drawLine(LEFT, y, RIGHT, y, rule)
                y += 30f
            }
            if (plan.uncalculated.isNotEmpty()) {
                y += block("待核对（未计入）", LEFT, y, 900, marker) + 14f
                for (item in plan.uncalculated) {
                    y += block("· ${item.medName}（${item.reason}）", LEFT, y, 900, meta) + 10f
                }
                y += 16f
            }
            return y
        }

        val height = ceil(rows(null) + 158f).toInt()
        val scale = minOf(1.0, sqrt(MAX_PIXELS.toDouble() / WIDTH / height), 16_000.0 / height)
        require(scale >= 0.34) { "清单较长，请分享文字版" }
        val bitmap = Bitmap.createBitmap(ceil(WIDTH * scale).toInt(), ceil(height * scale).toInt(), Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            canvas.scale(scale.toFloat(), scale.toFloat())
            canvas.drawColor(0xFFE6EBE8.toInt())
            val sheet = Path().apply {
                moveTo(40f, 36f)
                for (x in 40 until 1040 step 20) {
                    lineTo(x + 10f, 46f)
                    lineTo(x + 20f, 36f)
                }
                lineTo(1040f, height - 40f)
                lineTo(40f, height - 40f)
                close()
            }
            canvas.drawRect(44f, 48f, 1044f, height - 33f, Paint().apply { color = 0x19000000 })
            canvas.drawPath(sheet, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = paper })
            fun right(text: String, y: Float, style: TextPaint) =
                canvas.drawText(text, RIGHT - style.measureText(text), y, style)

            canvas.drawText("小 药 盒", LEFT, 109f, marker)
            right(plan.today, 109f, meta)
            canvas.drawText("购药清单", LEFT, 198f, paint(69f, brand, true))
            right("备药 ${plan.targetDays} 天", 196f, paint(34f, ink, true))
            canvas.drawLine(LEFT, 237f, RIGHT, 237f, rule)
            canvas.drawText("药品及规格", LEFT, 293f, meta)
            right("建议购买", 293f, meta)
            val bottom = rows(canvas)
            canvas.drawText("合计", LEFT, bottom + 41f, marker)
            right("${plan.needToBuy.size} 种", bottom + 41f, quantity)
            return ByteArrayOutputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                it.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }
    }
}
