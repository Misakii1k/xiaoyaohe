package com.medbox.app.nativeapp.ai

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.room.withTransaction
import com.medbox.app.BuildConfig
import com.medbox.app.nativeapp.NativeAppContainer
import com.medbox.app.nativeapp.domain.pills.PillCountMode
import com.medbox.app.nativeapp.domain.pills.PillCounterOrchestrator
import com.medbox.app.nativeapp.data.entity.MedicationEntity
import com.medbox.app.nativeapp.data.entity.MedicationInventoryData
import com.medbox.app.nativeapp.data.entity.ReminderPeriodEntity
import com.medbox.app.nativeapp.data.entity.ReminderRuleEntity
import com.medbox.app.nativeapp.data.preferences.AssistantPermissionMode
import com.medbox.app.nativeapp.data.preferences.InventoryDeductionMode
import com.medbox.app.nativeapp.data.preferences.ThemePreference
import com.medbox.app.nativeapp.data.repository.IntakeAndInventoryRepository
import com.medbox.app.nativeapp.data.repository.MedboxJson
import com.medbox.app.nativeapp.domain.intake.IntakeUndoToken
import com.medbox.app.nativeapp.domain.intake.IntakeUseCases
import com.medbox.app.nativeapp.domain.inventory.InventoryDomainService
import com.medbox.app.nativeapp.domain.inventory.StockHealthStatus
import com.medbox.app.nativeapp.domain.schedule.MedicationOccurrence
import com.medbox.app.nativeapp.domain.schedule.MedicationScheduleEngine
import com.medbox.app.nativeapp.ui.navigation.PrimaryDestination
import com.medbox.app.nativeapp.ui.navigation.SecondaryRoutes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.time.ZoneId
import java.util.UUID

data class AssistantToolSpec(
    val name: String,
    val label: String,
    val description: String,
    val risk: ToolRiskLevel,
    val parametersSchemaJson: String = """{"type":"object","properties":{}}"""
)

private data class SessionUndoEntry(
    val label: String,
    val id: String,
    val undoAction: suspend () -> String
)

internal data class ImportRow(
    val index: Int,
    val name: String,
    val strength: String,
    val dose: Double?,
    val unit: String,
    val remaining: Double?,
    val slots: List<String>,
    val conflict: String?,
    val differentStrength: Boolean
) {
    val details: String get() = listOfNotNull(
        strength.ifBlank { null },
        dose?.let { "每次" + it.toBigDecimal().stripTrailingZeros().toPlainString() + unit },
        if (slots.isEmpty()) "常备" else slots.joinToString("、") { importSlots.getValue(it) },
        remaining?.let { "余" + it.toBigDecimal().stripTrailingZeros().toPlainString() + unit },
        conflict ?: if (differentStrength) "同名，请核对规格" else null
    ).joinToString(" · ")
}

private val importSlots = mapOf("morning" to "早", "noon" to "中", "evening" to "晚", "bedtime" to "睡前")

internal fun previewMedicineImport(args: JSONObject, existing: List<MedicationEntity>): List<ImportRow> {
    val items = args.optJSONArray("medications") ?: return emptyList()
    fun normalized(value: String) = java.text.Normalizer.normalize(value, java.text.Normalizer.Form.NFKC)
        .replace(Regex("""\s+"""), "").replace('*', '×').lowercase()
    val known = existing.filterNot { it.deleted }.map { normalized(it.name) to normalized(it.dosageText) }.toSet()
    val seen = mutableSetOf<Pair<String, String>>()
    val names = (0 until items.length()).map { items.optJSONObject(it)?.opt("name") as? String ?: "" }
    val counts = names.groupingBy { normalized(it) }.eachCount()
    return names.mapIndexed { i, rawName ->
        val item = items.optJSONObject(i) ?: JSONObject()
        val name = rawName.trim()
        val strength = (item.opt("dosageText") as? String).orEmpty().trim()
        val key = normalized(name) to normalized(strength)
        val dose = if (item.isNull("doseQuantity")) null else item.optDouble("doseQuantity", Double.NaN)
        val unit = (item.opt("doseUnit") as? String).orEmpty().trim()
        val remaining = if (item.isNull("remaining")) null else item.optDouble("remaining", Double.NaN)
        val times = item.optJSONArray("slots")
        val slots = (0 until (times?.length() ?: 0)).map { times!!.optString(it) }.distinct()
        val sameName = known.any { it.first == key.first }
        val problem = when {
            name.isBlank() || name.length > 100 || strength.length > 100 -> "药名或规格无效"
            key in known -> "药箱已有"
            key in seen -> "清单重复"
            sameName && strength.isBlank() -> "同名，缺少规格"
            !item.isNull("slots") && times == null || slots.any { it !in importSlots } -> "时段无效"
            slots.isNotEmpty() && dose == null -> "缺少剂量"
            dose != null && (!dose.isFinite() || dose <= 0 || dose > 500) -> "剂量无效"
            remaining != null && (!remaining.isFinite() || remaining < 0) -> "余量无效"
            (dose != null || remaining != null) && unit !in setOf("片", "粒", "颗", "丸", "袋", "支", "ml", "mg", "g", "滴", "喷") -> "请核对单位"
            else -> null
        }
        if (problem == null) seen.add(key)
        ImportRow(i, name, strength, dose?.takeIf { it.isFinite() }, unit, remaining?.takeIf { it.isFinite() },
            slots.filter { it in importSlots }, problem, sameName || (counts[key.first] ?: 0) > 1)
    }
}

internal fun selectMedicineImports(args: JSONObject, indices: Set<Int>): JSONObject {
    val items = args.optJSONArray("medications") ?: return JSONObject()
    val selected = JSONArray()
    indices.sorted().forEach { i -> items.optJSONObject(i)?.let { selected.put(it) } }
    return JSONObject().put("medications", selected)
}

/**
 * Complete 100% parity Kotlin implementation of ALL 31 AI Assistant tools from `src/ai/assistantTools.ts`.
 * Enforces the 3-tier permission model (Balanced / Strict / Readonly), binds directly to Room repositories
 * & IntakeUseCases, emits structured Compose cards, and maintains a reversible session undo stack.
 */
class AssistantToolRegistry(
    private val container: NativeAppContainer,
    private val httpClient: OkHttpClient = OkHttpClient(),
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val zoneProvider: () -> ZoneId = { ZoneId.systemDefault() }
) {
    private val undoStack = ArrayDeque<SessionUndoEntry>()

    val tools: List<AssistantToolSpec> = ALL_31_TOOL_SPECS

    fun findTool(name: String): AssistantToolSpec? = tools.firstOrNull { it.name == name }

    fun toOpenAiToolsJson(): JSONArray {
        val arr = JSONArray()
        for (spec in tools) {
            arr.put(
                JSONObject().apply {
                    put("type", "function")
                    put(
                        "function",
                        JSONObject().apply {
                            put("name", spec.name)
                            put("description", spec.description)
                            put("parameters", JSONObject(querySchema(spec.name).ifEmpty { spec.parametersSchemaJson }))
                        }
                    )
                }
            )
        }
        return arr
    }

    fun evaluatePermission(spec: AssistantToolSpec, mode: AssistantPermissionMode): PermissionDecision = when (mode) {
        AssistantPermissionMode.Readonly -> if (spec.risk == ToolRiskLevel.Read) PermissionDecision.Allow else PermissionDecision.Deny
        AssistantPermissionMode.Strict -> if (spec.risk == ToolRiskLevel.Read) PermissionDecision.Allow else PermissionDecision.Confirm
        AssistantPermissionMode.Balanced -> when (spec.risk) {
            ToolRiskLevel.Read, ToolRiskLevel.LowWrite -> PermissionDecision.Allow
            ToolRiskLevel.HighWrite -> PermissionDecision.Confirm
        }
    }

    enum class PermissionDecision { Allow, Confirm, Deny }

    suspend fun execute(
        toolName: String,
        argsJson: String,
        permissionMode: AssistantPermissionMode,
        userConfirmed: Boolean = false,
        attachedImageDataUrls: List<String> = emptyList()
    ): AssistantToolExecutionResult {
        val spec = findTool(toolName)
            ?: return AssistantToolExecutionResult(false, "未找到工具：$toolName")

        if (toolName == "count_pills" && attachedImageDataUrls.any { it.isNotBlank() } && !userConfirmed) {
            return AssistantToolExecutionResult(
                ok = false,
                summary = "上传本次第一张照片到 xiaoyaohe.pages.dev 数药？",
                requiresConfirmation = true
            )
        }
        when (evaluatePermission(spec, permissionMode)) {
            PermissionDecision.Deny -> {
                return AssistantToolExecutionResult(
                    ok = false,
                    summary = "当前为「仅查询」权限模式，已拦截写入操作「${spec.label}」。"
                )
            }
            PermissionDecision.Confirm -> {
                if (!userConfirmed) {
                    return AssistantToolExecutionResult(
                        ok = false,
                        summary = "操作「${spec.label}」需要您的确认后执行。",
                        requiresConfirmation = true
                    )
                }
            }
            PermissionDecision.Allow -> Unit
        }

        val args = runCatching { JSONObject(argsJson.ifBlank { "{}" }) }.getOrDefault(JSONObject())
        return runCatching { dispatch(toolName, args, attachedImageDataUrls).let {
            if (querySchema(toolName).isEmpty()) it else it.focusQuery(toolName, args)
        } }.getOrElse { err ->
            AssistantToolExecutionResult(false, err.message ?: "工具执行失败")
        }
    }

    private suspend fun dispatch(
        toolName: String,
        args: JSONObject,
        attachedImageDataUrls: List<String> = emptyList()
    ): AssistantToolExecutionResult {
        val now = clock()
        val zone = zoneProvider()
        val today = MedicationScheduleEngine.toLocalDate(now, zone)

        return when (toolName) {
            "get_today_plan" -> buildDayPlanResult(today, now, zone)
            "get_day_plan" -> {
                val date = args.optString("date", today).takeIf { MedicationScheduleEngine.isLocalDate(it) } ?: today
                buildDayPlanResult(date, now, zone)
            }
            "list_my_medications" -> buildListMedsResult(today)
            "list_deleted_medications" -> {
                val deleted = container.database.medicationDao().listAll().filter { it.deleted }
                val names = deleted.joinToString("、") { "${it.name}(${it.id})" }
                AssistantToolExecutionResult(
                    ok = true,
                    summary = if (deleted.isEmpty()) "回收站中没有已删除的药品。" else "已删除 ${deleted.size} 款药品：$names",
                    dataJson = JSONObject().put("count", deleted.size).toString()
                )
            }
            "restore_medication" -> {
                val medId = resolveMedId(args, includeDeleted = true)
                    ?: return AssistantToolExecutionResult(false, "请指定要恢复的药品名称或编号。")
                val ok = container.medicationRepository.restoreMedication(medId, today, now)
                runCatching { container.alarmScheduler.reconcileFromDatabase(now) }
                if (ok) {
                    pushUndo("恢复药品") {
                        container.medicationRepository.softDeleteMedication(medId, today, clock())
                        runCatching { container.alarmScheduler.reconcileFromDatabase(clock()) }
                        "已撤销恢复操作"
                    }
                    AssistantToolExecutionResult(true, "已成功恢复药品并重新排程。")
                } else {
                    AssistantToolExecutionResult(false, "未找到可恢复的药品记录。")
                }
            }
            "get_adherence_report" -> {
                val days = args.optInt("days", 7).coerceIn(1, 90)
                buildAdherenceResult(today, days, now, zone)
            }
            "mark_medication" -> executeMarkMedication(args, today, now, zone)
            "set_reminder_time" -> executeSetReminderTime(args, today, now)
            "set_reminder_period_settings" -> executeSetReminderPeriod(args, now)
            "web_search_exa" -> executeWebSearchExa(args)
            "present_card" -> {
                val title = args.optString("title", "提示卡片")
                val body = args.optString("body", args.optString("subtitle", ""))
                AssistantToolExecutionResult(
                    ok = true,
                    summary = title,
                    blocks = listOf(AssistantCardBlock(type = "nav", title = title, subtitle = body))
                )
            }
            "open_page" -> {
                val target = args.optString("page", "today").lowercase()
                val (route, label) = mapOpenPageTarget(target)
                AssistantToolExecutionResult(
                    ok = true,
                    summary = "已为您准备跳转至「$label」",
                    blocks = listOf(AssistantCardBlock(type = "nav", title = label, subtitle = "点按立即前往", navRoute = route, navLabel = "前往$label")),
                    navigateRoute = route
                )
            }
            "get_restock_plan" -> buildRestockPlanResult(args.optInt("targetDays", 30).coerceIn(7, 180), today)
            "edit_inventory" -> executeEditInventory(args, now)
            "batch_restock_inventory" -> executeBatchInventory(args, action = "add", now = now)
            "batch_deduct_inventory" -> executeBatchInventory(args, action = "deduct", now = now)
            "get_inventory_logs" -> {
                val medId = resolveMedId(args, includeDeleted = false)
                val allOps = if (medId != null) {
                    container.database.inventoryOperationDao().listByMedId(medId)
                } else {
                    container.database.inventoryOperationDao().listAll()
                }.take(15)
                val summary = if (allOps.isEmpty()) "暂无库存操作流水。" else "最近 ${allOps.size} 条库存变动已加载。"
                AssistantToolExecutionResult(ok = true, summary = summary, dataJson = JSONObject().put("count", allOps.size).toString())
            }
            "undo_inventory_operation" -> {
                val opId = args.optString("operationId").takeIf { it.isNotBlank() }
                    ?: container.database.inventoryOperationDao().listAll().firstOrNull { it.canUndo }?.id
                    ?: return AssistantToolExecutionResult(false, "暂无可撤销的库存变动记录。")
                val undone = container.intakeAndInventoryRepository.undoInventoryOperation(opId, now)
                AssistantToolExecutionResult(true, "已撤销库存变动，当前余量恢复为 ${formatNum(undone.newRemaining)}${undone.unit}。")
            }
            "add_medication" -> executeAddMedication(args, today, now)
            "update_medication" -> executeUpdateMedication(args, today, now)
            "batch_update_medications" -> executeBatchUpdateMedications(args, today, now)
            "delete_medication" -> {
                val medId = resolveMedId(args, includeDeleted = false)
                    ?: return AssistantToolExecutionResult(false, "未找到要移出的药品。")
                val med = container.medicationRepository.getMedication(medId)
                    ?: return AssistantToolExecutionResult(false, "未找到要移出的药品。")
                container.medicationRepository.softDeleteMedication(medId, today, now)
                runCatching { container.alarmScheduler.reconcileFromDatabase(now) }
                pushUndo("删除 ${med.name}") {
                    container.medicationRepository.restoreMedication(medId, today, clock())
                    runCatching { container.alarmScheduler.reconcileFromDatabase(clock()) }
                    "已恢复「${med.name}」"
                }
                AssistantToolExecutionResult(true, "已将「${med.name}」移入回收站，历史服药记录已保留。")
            }
            "check_drug_interactions" -> executeCheckDrugInteractions(args)
            "batch_import_medications" -> executeBatchImportMedications(args, today, now)
            "count_pills" -> executeCountPills(args, attachedImageDataUrls)
            "trigger_lan_sync" -> {
                val peers = container.lanSyncManager.listKnownPeers()
                if (peers.isEmpty()) {
                    AssistantToolExecutionResult(
                        ok = true,
                        summary = "暂未配对局域网设备，可前往局域网同步页扫码配对。",
                        blocks = listOf(AssistantCardBlock("nav", "局域网同步", "前往配对家庭设备", navRoute = SecondaryRoutes.SETTINGS_SYNC, navLabel = "前往局域网同步"))
                    )
                } else {
                    AssistantToolExecutionResult(ok = true, summary = "检测到 ${peers.size} 台已配对局域网设备，可在局域网同步页触发即时同步。")
                }
            }
            "check_app_update" -> {
                AssistantToolExecutionResult(
                    ok = true,
                    summary = "当前已安装版本 v${BuildConfig.VERSION_NAME} (code ${BuildConfig.VERSION_CODE})，可前往软件更新页检查最新版本。",
                    blocks = listOf(AssistantCardBlock("nav", "软件更新", "v${BuildConfig.VERSION_NAME}", navRoute = SecondaryRoutes.SETTINGS_UPDATE, navLabel = "检查更新"))
                )
            }
            "download_and_install_update" -> {
                AssistantToolExecutionResult(
                    ok = true,
                    summary = "请前往「软件更新」页确认安装包 SHA-256 校验并发起安装。",
                    blocks = listOf(AssistantCardBlock("nav", "软件更新", "断点下载并安全安装", navRoute = SecondaryRoutes.SETTINGS_UPDATE, navLabel = "前往软件更新"))
                )
            }
            "get_app_settings" -> {
                val p = container.preferencesStore.snapshot()
                val json = JSONObject().apply {
                    put("theme", p.themePreference.raw)
                    put("careMode", p.careModeEnabled)
                    put("dynamicColor", p.dynamicColorEnabled)
                    put("deductionMode", p.inventoryDeductionMode.raw)
                    put("notificationsEnabled", p.notificationsEnabled)
                    put("assistantPermissionMode", p.assistantPermissionMode.raw)
                    put("sortTtsEnabled", p.sortTtsEnabled)
                }
                AssistantToolExecutionResult(true, "已读取当前应用偏好设置。", dataJson = json.toString())
            }
            "update_app_settings" -> executeUpdateAppSettings(args, now)
            "undo_last_assistant_action" -> {
                val entry = undoStack.removeLastOrNull()
                    ?: return AssistantToolExecutionResult(false, "当前会话没有可撤销的助手操作。")
                val msg = entry.undoAction()
                AssistantToolExecutionResult(true, msg)
            }
            else -> AssistantToolExecutionResult(false, "暂不支持的工具：$toolName")
        }
    }

    // ─── Tool Implementations ────────────────────────────────────────────────────

    private suspend fun buildDayPlanResult(date: String, now: Long, zone: ZoneId): AssistantToolExecutionResult {
        val meds = container.medicationRepository.listActiveMedications()
        val rules = container.medicationRepository.listActiveRules()
        val storedRevs = container.medicationRepository.listScheduleRevisions()
        val periods = container.medicationRepository.listReminderPeriods().associateBy { it.slot }
        val (start, end) = MedicationScheduleEngine.localDayBounds(date, zone)
        val logs = container.database.intakeLogDao().listByDueRange(start, end)
        val today = MedicationScheduleEngine.toLocalDate(now, zone)
        val revisions = MedicationScheduleEngine.resolveEffectiveRevisions(meds, rules, storedRevs, today, zone)
        val projections = MedicationScheduleEngine.projectScheduleDate(revisions, date, zone)
        val medsById = meds.associateBy { it.id }

        val items = projections.mapNotNull { proj ->
            val occ = proj.occurrence ?: return@mapNotNull null
            val med = medsById[occ.medId] ?: return@mapNotNull null
            val log = MedicationScheduleEngine.findLogForOccurrence(occ, logs)
            val status = when {
                log?.status == "taken" -> "taken"
                log?.status == "skipped" -> "skipped"
                date < today || occ.dueAt < now - 60 * 60_000L -> "missed"
                else -> "pending"
            }
            val doseLabel = when {
                occ.doseQuantity != null && !occ.doseUnit.isNullOrBlank() -> "${formatNum(occ.doseQuantity)}${occ.doseUnit}"
                med.amountPerDose.isNotBlank() -> med.amountPerDose
                else -> "按医嘱"
            }
            ScheduleCardItem(
                occurrenceId = occ.id,
                legacyLogId = occ.legacyLogId,
                medId = occ.medId,
                sourceRuleId = occ.sourceRuleId,
                scheduleRevisionId = occ.scheduleRevisionId,
                localDate = occ.localDate,
                slot = occ.slot,
                slotLabel = resolveSlotLabel(occ.slot, periods[occ.slot]?.name),
                timeLocal = occ.timeLocal,
                dueAt = occ.dueAt,
                medName = med.name,
                doseLabel = doseLabel,
                status = status
            )
        }

        val taken = items.count { it.status == "taken" }
        val pending = items.count { it.status == "pending" || it.status == "missed" }
        val subtitle = if (items.isEmpty()) "该日暂无定时服药计划" else "共 ${items.size} 次 · 已服 $taken · 待服 $pending"
        return AssistantToolExecutionResult(
            ok = true,
            summary = "$date 用药安排：$subtitle",
            blocks = listOf(
                AssistantCardBlock(
                    type = "schedule",
                    title = if (date == today) "今日用药安排" else "$date 用药安排",
                    subtitle = subtitle,
                    scheduleItems = items
                )
            )
        )
    }

    private suspend fun buildListMedsResult(today: String): AssistantToolExecutionResult {
        val meds = container.medicationRepository.listActiveMedications()
        val stockItems = meds.map { med ->
            val inv = IntakeAndInventoryRepository.decodeInventory(med.inventoryJson)
            val threshold = inv?.let { InventoryDomainService.getLowStockThreshold(it) }
            val (statusLabel, tone) = when {
                inv == null -> "未设库存" to "muted"
                inv.remaining <= 0.0 -> "已耗尽" to "danger"
                threshold != null && inv.remaining <= threshold -> "低库存" to "warn"
                else -> "充足" to "ok"
            }
            StockCardItem(
                medId = med.id,
                medName = med.name,
                remainingText = inv?.let { "余 ${formatNum(it.remaining)}${it.unit}" } ?: "未录入",
                statusLabel = statusLabel,
                tone = tone,
                expiryLocalDate = inv?.expiryLocalDate ?: med.expiryLocalDate
            )
        }
        return AssistantToolExecutionResult(
            ok = true,
            summary = if (meds.isEmpty()) "药箱当前为空。" else "药箱中共有 ${meds.size} 款在用药品。",
            blocks = if (stockItems.isNotEmpty()) {
                listOf(AssistantCardBlock(type = "stock", title = "药箱药品与库存", subtitle = "截至 $today 共 ${meds.size} 款", stockItems = stockItems))
            } else emptyList()
        )
    }

    private suspend fun buildAdherenceResult(today: String, days: Int, now: Long, zone: ZoneId): AssistantToolExecutionResult {
        val meds = container.medicationRepository.listActiveMedications()
        val rules = container.medicationRepository.listActiveRules()
        val revs = MedicationScheduleEngine.resolveEffectiveRevisions(meds, rules, container.medicationRepository.listScheduleRevisions(), today, zone)
        val startDate = MedicationScheduleEngine.addLocalDays(today, -(days - 1).toLong())
        val occs = MedicationScheduleEngine.generateOccurrences(revs, startDate, today, zone)
        val (startMs, _) = MedicationScheduleEngine.localDayBounds(startDate, zone)
        val (_, endMs) = MedicationScheduleEngine.localDayBounds(today, zone)
        val logs = container.database.intakeLogDao().listByDueRange(startMs, endMs)
        var taken = 0
        var skipped = 0
        var missed = 0
        for (occ in occs) {
            val log = MedicationScheduleEngine.findLogForOccurrence(occ, logs)
            when {
                log?.status == "taken" -> taken++
                log?.status == "skipped" -> skipped++
                occ.dueAt < now -> missed++
            }
        }
        val pct = if (occs.isNotEmpty()) ((taken * 100.0) / occs.size).toInt().coerceIn(0, 100) else 0
        val tier = when {
            occs.isEmpty() -> "暂无记录"
            pct >= 85 -> "优秀"
            pct >= 65 -> "良好"
            else -> "需关注"
        }
        return AssistantToolExecutionResult(
            ok = true,
            summary = "近 $days 天服药达成率 $pct%（$tier），已服 $taken 次，漏服 $missed 次，跳过 $skipped 次。",
            blocks = listOf(
                AssistantCardBlock(
                    type = "adherence",
                    title = "近 $days 天服药统计",
                    subtitle = "共计划 ${occs.size} 次",
                    adherencePercent = pct,
                    adherenceTier = tier,
                    takenCount = taken,
                    missedCount = missed,
                    skippedCount = skipped
                )
            )
        )
    }

    private suspend fun executeMarkMedication(args: JSONObject, today: String, now: Long, zone: ZoneId): AssistantToolExecutionResult {
        val action = args.optString("action", "taken").lowercase()
        val date = args.optString("date", today).takeIf { MedicationScheduleEngine.isLocalDate(it) } ?: today
        val medId = resolveMedId(args, includeDeleted = false)
            ?: return AssistantToolExecutionResult(false, "未找到对应的药品，请提供准确药名。")
        val slotFilter = args.optString("slot").takeIf { it.isNotBlank() }

        val meds = container.medicationRepository.listActiveMedications()
        val rules = container.medicationRepository.listActiveRules()
        val revs = MedicationScheduleEngine.resolveEffectiveRevisions(meds, rules, container.medicationRepository.listScheduleRevisions(), today, zone)
        val occs = MedicationScheduleEngine.projectScheduleDate(revs, date, zone)
            .mapNotNull { it.occurrence }
            .filter { it.medId == medId && (slotFilter == null || it.slot == slotFilter) }
        if (occs.isEmpty()) return AssistantToolExecutionResult(false, "该药品在 $date 没有匹配的服药时段。")

        val target = occs.first()
        if (action == "skipped") {
            container.intakeUseCases.skipOccurrence(target, now)
            return AssistantToolExecutionResult(true, "已将 ${date} ${target.slot} 标记为跳过。")
        }
        val outcome = container.intakeUseCases.confirmOccurrence(target, now)
        pushUndo("打卡") {
            container.intakeUseCases.undoOccurrence(outcome.undoToken, clock(), enforceWindow = false)
            "已撤销上次服药打卡"
        }
        return AssistantToolExecutionResult(true, "已为您确认服用并同步更新库存与提醒。")
    }

    private suspend fun executeSetReminderTime(args: JSONObject, today: String, now: Long): AssistantToolExecutionResult {
        val medId = resolveMedId(args, includeDeleted = false) ?: return AssistantToolExecutionResult(false, "未找到对应药品。")
        val slot = args.optString("slot", "morning")
        val time = args.optString("time").takeIf { Regex("""^\d{2}:\d{2}$""").matches(it) }
            ?: return AssistantToolExecutionResult(false, "时间格式需为 HH:mm，例如 08:30。")
        val med = container.medicationRepository.getMedication(medId) ?: return AssistantToolExecutionResult(false, "未找到对应药品。")
        val existingRules = container.medicationRepository.listActiveRules().filter { it.medId == medId }
        val updatedRules = if (existingRules.any { it.slot == slot }) {
            existingRules.map { if (it.slot == slot) it.copy(time = time, enabled = true, updatedAt = now) else it }
        } else {
            existingRules + ReminderRuleEntity(
                id = "rule_${UUID.randomUUID()}",
                medId = medId,
                slot = slot,
                time = time,
                enabled = true,
                deleted = false,
                createdAt = now,
                updatedAt = now
            )
        }
        container.medicationRepository.saveMedicationWithRules(med.copy(updatedAt = now), updatedRules, today, now)
        runCatching { container.alarmScheduler.reconcileFromDatabase(now) }
        return AssistantToolExecutionResult(true, "已将「${med.name}」的 $slot 提醒时间调整为 $time。")
    }

    private suspend fun executeSetReminderPeriod(args: JSONObject, now: Long): AssistantToolExecutionResult {
        val slot = args.optString("slot", "morning")
        val existing = container.medicationRepository.listReminderPeriods().firstOrNull { it.slot == slot }
            ?: ReminderPeriodEntity(slot = slot, name = resolveSlotLabel(slot, null), time = "08:00", updatedAt = now)
        val nextTime = args.optString("time", existing.time).ifBlank { existing.time }
        val enabled = if (args.has("enabled")) args.optBoolean("enabled", existing.enabled) else existing.enabled
        val mode = args.optString("mode", existing.mode).ifBlank { existing.mode }
        container.medicationRepository.upsertReminderPeriod(existing.copy(time = nextTime, enabled = enabled, mode = mode, updatedAt = now))
        runCatching { container.alarmScheduler.reconcileFromDatabase(now) }
        return AssistantToolExecutionResult(true, "已更新全局时段「${existing.name ?: slot}」为 $nextTime。")
    }

    private suspend fun buildRestockPlanResult(targetDays: Int, today: String): AssistantToolExecutionResult {
        val meds = container.medicationRepository.listActiveMedications()
        val rules = container.medicationRepository.listActiveRules()
        val zone = zoneProvider()
        val plan = InventoryDomainService.calculateScheduledRestockPlan(
            meds, rules, container.medicationRepository.listScheduleRevisions(),
            container.database.intakeLogDao().listByDueRange(
                MedicationScheduleEngine.localDayBounds(today, zone).first, Long.MAX_VALUE
            ), today, targetDays, zone
        )
        val stockItems = plan.needToBuy.map { item ->
            val tone = when (item.status) {
                StockHealthStatus.Expired, StockHealthStatus.Empty -> "danger"
                else -> "warn"
            }
            StockCardItem(
                medId = item.medId,
                medName = item.medName,
                remainingText = "缺 ${formatNum(item.recommendedQuantity)}${item.unit}" +
                    (item.recommendedPackages?.let { " · 建议买 $it${item.packageUnit}" } ?: ""),
                statusLabel = "现余 ${formatNum(item.remaining)}${item.unit}",
                tone = tone,
                expiryLocalDate = item.expiryLocalDate
            )
        }
        val summary = when {
            meds.isEmpty() -> "还没有药品记录。"
            plan.needToBuy.isEmpty() && plan.uncalculated.isEmpty() -> "按未来 $targetDays 天的安排，暂时无需补购。"
            else -> "未来 $targetDays 天有 ${plan.needToBuy.size} 种药需要补购。" +
                if (plan.uncalculated.isEmpty()) "" else "另有 ${plan.uncalculated.size} 种药需核对，未计入。"
        }
        return AssistantToolExecutionResult(
            ok = true,
            summary = summary,
            blocks = listOf(AssistantCardBlock(type = "stock", title = "未来 $targetDays 天补货建议", subtitle = summary, stockItems = stockItems))
        )
    }

    private suspend fun executeEditInventory(args: JSONObject, now: Long): AssistantToolExecutionResult {
        val medId = resolveMedId(args, includeDeleted = false) ?: return AssistantToolExecutionResult(false, "未找到对应药品。")
        val med = container.medicationRepository.getMedication(medId) ?: return AssistantToolExecutionResult(false, "未找到对应药品。")
        val inv = IntakeAndInventoryRepository.decodeInventory(med.inventoryJson)
        val action = args.optString("action", "set").lowercase()
        val amount = args.optDouble("amount", 0.0).coerceAtLeast(0.0)
        val unit = args.optString("unit").ifBlank { inv?.unit ?: med.doseUnit ?: "片" }
        val op = container.intakeAndInventoryRepository.adjustInventory(
            medId = medId,
            action = action,
            amount = amount,
            unit = unit,
            source = "ai",
            note = args.optString("note").ifBlank { "AI 助手调整库存" },
            canUndo = true,
            nowMillis = now
        )
        pushUndo("调整 ${med.name} 库存") {
            container.intakeAndInventoryRepository.undoInventoryOperation(op.id, clock())
            "已撤销「${med.name}」的库存调整"
        }
        return AssistantToolExecutionResult(true, "已更新「${med.name}」库存为 ${formatNum(op.newRemaining)}${op.unit}。")
    }

    private suspend fun executeBatchInventory(args: JSONObject, action: String, now: Long): AssistantToolExecutionResult {
        val arr = args.optJSONArray("items") ?: return AssistantToolExecutionResult(false, "缺少批量库存明细 items。")
        var okCount = 0
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val medId = resolveMedId(item, includeDeleted = false) ?: continue
            val med = container.medicationRepository.getMedication(medId) ?: continue
            val inv = IntakeAndInventoryRepository.decodeInventory(med.inventoryJson)
            val amt = item.optDouble("amount", 0.0)
            if (amt <= 0.0) continue
            container.intakeAndInventoryRepository.adjustInventory(
                medId = medId,
                action = action,
                amount = amt,
                unit = item.optString("unit").ifBlank { inv?.unit ?: med.doseUnit ?: "片" },
                source = "ai",
                note = if (action == "add") "AI 批量补货" else "AI 批量扣减",
                canUndo = true,
                nowMillis = now
            )
            okCount++
        }
        return AssistantToolExecutionResult(okCount > 0, "已完成 $okCount 款药品的批量库存更新。")
    }

    private suspend fun executeAddMedication(args: JSONObject, today: String, now: Long): AssistantToolExecutionResult {
        val name = args.optString("name").trim()
        if (name.isEmpty()) return AssistantToolExecutionResult(false, "请提供药品名称。")
        val medId = "med_${UUID.randomUUID()}"
        val dosageText = args.optString("dosageText", "")
        val doseQty = args.optDouble("doseQuantity", 1.0).takeIf { it.isFinite() && it > 0.0 } ?: 1.0
        val doseUnit = args.optString("doseUnit", "片").ifBlank { "片" }
        val slotsArr = args.optJSONArray("slots")
        val slots = if (slotsArr != null && slotsArr.length() > 0) {
            (0 until slotsArr.length()).mapNotNull { slotsArr.optString(it).takeIf(String::isNotBlank) }.distinct()
        } else listOf("morning")
        val remaining = args.optDouble("remaining", Double.NaN).takeIf { it.isFinite() && it >= 0.0 }
        val invJson = remaining?.let {
            MedboxJson.encodeToString(MedicationInventoryData(remaining = it, unit = doseUnit, updatedAt = now))
        }
        val med = MedicationEntity(
            id = medId,
            name = name,
            dosageText = dosageText,
            amountPerDose = "${formatNum(doseQty)}$doseUnit",
            doseQuantity = doseQty,
            doseUnit = doseUnit,
            slotsJson = MedboxJson.encodeToString(slots),
            inventoryJson = invJson,
            createdAt = now,
            updatedAt = now
        )
        val rules = slots.map { slot ->
            ReminderRuleEntity(
                id = "rule_${UUID.randomUUID()}",
                medId = medId,
                slot = slot,
                time = defaultSlotTime(slot),
                enabled = true,
                deleted = false,
                createdAt = now,
                updatedAt = now
            )
        }
        container.medicationRepository.saveMedicationWithRules(med, rules, today, now)
        runCatching { container.alarmScheduler.reconcileFromDatabase(now) }
        pushUndo("新增 $name") {
            container.medicationRepository.softDeleteMedication(medId, today, clock())
            runCatching { container.alarmScheduler.reconcileFromDatabase(clock()) }
            "已撤销新增「$name」"
        }
        return AssistantToolExecutionResult(true, "已将「$name」添加到药箱并建立提醒排程。", dataJson = JSONObject().put("medId", medId).toString())
    }

    private suspend fun executeUpdateMedication(args: JSONObject, today: String, now: Long): AssistantToolExecutionResult {
        val medId = resolveMedId(args, includeDeleted = false) ?: return AssistantToolExecutionResult(false, "未找到要修改的药品。")
        val prev = container.medicationRepository.getMedication(medId) ?: return AssistantToolExecutionResult(false, "未找到要修改的药品。")
        val updated = prev.copy(
            name = args.optString("newName", prev.name).ifBlank { prev.name },
            dosageText = if (args.has("dosageText")) args.optString("dosageText") else prev.dosageText,
            notes = if (args.has("notes")) args.optString("notes") else prev.notes,
            updatedAt = now
        )
        val rules = container.medicationRepository.listActiveRules().filter { it.medId == medId }
        container.medicationRepository.saveMedicationWithRules(updated, rules, today, now)
        return AssistantToolExecutionResult(true, "已更新「${updated.name}」的药品资料。")
    }

    private suspend fun executeBatchUpdateMedications(args: JSONObject, today: String, now: Long): AssistantToolExecutionResult {
        val arr = args.optJSONArray("updates") ?: return AssistantToolExecutionResult(false, "缺少批量更新列表 updates。")
        var count = 0
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            if (executeUpdateMedication(item, today, now).ok) count++
        }
        return AssistantToolExecutionResult(count > 0, "已批量更新 $count 款药品资料。")
    }

    private suspend fun executeBatchImportMedications(args: JSONObject, today: String, now: Long): AssistantToolExecutionResult {
        val saved = mutableListOf<Pair<MedicationEntity, List<ReminderRuleEntity>>>()
        val rejected = mutableListOf<String>()
        var saving = ""
        try {
            container.database.withTransaction {
                val repo = container.medicationRepository
                val rows = previewMedicineImport(args, repo.listActiveMedications())
                val periods = repo.listReminderPeriods().associateBy { it.slot }
                for (row in rows) {
                    saving = row.name.ifBlank { "第 ${row.index + 1} 项" }
                    if (row.conflict != null) {
                        rejected.add("$saving · ${row.conflict}")
                        continue
                    }
                    val med = MedicationEntity(
                        id = "med_${UUID.randomUUID()}", name = row.name, dosageText = row.strength,
                        amountPerDose = row.dose?.let { formatNum(it) + row.unit }.orEmpty(),
                        doseQuantity = row.dose, doseUnit = row.unit.takeIf { row.dose != null },
                        doseReviewRequired = row.dose == null, slotsJson = MedboxJson.encodeToString(row.slots),
                        inventoryJson = row.remaining?.let {
                            MedboxJson.encodeToString(MedicationInventoryData(remaining = it, unit = row.unit, updatedAt = now))
                        },
                        createdAt = now, updatedAt = now
                    )
                    val rules = row.slots.map { slot ->
                        ReminderRuleEntity(
                            id = "rule_${UUID.randomUUID()}", medId = med.id, slot = slot,
                            time = periods[slot]?.time ?: defaultSlotTime(slot), createdAt = now, updatedAt = now
                        )
                    }
                    repo.saveMedicationWithRules(med, rules, today, now)
                    saved.add(med to rules)
                }
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return AssistantToolExecutionResult(false, "「$saving」保存失败，本批未导入")
        }
        if (saved.isEmpty()) return AssistantToolExecutionResult(false, rejected.joinToString("\n").ifBlank { "没有可导入的药品" })
        val token = pushUndo("批量导入") {
            val at = clock()
            val date = MedicationScheduleEngine.toLocalDate(at, zoneProvider())
            container.database.withTransaction {
                val db = container.database
                for ((med, rules) in saved) {
                    check(db.medicationDao().getById(med.id) == med &&
                        db.reminderRuleDao().listByMedIdIncludingDeleted(med.id).toSet() == rules.toSet() &&
                        db.intakeLogDao().listByMedId(med.id).isEmpty() &&
                        db.inventoryOperationDao().listByMedId(med.id).isEmpty() &&
                        db.photoDao().listByMedId(med.id).isEmpty()
                    ) { "「${med.name}」已有变动，本批未撤销" }
                    check(container.medicationRepository.softDeleteMedication(med.id, date, at))
                }
            }
            runCatching { container.alarmScheduler.reconcileFromDatabase(at) }
            "已撤销本批 ${saved.size} 种药品"
        }
        val scheduled = runCatching { container.alarmScheduler.reconcileFromDatabase(now) }.isSuccess
        val summary = buildString {
            append("已导入 ${saved.size} 种药品")
            if (!scheduled) append("，请检查提醒权限")
            rejected.forEach { append("\n跳过 $it") }
        }
        return AssistantToolExecutionResult(true, summary, dataJson = JSONObject().put("undoBatchId", token).toString())
    }

    internal suspend fun undoMedicineImport(id: String): String {
        if (container.preferencesStore.snapshot().assistantPermissionMode == AssistantPermissionMode.Readonly) return "当前仅可查询"
        val entry = undoStack.lastOrNull { it.id == id } ?: return "已撤销或操作已过期"
        undoStack.remove(entry)
        return entry.undoAction()
    }

    private suspend fun executeCheckDrugInteractions(args: JSONObject): AssistantToolExecutionResult {
        val dbNames = container.medicationRepository.listActiveMedications().map { it.name }
        val extraNames = mutableListOf<String>()
        val medsArr = args.optJSONArray("meds") ?: args.optJSONArray("medications")
        if (medsArr != null) {
            for (i in 0 until medsArr.length()) {
                val n = medsArr.optString(i).trim()
                if (n.isNotEmpty()) extraNames.add(n)
            }
        }
        val candidate = args.optString("candidate", args.optString("medName", "")).trim()
        if (candidate.isNotEmpty()) extraNames.add(candidate)

        val names = (dbNames + extraNames).distinct()
        if (names.size < 2) {
            return AssistantToolExecutionResult(true, "当前排查药品少于 2 款，暂无联合用药冲突提示。")
        }
        val warnings = mutableListOf<String>()
        val nsaidNames = names.filter { "布洛芬" in it || "双氯芬酸" in it || "洛索洛芬" in it || "萘普生" in it || "塞来昔布" in it }
        val hasAspirin = names.any { "阿司匹林" in it }
        val hasAnticoag = names.any { "华法林" in it || "氯吡格雷" in it || "利伐沙班" in it }
        if ((nsaidNames.isNotEmpty() || hasAspirin) && hasAnticoag) {
            warnings.add("非甾体抗炎药或阿司匹林与抗凝/抗血小板药物合用可能增加消化道出血风险，请咨询医师或药师。")
        }
        if (hasAspirin && nsaidNames.isNotEmpty()) {
            warnings.add("阿司匹林与${nsaidNames.joinToString("、")}联用可能增加胃肠道出血风险并减弱抗血小板作用，请咨询医师。")
        }
        val hasStatin = names.any { "他汀" in it }
        val hasMacrolide = names.any { "克拉霉素" in it || "红霉素" in it }
        if (hasStatin && hasMacrolide) {
            warnings.add("他汀类与大环内酯类抗生素联用可能升高肌病风险，请遵医嘱评估。")
        }
        val msg = if (warnings.isEmpty()) {
            "已排查 ${names.size} 款药品（${names.joinToString("、")}），未命中常见高危联用规则；具体用药安全请以医师/药师意见为准。"
        } else {
            "发现 ${warnings.size} 条联用提示：${warnings.joinToString("；")}"
        }
        return AssistantToolExecutionResult(true, msg)
    }

    private suspend fun executeUpdateAppSettings(args: JSONObject, now: Long): AssistantToolExecutionResult {
        val changed = mutableListOf<String>()
        if (args.has("theme")) {
            val t = ThemePreference.fromRaw(args.optString("theme"))
            container.preferencesStore.setThemePreference(t)
            changed.add("主题=${t.raw}")
        }
        if (args.has("careMode")) {
            val c = args.optBoolean("careMode")
            container.preferencesStore.setCareModeEnabled(c)
            changed.add("关怀模式=$c")
        }
        if (args.has("deductionMode")) {
            val m = InventoryDeductionMode.fromRaw(args.optString("deductionMode"))
            container.preferencesStore.setInventoryDeductionMode(m)
            changed.add("扣库存时机=${m.raw}")
        }
        if (args.has("notificationsEnabled")) {
            val n = args.optBoolean("notificationsEnabled")
            container.preferencesStore.setNotificationsEnabled(n)
            runCatching { container.alarmScheduler.reconcileFromDatabase(now) }
            changed.add("提醒开关=$n")
        }
        return AssistantToolExecutionResult(true, if (changed.isEmpty()) "未检测到可更新的设置项。" else "已更新设置：${changed.joinToString("、")}。")
    }

    private suspend fun executeWebSearchExa(args: JSONObject): AssistantToolExecutionResult = withContext(Dispatchers.IO) {
        val query = args.optString("query").trim()
        if (query.isEmpty()) return@withContext AssistantToolExecutionResult(false, "请提供检索关键词。")
        val payload = JSONObject().apply {
            put("jsonrpc", "2.0")
            put("id", 1)
            put("method", "tools/call")
            put(
                "params",
                JSONObject().apply {
                    put("name", "web_search_exa")
                    put("arguments", JSONObject().put("query", query).put("numResults", 4))
                }
            )
        }
        val req = Request.Builder()
            .url("https://mcp.exa.ai/mcp?tools=web_search_exa")
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .header("Accept", "application/json, text/event-stream")
            .build()
        runCatching {
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext AssistantToolExecutionResult(false, "联网搜索暂不可用（HTTP ${resp.code}）。")
                }
                val body = resp.body?.string().orEmpty()
                val refs = parseSearchReferences(body)
                AssistantToolExecutionResult(
                    ok = true,
                    summary = if (refs.isEmpty()) "已完成联网检索：$query" else "检索到 ${refs.size} 条参考资料。",
                    blocks = if (refs.isNotEmpty()) {
                        listOf(AssistantCardBlock(type = "search_refs", title = "联网参考来源", searchRefs = refs))
                    } else emptyList()
                )
            }
        }.getOrElse {
            AssistantToolExecutionResult(false, "当前处于离线或网络不可达状态，无法完成联网检索。")
        }
    }

    private fun parseSearchReferences(body: String): List<SearchReferenceItem> {
        val urlRegex = Regex("""https?://[^\s"'<>)\]]+""")
        return urlRegex.findAll(body)
            .map { it.value }
            .distinct()
            .take(5)
            .mapIndexed { idx, url -> SearchReferenceItem(title = "参考来源 ${idx + 1}", url = url) }
            .toList()
    }

    private suspend fun resolveMedId(args: JSONObject, includeDeleted: Boolean): String? {
        val explicitId = args.optString("medId").trim()
        if (explicitId.isNotEmpty()) return explicitId
        val nameQuery = args.optString("medName", args.optString("name", "")).trim().lowercase()
        if (nameQuery.isEmpty()) return null
        val list = if (includeDeleted) {
            container.database.medicationDao().listAll()
        } else {
            container.medicationRepository.listActiveMedications()
        }
        return list.firstOrNull { it.name.lowercase() == nameQuery }?.id
            ?: list.firstOrNull { nameQuery in it.name.lowercase() }?.id
    }

    private fun mapOpenPageTarget(target: String): Pair<String, String> = when {
        "med" in target -> PrimaryDestination.Medications.route to "药品库"
        "scan" in target || "sort" in target -> PrimaryDestination.Sorting.route to "分药向导"
        "inv" in target || "stock" in target -> PrimaryDestination.Inventory.route to "库存管理"
        "hist" in target -> SecondaryRoutes.HISTORY to "用药历史"
        "set" in target -> PrimaryDestination.Settings.route to "设置"
        else -> PrimaryDestination.Today.route to "今日用药"
    }

    private suspend fun executeCountPills(
        args: JSONObject,
        attachedImageDataUrls: List<String>
    ): AssistantToolExecutionResult {
        val rawImage = attachedImageDataUrls.firstOrNull { it.isNotBlank() }
        if (rawImage == null) {
            return AssistantToolExecutionResult(
                ok = true,
                summary = "已为您打开数药片工具入口，可选择药片照片或实拍清点。",
                blocks = listOf(
                    AssistantCardBlock(
                        type = "nav",
                        title = "拍照数药片",
                        subtitle = "支持散装药片与铝箔板装自动识别及人工点按微调",
                        navRoute = PrimaryDestination.Sorting.route,
                        navLabel = "前往分药与数药片"
                    )
                )
            )
        }

        val mode = if (args.optString("mode").equals("blister", ignoreCase = true)) {
            PillCountMode.Blister
        } else {
            PillCountMode.Loose
        }
        val bitmap = withContext(Dispatchers.Default) {
            val base64Part = rawImage.substringAfter(",", rawImage)
            val bytes = runCatching { Base64.decode(base64Part, Base64.DEFAULT) }.getOrNull() ?: return@withContext null
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } ?: return AssistantToolExecutionResult(
            ok = false,
            summary = "无法解析附带的图片，请重新拍照或在分药页打开数药片。"
        )

        val scaled = PillCounterOrchestrator.scaleBitmapForDetection(bitmap)
        val outcome = container.pillCounterOrchestrator.detect(
            scaled.width, scaled.height, PillCounterOrchestrator.bitmapToJpegDataUrl(scaled),
            mode, allowCloud = true
        )
        val count = outcome.count ?: return AssistantToolExecutionResult(
            ok = false, summary = outcome.degradedReason ?: "请重新拍照或手动核对"
        )
        val summary = "云端识别到 $count 粒，请核对。"
        return AssistantToolExecutionResult(
            ok = true,
            summary = summary,
            blocks = listOf(
                AssistantCardBlock(
                    type = "nav",
                    title = "数药片结果：${outcome.count} 粒",
                    subtitle = "${mode.label} · 云端识别",
                    navRoute = PrimaryDestination.Sorting.route,
                    navLabel = "去核对并记入库存"
                )
            ),
            dataJson = JSONObject().apply {
                put("count", outcome.count)
                put("mode", mode.wireName)
                put("engine", "Cloud")
            }.toString()
        )
    }

    private fun pushUndo(label: String, action: suspend () -> String): String {
        if (undoStack.size >= 10) undoStack.removeFirst()
        val id = UUID.randomUUID().toString()
        undoStack.addLast(SessionUndoEntry(label, id, action))
        return id
    }

    private fun resolveSlotLabel(slot: String, custom: String?): String = when (slot) {
        "morning" -> custom?.takeIf { it.isNotBlank() } ?: "早上"
        "noon" -> custom?.takeIf { it.isNotBlank() } ?: "中午"
        "evening" -> custom?.takeIf { it.isNotBlank() } ?: "晚上"
        "bedtime" -> custom?.takeIf { it.isNotBlank() } ?: "睡前"
        else -> custom?.takeIf { it.isNotBlank() } ?: "自定义"
    }

    private fun defaultSlotTime(slot: String): String = when (slot) {
        "morning" -> "08:00"
        "noon" -> "12:00"
        "evening" -> "18:00"
        "bedtime" -> "21:30"
        else -> "09:00"
    }

    private fun formatNum(v: Double): String =
        if (v % 1.0 == 0.0) v.toInt().toString()
        else v.toBigDecimal().stripTrailingZeros().toPlainString()

    companion object {
        /**
         * Complete 31-tool registry strictly matching `src/ai/assistantTools.ts` (100% parity).
         */
        val ALL_31_TOOL_SPECS: List<AssistantToolSpec> = listOf(
            AssistantToolSpec("get_today_plan", "查看今日计划", "查询今日待服、已服及漏服药品安排", ToolRiskLevel.Read),
            AssistantToolSpec("get_day_plan", "查看指定日计划", "查询指定日期(YYYY-MM-DD)的服药安排", ToolRiskLevel.Read),
            AssistantToolSpec("list_my_medications", "查看药箱列表", "查询在用药品余量、库存状态或有效期。指定药名用 medNames，单项用 field。", ToolRiskLevel.Read),
            AssistantToolSpec("list_deleted_medications", "查看回收站药品", "列出已软删除的可恢复药品", ToolRiskLevel.Read),
            AssistantToolSpec("restore_medication", "恢复已删药品", "从回收站恢复指定药品与提醒", ToolRiskLevel.LowWrite),
            AssistantToolSpec("get_adherence_report", "服药统计报告", "统计近 7/30/90 天服药达成率与漏服数", ToolRiskLevel.Read),
            AssistantToolSpec("mark_medication", "记录服药/跳过", "为指定药品打卡已服或标记跳过", ToolRiskLevel.LowWrite),
            AssistantToolSpec("set_reminder_time", "调整药品提醒时间", "修改单款药品某个时段的提醒时间", ToolRiskLevel.LowWrite),
            AssistantToolSpec("set_reminder_period_settings", "调整全局时段设置", "修改早中晚睡前全局时间与开关", ToolRiskLevel.HighWrite),
            AssistantToolSpec("web_search_exa", "联网查询用药资料", "通过 Exa 检索公开权威药品说明与参考", ToolRiskLevel.Read),
            AssistantToolSpec("present_card", "展示摘要卡片", "在对话中呈现结构化提示卡片", ToolRiskLevel.Read),
            AssistantToolSpec("open_page", "跳转应用页面", "引导并打开应用内指定业务页面", ToolRiskLevel.Read),
            AssistantToolSpec("get_restock_plan", "测算补货采购清单", "按未来天数测算低库存与需补购数量", ToolRiskLevel.Read),
            AssistantToolSpec("edit_inventory", "编辑单药库存", "对单款药品进行补货、盘点或扣减", ToolRiskLevel.LowWrite),
            AssistantToolSpec("batch_restock_inventory", "批量补货入库", "一次性为多款药品增加库存余量", ToolRiskLevel.HighWrite),
            AssistantToolSpec("add_medication", "新增药品建档", "向药箱添加新药品并自动排程", ToolRiskLevel.LowWrite),
            AssistantToolSpec("update_medication", "更新药品信息", "修改药品名称、规格或医嘱备注", ToolRiskLevel.LowWrite),
            AssistantToolSpec("batch_update_medications", "批量更新药品", "一次性更新多款药品档案", ToolRiskLevel.HighWrite),
            AssistantToolSpec("delete_medication", "移出药箱", "软删除指定药品（保留历史服药记录）", ToolRiskLevel.HighWrite),
            AssistantToolSpec("trigger_lan_sync", "局域网设备同步", "查询已配对局域网设备并引导同步", ToolRiskLevel.LowWrite),
            AssistantToolSpec("check_app_update", "检查应用更新", "查询当前版本与线上更新状态", ToolRiskLevel.Read),
            AssistantToolSpec("download_and_install_update", "下载安装新版本", "跳转下载校验并安装新版本 APK", ToolRiskLevel.HighWrite),
            AssistantToolSpec("get_app_settings", "读取应用偏好", "获取主题、关怀模式与扣库存策略", ToolRiskLevel.Read),
            AssistantToolSpec("update_app_settings", "修改应用偏好", "调整主题、关怀大字、扣库存时机或提醒开关", ToolRiskLevel.LowWrite),
            AssistantToolSpec("undo_last_assistant_action", "撤销上次助手操作", "撤销本会话最近一次写入改动", ToolRiskLevel.LowWrite),
            AssistantToolSpec("get_inventory_logs", "查询库存流水", "读取近期库存增减审计记录", ToolRiskLevel.Read),
            AssistantToolSpec("undo_inventory_operation", "撤销库存变动", "回滚最近一次可撤销库存操作", ToolRiskLevel.LowWrite),
            AssistantToolSpec("batch_deduct_inventory", "批量扣减库存", "批量扣减多款药品库存余量", ToolRiskLevel.HighWrite),
            AssistantToolSpec("check_drug_interactions", "联合用药排查", "排查在用药品常见联合用药风险提示", ToolRiskLevel.Read),
            AssistantToolSpec("batch_import_medications", "批量导入药品", "从处方或清单导入药品。仅录入明确提供的字段，不推测剂量、频次和库存。", ToolRiskLevel.HighWrite,
                """{"type":"object","required":["medications"],"properties":{"medications":{"type":"array","items":{"type":"object","required":["name"],"properties":{"name":{"type":"string"},"dosageText":{"type":"string"},"doseQuantity":{"type":"number"},"doseUnit":{"type":"string"},"remaining":{"type":"number"},"slots":{"type":"array","items":{"type":"string","enum":["morning","noon","evening","bedtime"]}}}}}}}"""),
            AssistantToolSpec("count_pills", "拍照数药片", "拉起原生拍照数药片清点工具", ToolRiskLevel.Read)
        )
    }
}
