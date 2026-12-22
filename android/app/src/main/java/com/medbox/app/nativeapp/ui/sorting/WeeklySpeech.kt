package com.medbox.app.nativeapp.ui.sorting

import java.time.LocalDate

internal fun weekdayLabel(iso: String): String =
    "周" + "一二三四五六日"[LocalDate.parse(iso).dayOfWeek.value - 1]

private val spokenSlots = listOf("早上", "中午", "晚上", "睡前")

private fun spokenAmount(amount: Double, unit: String): String = when (amount) {
    0.5 -> "半$unit"
    1.5 -> "一${unit}半"
    2.5 -> "两${unit}半"
    else -> (when (amount) {
        1.0 -> "一"
        2.0 -> "两"
        3.0 -> "三"
        4.0 -> "四"
        else -> num(amount)
    }) + unit
}

// Keep the clock in the grouping key even when two reminders share a grid column.
private data class SpokenSlot(val phrase: String, val clock: String? = null)

internal fun weeklySpeech(card: WeeklyCard, dates: List<String>, end: Int? = null): String {
    val through = (end ?: card.limit).coerceIn(-1, card.limit)
    if (through == -1 && end == -1) return "${card.name}，本盒暂不分。"
    if (card.quantity(through) <= 0.0) {
        return if (card.needed > 0) "${card.name}，本盒待补。" else "${card.name}，本盒不用分。"
    }

    val rows = dates.indices.map { day ->
        val start = day * weekSlots.size
        val row = card.cells.subList(start, start + weekSlots.size)
        if (row.all { it.note == "未排" }) listOf(SpokenSlot("未排，不分"))
        else row.mapIndexedNotNull { index, cell ->
            val slot = spokenSlots[index]
            when {
                cell.amount > 0 && start + index > through -> SpokenSlot("${slot}待补")
                cell.amount > 0 -> {
                    val action = if (cell.note == "补") "补分" else ""
                    SpokenSlot(slot + action + spokenAmount(cell.amount, card.unit), cell.occurrence?.timeLocal)
                }
                cell.note == "核对" -> SpokenSlot("${slot}待核对，不分")
                cell.note == "过期" -> SpokenSlot("${slot}过期，不分")
                else -> null
            }
        }
    }

    val phrases = mutableListOf<String>()
    var first = 0
    while (first < rows.size) {
        var last = first
        while (last < rows.lastIndex && rows[last + 1] == rows[first] &&
            LocalDate.parse(dates[last]).plusDays(1) == LocalDate.parse(dates[last + 1])
        ) last++
        if (rows[first].isNotEmpty()) {
            val range = weekdayLabel(dates[first]) + if (first == last) "" else "到" + weekdayLabel(dates[last])
            phrases += range + "，" + rows[first].joinToString("，") { it.phrase }
        }
        first = last + 1
    }
    return card.name + "，" + phrases.joinToString("。") + "。"
}
