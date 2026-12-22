package com.medbox.app.nativeapp.platform.tts

import android.content.Context
import android.media.AudioAttributes
import android.speech.tts.TextToSpeech
import com.medbox.app.nativeapp.data.preferences.SortTtsRate
import java.util.Locale

data class SortSpeechSlotEntry(
    val slot: String,
    val doseLabel: String
)

/**
 * Pure Kotlin Android TextToSpeech controller replacing Capacitor `MedboxTtsPlugin` and `sortTts.ts`.
 * Supports lazy init, Chinese locale fallback, QUEUE_FLUSH interruption, and normal/slow speech rate.
 */
class NativeTtsController(
    context: Context
) {
    private val appContext = context.applicationContext
    private val lock = Any()
    private var tts: TextToSpeech? = null
    private var initializing = false
    private var ready = false
    private var chineseSupported = false
    private var pendingText: String? = null
    private var pendingRate: Float = 1.0f

    fun speak(
        text: String,
        rate: SortTtsRate = SortTtsRate.Normal,
        interrupt: Boolean = true
    ): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false
        val rateValue = when (rate) {
            SortTtsRate.Normal -> 1.0f
            SortTtsRate.Slow -> 0.8f
        }
        synchronized(lock) {
            if (tts == null || initializing) {
                pendingText = trimmed
                pendingRate = rateValue
                ensureEngineLocked()
                return true
            }
            if (!ready || !chineseSupported) return false
            return speakLocked(trimmed, rateValue, interrupt)
        }
    }

    fun stop() {
        synchronized(lock) {
            pendingText = null
            runCatching { tts?.stop() }
        }
    }

    fun shutdown() {
        synchronized(lock) {
            pendingText = null
            runCatching {
                tts?.stop()
                tts?.shutdown()
            }
            tts = null
            ready = false
            initializing = false
        }
    }

    private fun ensureEngineLocked() {
        if (tts != null || initializing) return
        initializing = true
        runCatching {
            tts = TextToSpeech(appContext) { status ->
                synchronized(lock) {
                    initializing = false
                    val engine = tts
                    val engineOk = status == TextToSpeech.SUCCESS && engine != null
                    var zhOk = false
                    if (engineOk && engine != null) {
                        zhOk = selectChineseLocaleLocked(engine)
                        runCatching {
                            engine.setAudioAttributes(
                                AudioAttributes.Builder()
                                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                    .build()
                            )
                        }
                    }
                    ready = engineOk && zhOk
                    chineseSupported = zhOk
                    val queued = pendingText
                    val queuedRate = pendingRate
                    pendingText = null
                    if (ready && !queued.isNullOrBlank()) {
                        speakLocked(queued, queuedRate, interrupt = true)
                    }
                }
            }
        }.onFailure {
            initializing = false
            ready = false
            chineseSupported = false
            tts = null
        }
    }

    private fun selectChineseLocaleLocked(engine: TextToSpeech): Boolean {
        val candidates = listOf(Locale.SIMPLIFIED_CHINESE, Locale.CHINESE, Locale.TRADITIONAL_CHINESE)
        for (locale in candidates) {
            val result = runCatching { engine.setLanguage(locale) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
            if (result != TextToSpeech.LANG_MISSING_DATA && result != TextToSpeech.LANG_NOT_SUPPORTED) {
                return true
            }
        }
        return false
    }

    private fun speakLocked(text: String, rate: Float, interrupt: Boolean): Boolean {
        val engine = tts ?: return false
        if (!ready) return false
        return runCatching {
            engine.setSpeechRate(rate.coerceIn(0.5f, 1.5f))
            val mode = if (interrupt) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            engine.speak(text, mode, null, "medbox_native_${System.nanoTime()}") == TextToSpeech.SUCCESS
        }.getOrDefault(false)
    }

    companion object {
        private val SLOT_ORDER = listOf("morning", "noon", "evening", "bedtime")

        fun buildSortCardSpeechText(
            medName: String,
            entries: List<SortSpeechSlotEntry>,
            expired: Boolean = false,
            isRestDay: Boolean = false,
            slotLabels: Map<String, String> = emptyMap()
        ): String {
            val name = medName.trim().ifEmpty { "当前药品" }
            if (expired) return "$name，已过期，请勿分装"
            if (isRestDay) return "$name，今天停药，不用分"
            val bySlot = entries.associateBy { it.slot }
            val orderedKeys = (SLOT_ORDER + entries.map { it.slot }).distinct()
            val phrases = orderedKeys.mapNotNull { slot ->
                val entry = bySlot[slot] ?: return@mapNotNull null
                val label = slotLabels[slot] ?: defaultSlotLabel(slot)
                val dose = entry.doseLabel.trim().ifEmpty { "按医嘱" }
                "$label $dose"
            }
            return if (phrases.isEmpty()) {
                "$name，今天请按医嘱分药"
            } else {
                "$name，${phrases.joinToString("，")}"
            }
        }

        fun buildSortSummarySpeechText(sortedMedCount: Int): String =
            if (sortedMedCount > 0) "$sortedMedCount 盒药都分好了" else "本轮分药已结束"

        private fun defaultSlotLabel(slot: String): String = when (slot) {
            "morning" -> "早上"
            "noon" -> "中午"
            "evening" -> "晚上"
            "bedtime" -> "睡前"
            else -> "自定义时段"
        }
    }
}
