package com.medbox.app.nativeapp.ai

import org.json.JSONObject

internal fun querySchema(tool: String): String {
    val properties = JSONObject()
    fun field(name: String, type: String, vararg choices: String) {
        val schema = JSONObject().put("type", type)
        if (choices.isNotEmpty()) schema.put("enum", org.json.JSONArray(choices.toList()))
        properties.put(name, schema)
    }
    if (tool != "get_adherence_report") {
        properties.put("medNames", JSONObject("""{"type":"array","items":{"type":"string"},"description":"指定药品时只填用户所指药名，支持多个"}"""))
    }
    when (tool) {
        "get_day_plan", "get_today_plan" -> {
            if (tool == "get_day_plan") field("date", "string")
            field("slot", "string", "morning", "noon", "evening", "bedtime")
            field("status", "string", "pending", "taken", "missed", "skipped")
        }
        "list_my_medications" -> {
            field("field", "string", "remaining", "expiry", "status", "all")
            field("stock", "string", "low", "empty", "ok", "unset")
        }
        "get_restock_plan" -> field("targetDays", "integer")
        "get_adherence_report" -> {
            field("days", "integer")
            field("field", "string", "percent", "taken", "missed", "skipped", "all")
        }
        else -> return ""
    }
    field("display", "string", "text", "card", "count")
    return JSONObject().put("type", "object").put("properties", properties).toString()
}

internal fun AssistantToolExecutionResult.focusQuery(tool: String, args: JSONObject): AssistantToolExecutionResult {
    val block = blocks.singleOrNull() ?: return this
    val display = args.optString("display")
    val field = args.optString("field")
    fun text(value: String) = copy(summary = value, blocks = emptyList())
    if (block.type == "adherence") {
        val metric = when (field) {
            "percent" -> "达成率 ${block.adherencePercent}%"
            "missed" -> "漏服 ${block.missedCount} 次"
            "taken" -> "已服 ${block.takenCount} 次"
            "skipped" -> "跳过 ${block.skippedCount} 次"
            else -> null
        }
        return if (metric != null) text("${block.title} · $metric") else if (display == "text") text(summary) else this
    }
    val names = args.optJSONArray("medNames")
    val targets = (0 until (names?.length() ?: 0)).map { names!!.optString(it).trim() }.filter(String::isNotBlank)
    if (args.has("medNames") && (names == null || names.length() > targets.size)) return text("请核对药名。")
    fun matches(name: String) = targets.isEmpty() || targets.any { name.contains(it, true) }
    if (block.type == "schedule") {
        val slot = args.optString("slot")
        val status = args.optString("status")
        val rows = block.scheduleItems.filter {
            matches(it.medName) && (slot.isBlank() || slot == it.slot) && (status.isBlank() || status == it.status)
        }
        if (rows.isEmpty()) return text("${block.title} · 没有符合条件的安排")
        val title = "${block.title} · ${rows.size} 次"
        if (display == "count") return text(title)
        if (display == "text") return text(block.title + "\n" + rows.joinToString("\n") {
            val state = when (it.status) { "taken" -> "已服"; "missed" -> "漏服"; "skipped" -> "跳过"; else -> "待服" }
            "${it.timeLocal} ${it.medName} ${it.doseLabel} · $state"
        })
        return copy(summary = title, blocks = listOf(block.copy(subtitle = "", scheduleItems = rows)))
    }
    if (block.type != "stock") return this
    val stock = args.optString("stock")
    val rows = block.stockItems.filter { matches(it.medName) && when (stock) {
        "low" -> it.tone in setOf("warn", "danger")
        "empty" -> it.tone == "danger"
        "ok" -> it.tone == "ok"
        "unset" -> it.tone == "muted"
        else -> stock.isBlank()
    } }
    val restock = tool == "get_restock_plan"
    if (rows.isEmpty()) return text(if (restock && targets.isEmpty()) summary else "没有匹配的记录，请核对药名和条件。")
    val title = if (restock) block.title else "药品库存"
    val count = "$title · ${rows.size} 种"
    if (display == "count") return text(count)
    if (display == "text" || (!restock && field in setOf("remaining", "expiry", "status"))) {
        return text(rows.joinToString("\n") {
            val value = when (field) {
                "remaining" -> it.remainingText
                "expiry" -> it.expiryLocalDate?.let { date -> "有效期至 $date" } ?: "未记录有效期"
                "status" -> it.statusLabel
                else -> "${it.remainingText} · ${it.statusLabel}"
            }
            "${it.medName} $value"
        })
    }
    return copy(summary = if (restock && targets.isEmpty()) summary else count,
        blocks = listOf(block.copy(title = title, subtitle = "", stockItems = rows)))
}
