package com.medbox.app.nativeapp.ui.sorting

import androidx.room.withTransaction
import com.medbox.app.nativeapp.NativeAppContainer
import com.medbox.app.nativeapp.data.preferences.InventoryDeductionMode
import com.medbox.app.nativeapp.data.repository.MedboxJson
import com.medbox.app.nativeapp.domain.schedule.MedicationScheduleEngine as Schedule
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.time.LocalDate
import java.time.ZoneId

@Serializable
internal data class WeekDraft(
    val dates: List<String>, val index: Int, val ends: Map<String, Int>,
    val signature: List<String>
)

internal fun WeeklyPlan.signature() = listOf(deduct.toString()) + cards.flatMap { card ->
    listOf(card.id, card.name, card.spec, card.unit, card.limit.toString()) + card.cells.map {
        "${it.occurrence?.id}|${it.amount}|${it.note}"
    }
}

internal data class WeekState(
    val plan: WeeklyPlan? = null, val draft: WeekDraft? = null,
    val active: Boolean = false, val busy: Boolean = false, val notice: String = ""
)

internal class WeeklySorting(
    private val app: NativeAppContainer, private val scope: CoroutineScope,
    private val clock: () -> Long, private val zone: () -> ZoneId,
    private val file: android.util.AtomicFile = app.weeklyDraft,
    private val notify: (String) -> Unit
) {
    private val state = MutableStateFlow(WeekState())
    val ui = state.asStateFlow()
    private var loaded = false
    private fun today() = Schedule.toLocalDate(clock(), zone())

    private suspend fun readPlan(dates: List<String>): WeeklyPlan {
        val db = app.database
        val current = today()
        val deduct = app.preferencesStore.snapshot().inventoryDeductionMode == InventoryDeductionMode.Sort
        return db.withTransaction {
            val meds = db.medicationDao().listActive()
            val revisions = Schedule.resolveEffectiveRevisions(
                meds, db.reminderRuleDao().listActive(), db.scheduleRevisionDao().listAll(), current, zone()
            )
            val schedule = Schedule.generateOccurrences(revisions, dates.first(), dates.last(), zone())
            val uncertain = revisions.filter { "cycle-start-missing" in it.reviewFlags }.map { it.id }.toSet()
            val photos = db.photoDao().listAll().groupBy { it.medId }.mapValues { it.value.maxBy { p -> p.at }.filePath }
            val logs = db.intakeLogDao().listByDueRange(Schedule.localDayBounds(current, zone()).first, Long.MAX_VALUE)
            weeklyPlan(current, dates, meds, schedule.map {
                if (it.scheduleRevisionId in uncertain) it.copy(doseQuantity = null) else it
            }, logs, photos, deduct)
        }
    }

    fun refresh(start: String? = null, days: Int = 7, open: Boolean = false) {
        val old = state.value
        if (old.busy || old.active) return
        state.value = old.copy(busy = true)
        scope.launch {
            try {
                val current = today()
                val saved = if (loaded) old.draft else withContext(Dispatchers.IO) {
                    runCatching { MedboxJson.decodeFromString<WeekDraft>(file.readFully().decodeToString()) }.getOrNull()
                }
                loaded = true
                val dates = when {
                    start != null -> List(days.coerceIn(1, 7)) { LocalDate.parse(start).plusDays(it.toLong()).toString() }
                    saved != null -> saved.dates
                    old.plan != null -> old.plan.dates
                    else -> emptyList()
                }.takeIf { it.size in 1..7 && it.first() >= current }
                    ?: List(7) { LocalDate.parse(current).plusDays(it.toLong()).toString() }
                val plan = withContext(Dispatchers.IO) { readPlan(dates) }
                val prior = saved?.takeIf { it.dates == dates && it.signature == plan.signature() && it.index in 0..plan.cards.size }
                val changed = saved != null && prior == null
                val active = open && plan.cards.isNotEmpty() && !changed && plan == old.plan
                val draft = prior ?: if (active) WeekDraft(dates, 0, emptyMap(), plan.signature()) else null
                if (active && draft != null) withContext(Dispatchers.IO) { write(draft) }
                if (changed) file.delete()
                state.value = WeekState(plan, draft, active, notice = when {
                    changed -> "原草稿已失效，请对照已放的药重新核对，避免重复分装"
                    open && plan != old.plan -> "安排或库存有变化，请核对后再开始"
                    else -> ""
                })
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                state.value = old.copy(busy = false, notice = "暂时无法读取计划，请重试")
            }
        }
    }

    private fun write(draft: WeekDraft) {
        val stream = file.startWrite()
        try {
            stream.write(MedboxJson.encodeToString(draft).encodeToByteArray())
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
    }

    fun move(from: Int, to: Int, end: Int? = null) {
        val cur = state.value
        val draft = cur.draft ?: return
        val plan = cur.plan ?: return
        if (!cur.active || cur.busy || from != draft.index || to !in 0..plan.cards.size || to > from + 1) return
        val ends = if (end == null) draft.ends else {
            val card = plan.cards.getOrNull(from) ?: return
            draft.ends + (card.id to end.coerceIn(-1, card.limit))
        }
        val next = draft.copy(index = to, ends = ends)
        stop()
        state.value = cur.copy(busy = true)
        scope.launch {
            try {
                withContext(Dispatchers.IO) { write(next) }
                state.value = cur.copy(draft = next)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                state.value = cur
                notify("保存进度失败，请重试")
            }
        }
    }

    fun stop() = app.ttsController.stop()

    fun exit() {
        if (state.value.busy) return
        stop()
        state.value = state.value.copy(active = false)
        refresh()
    }

    fun discard() {
        if (state.value.busy || state.value.active) return
        file.delete()
        state.value = state.value.copy(draft = null, notice = "")
    }

    fun speak() {
        val cur = state.value
        val draft = cur.draft ?: return
        val plan = cur.plan ?: return
        val card = plan.cards.getOrNull(draft.index) ?: return
        val through = draft.ends[card.id] ?: card.limit
        val slots = listOf("早上", "中午", "晚上", "睡前")
        val text = card.cells.take(through + 1).withIndex().filter { it.value.amount > 0 }
            .groupBy { it.index / 4 }.map { (day, items) ->
                val date = LocalDate.parse(plan.dates[day])
                "${date.monthValue}月${date.dayOfMonth}日，" + items.joinToString("，") {
                    slots[it.index % 4] + num(it.value.amount) + card.unit
                }
            }.joinToString("。")
        app.ttsController.speak("${card.name}，本次分装${num(card.quantity(through))}${card.unit}。$text")
    }

    fun confirm() {
        val cur = state.value
        val plan = cur.plan ?: return
        val draft = cur.draft ?: return
        if (!cur.active || cur.busy || draft.index != plan.cards.size) return
        val selected = plan.selected(draft.ends)
        if (selected.isEmpty()) return
        state.value = cur.copy(busy = true)
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    app.database.withTransaction {
                        check(plan.dates.first() >= today() && plan == readPlan(plan.dates))
                        app.intakeAndInventoryRepository.recordPreDeductionBatch(
                            selected, if (plan.deduct) InventoryDeductionMode.Sort else InventoryDeductionMode.Intake, clock()
                        )
                    }
                    file.delete()
                }
                state.value = WeekState(plan = plan)
                refresh()
                notify(if (plan.deduct) "已按实际分装量扣库存" else "已保存分装记录，服药时扣库存")
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                state.value = cur.copy(active = false)
                refresh()
                notify("本批没有结算，请重新核对计划和余量")
            }
        }
    }
}
