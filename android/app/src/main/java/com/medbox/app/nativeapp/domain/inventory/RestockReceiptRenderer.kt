package com.medbox.app.nativeapp.domain.inventory

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import java.io.ByteArrayOutputStream
import kotlin.math.max

/**
 * Pure offline Android Canvas renderer producing crisp pharmacy restock receipt PNGs
 * and plain-text share summaries (parity with `src/features/restockShare.ts`).
 */
object RestockReceiptRenderer {

    fun buildRestockShareText(plan: RestockPlan): String = buildString {
        appendLine("【小药盒 · 购药补充清单】")
        appendLine("生成日期：${plan.today}（目标备药 ${plan.targetDays} 天）")
        appendLine()
        if (plan.needToBuy.isEmpty()) {
            appendLine("当前已统计药品库存均充足，暂无急需补购项。")
        } else {
            plan.needToBuy.forEachIndexed { idx, item ->
                val statusLabel = statusLabel(item.status)
                val qtyStr = formatQty(item.recommendedQuantity)
                val pkgHint = item.recommendedPackages?.let { "（约 $it${item.packageUnit}）" }.orEmpty()
                val remStr = formatQty(item.remaining)
                appendLine("${idx + 1}. ${item.medName} [$statusLabel]")
                appendLine("   建议补购：$qtyStr${item.unit}$pkgHint · 现余 $remStr${item.unit}")
            }
        }
        if (plan.uncalculated.isNotEmpty()) {
            appendLine()
            appendLine("未纳入自动测算（${plan.uncalculated.size} 项）：")
            plan.uncalculated.forEach { u ->
                appendLine("- ${u.medName}（${u.reason}）")
            }
        }
    }

    fun renderRestockReceiptPng(plan: RestockPlan): ByteArray {
        val width = 960
        val padding = 48f
        val rowHeight = 132
        val headerHeight = 196
        val footerHeight = 110
        val emptyBlockHeight = if (plan.needToBuy.isEmpty()) 140 else 0
        val uncalcHeight = if (plan.uncalculated.isNotEmpty()) 64 + plan.uncalculated.size * 44 else 0
        val height = max(560, headerHeight + plan.needToBuy.size * rowHeight + emptyBlockHeight + uncalcHeight + footerHeight)

        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        // Solid light clean surface (zero liquid glass)
        canvas.drawColor(Color.parseColor("#F5F9F8"))

        val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#CBD5E1")
            style = Paint.Style.STROKE
            strokeWidth = 2f
        }
        val brandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0D9488")
            style = Paint.Style.FILL
        }
        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 44f
            typeface = Typeface.DEFAULT_BOLD
        }
        val subHeaderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#CCFBF1")
            textSize = 26f
        }
        val itemTitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0F172A")
            textSize = 34f
            typeface = Typeface.DEFAULT_BOLD
        }
        val itemMetaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#475569")
            textSize = 26f
        }
        val itemBuyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0F766E")
            textSize = 30f
            typeface = Typeface.DEFAULT_BOLD
        }
        val warnPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#B91C1C")
            textSize = 24f
            typeface = Typeface.DEFAULT_BOLD
        }

        // Top brand header
        canvas.drawRect(0f, 0f, width.toFloat(), headerHeight.toFloat(), brandPaint)
        canvas.drawText("小药盒 · 购药对账单", padding, 86f, titlePaint)
        canvas.drawText(
            "日期 ${plan.today}  ·  按未来 ${plan.targetDays} 天用量测算  ·  待补 ${plan.needToBuy.size} 项",
            padding,
            142f,
            subHeaderPaint
        )

        var y = headerHeight + 28f
        if (plan.needToBuy.isEmpty()) {
            val rect = RectF(padding, y, width - padding, y + 104f)
            canvas.drawRoundRect(rect, 20f, 20f, cardPaint)
            canvas.drawRoundRect(rect, 20f, 20f, borderPaint)
            canvas.drawText("当前药品库存均充足，暂无急需补购项", padding + 28f, y + 64f, itemTitlePaint)
            y += 128f
        } else {
            plan.needToBuy.forEachIndexed { index, item ->
                val rect = RectF(padding, y, width - padding, y + rowHeight - 16f)
                canvas.drawRoundRect(rect, 20f, 20f, cardPaint)
                canvas.drawRoundRect(rect, 20f, 20f, borderPaint)

                canvas.drawText("${index + 1}. ${item.medName}", padding + 24f, y + 46f, itemTitlePaint)
                val badge = statusLabel(item.status)
                canvas.drawText(badge, width - padding - 160f, y + 44f, warnPaint)

                val buyQty = formatQty(item.recommendedQuantity)
                val pkgText = item.recommendedPackages?.let { "（约 $it${item.packageUnit}）" }.orEmpty()
                canvas.drawText("建议补购：$buyQty${item.unit}$pkgText", padding + 24f, y + 92f, itemBuyPaint)

                val remStr = formatQty(item.remaining)
                val daysStr = item.daysLeft?.let { "约剩 $it 天" } ?: ""
                canvas.drawText("现余 $remStr${item.unit}  $daysStr", width - padding - 310f, y + 92f, itemMetaPaint)
                y += rowHeight
            }
        }

        if (plan.uncalculated.isNotEmpty()) {
            y += 16f
            canvas.drawText("以下药品未纳入自动测算：", padding, y + 28f, itemMetaPaint)
            y += 46f
            plan.uncalculated.forEach { u ->
                canvas.drawText("· ${u.medName}（${u.reason}）", padding + 12f, y + 26f, itemMetaPaint)
                y += 42f
            }
        }

        // Footer
        canvas.drawText(
            "由「小药盒」本机离线生成 · 购药前请核对药盒规格与有效期",
            padding,
            height - 38f,
            itemMetaPaint
        )

        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        bitmap.recycle()
        return out.toByteArray()
    }

    private fun statusLabel(status: StockHealthStatus): String = when (status) {
        StockHealthStatus.Expired -> "已过期"
        StockHealthStatus.Empty -> "已耗尽"
        StockHealthStatus.Low -> "低库存"
        StockHealthStatus.DaysLow -> "即将用完"
        StockHealthStatus.Shortfall -> "周期不足"
        StockHealthStatus.Expiring -> "临近过期"
        StockHealthStatus.Ok -> "库存充足"
        StockHealthStatus.Unset -> "未设库存"
    }

    private fun formatQty(value: Double): String =
        if (value % 1.0 == 0.0) value.toInt().toString()
        else value.toBigDecimal().stripTrailingZeros().toPlainString()
}
