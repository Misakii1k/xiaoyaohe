package com.medbox.app.nativeapp.ai

import kotlinx.serialization.Serializable

enum class ToolRiskLevel {
    Read,
    LowWrite,
    HighWrite
}

@Serializable
data class AssistantToolStep(
    val toolName: String,
    val label: String,
    val status: String, // "running" | "done" | "denied" | "error"
    val summary: String = ""
)

@Serializable
data class ScheduleCardItem(
    val occurrenceId: String,
    val legacyLogId: String,
    val medId: String,
    val sourceRuleId: String,
    val scheduleRevisionId: String? = null,
    val localDate: String,
    val slot: String,
    val slotLabel: String,
    val timeLocal: String,
    val dueAt: Long,
    val medName: String,
    val doseLabel: String,
    val status: String // "pending" | "taken" | "skipped" | "missed"
)

@Serializable
data class StockCardItem(
    val medId: String,
    val medName: String,
    val remainingText: String,
    val statusLabel: String,
    val tone: String, // "ok" | "warn" | "danger" | "muted"
    val expiryLocalDate: String? = null
)

@Serializable
data class SearchReferenceItem(
    val title: String,
    val url: String,
    val snippet: String = ""
)

@Serializable
data class AssistantCardBlock(
    val type: String, // "schedule" | "adherence" | "stock" | "search_refs" | "nav" | "restock"
    val title: String = "",
    val subtitle: String = "",
    val scheduleItems: List<ScheduleCardItem> = emptyList(),
    val stockItems: List<StockCardItem> = emptyList(),
    val searchRefs: List<SearchReferenceItem> = emptyList(),
    val adherencePercent: Int = 0,
    val adherenceTier: String = "",
    val takenCount: Int = 0,
    val missedCount: Int = 0,
    val skippedCount: Int = 0,
    val navRoute: String? = null,
    val navLabel: String? = null
)

data class PendingToolConfirmation(
    val id: String,
    val toolName: String,
    val displayLabel: String,
    val description: String,
    val argsJson: String,
    @kotlinx.serialization.Transient val pillPhoto: String? = null
)

data class AssistantToolExecutionResult(
    val ok: Boolean,
    val summary: String,
    val dataJson: String = "{}",
    val blocks: List<AssistantCardBlock> = emptyList(),
    val navigateRoute: String? = null,
    val requiresConfirmation: Boolean = false,
    val undoDescription: String? = null
)
