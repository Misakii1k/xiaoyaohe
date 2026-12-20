package com.medbox.app.nativeapp.migration

import kotlinx.serialization.Serializable

@Serializable
data class LegacyExportManifest(
    val origin: String,
    val mainDbVersion: Int,
    val counts: Map<String, Int> = emptyMap()
)

@Serializable
data class StagedPhotoMetadata(
    val id: String,
    val medId: String,
    val kind: String = "original",
    val mimeType: String = "image/jpeg",
    val at: Long = 0L,
    val byteSize: Long = 0L,
    val sha256: String = "",
    val originalByteSize: Long = 0L,
    val originalSha256: String = "",
    val extraJson: String? = null
)

@Serializable
data class LegacyMigrationSummary(
    val migrationId: String,
    val sourceOrigin: String,
    val sourceDbVersion: Int,
    val sourceAppVersion: String,
    val tableCounts: Map<String, Int>,
    val migratedSecretsCount: Int,
    val digestSha256: String,
    val startedAt: Long,
    val completedAt: Long,
    val alreadyCompleted: Boolean = false
)

sealed interface LegacyMigrationState {
    data object Idle : LegacyMigrationState
    data class Running(
        val stageLabel: String,
        val progressFraction: Float
    ) : LegacyMigrationState
    data class Completed(val summary: LegacyMigrationSummary) : LegacyMigrationState
    data class Failed(
        val stage: String,
        val userMessage: String,
        val retryable: Boolean = true
    ) : LegacyMigrationState
}

class LegacyMigrationException(
    val stage: String,
    val userMessage: String,
    val retryable: Boolean = true,
    cause: Throwable? = null
) : RuntimeException(userMessage, cause)
