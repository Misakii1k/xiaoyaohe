package com.medbox.app.nativeapp.domain.sorting

import com.medbox.app.nativeapp.data.repository.MedboxJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.io.File

@Serializable
data class SortWizardDraft(
    val localDate: String,
    val currentMedIndex: Int = 0,
    val checkedOccurrenceIds: Set<String> = emptySet(),
    val completedMedIds: Set<String> = emptySet(),
    val updatedAt: Long = 0L
)

/**
 * Atomic JSON draft persistence for the sorting wizard so leaving the screen or process restarts
 * never lose per-slot sorting check progress for the current local day.
 */
class SortDraftStore(
    private val draftFile: File
) {
    fun loadForDate(localDate: String): SortWizardDraft? {
        if (!draftFile.isFile) return null
        return runCatching {
            val decoded = MedboxJson.decodeFromString<SortWizardDraft>(draftFile.readText())
            decoded.takeIf { it.localDate == localDate }
        }.getOrNull()
    }

    fun save(draft: SortWizardDraft) {
        draftFile.parentFile?.mkdirs()
        val tmp = File(draftFile.parentFile, "${draftFile.name}.tmp")
        tmp.writeText(MedboxJson.encodeToString(draft))
        if (draftFile.exists()) draftFile.delete()
        if (!tmp.renameTo(draftFile)) {
            draftFile.writeText(tmp.readText())
            tmp.delete()
        }
    }

    fun clear() {
        runCatching { if (draftFile.exists()) draftFile.delete() }
    }
}
