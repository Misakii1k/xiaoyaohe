package com.medbox.app.nativeapp

import android.content.Context
import com.medbox.app.nativeapp.ai.AssistantToolRegistry
import com.medbox.app.nativeapp.ai.LlmStreamingClient
import com.medbox.app.nativeapp.data.MedboxDatabase
import com.medbox.app.nativeapp.data.preferences.NativePreferencesStore
import com.medbox.app.nativeapp.data.repository.AssistantRepository
import com.medbox.app.nativeapp.data.repository.IntakeAndInventoryRepository
import com.medbox.app.nativeapp.data.repository.MedicationRepository
import com.medbox.app.nativeapp.data.repository.PhotoStorageRepository
import com.medbox.app.nativeapp.data.security.NativeSecretStore
import com.medbox.app.nativeapp.domain.intake.IntakeUseCases
import com.medbox.app.nativeapp.domain.pills.PillCounterOrchestrator
import com.medbox.app.nativeapp.domain.sorting.SortDraftStore
import com.medbox.app.nativeapp.migration.LegacyCapacitorSecureStorageReader
import com.medbox.app.nativeapp.migration.LegacyExportBridge
import com.medbox.app.nativeapp.migration.LegacyIndexedDbMigrator
import com.medbox.app.nativeapp.migration.LegacyStagingStore
import com.medbox.app.nativeapp.platform.power.NativePowerSettings
import com.medbox.app.nativeapp.platform.reminders.AlarmScheduler
import com.medbox.app.nativeapp.platform.security.NativeSecurityAndStorageService
import com.medbox.app.nativeapp.platform.tts.NativeTtsController
import com.medbox.app.nativeapp.sync.backup.LocalBackupService
import com.medbox.app.nativeapp.sync.cloud.CloudSyncClient
import com.medbox.app.nativeapp.sync.cloud.CloudSyncCoordinator
import com.medbox.app.nativeapp.sync.lan.LanSyncManager
import com.medbox.app.nativeapp.update.NativeAppUpdater
import java.io.File

/**
 * Application-scoped dependency container for native Compose screens and ViewModels.
 * UI layers strictly access repositories & use cases through this container (never raw DAOs).
 */
class NativeAppContainer(
    context: Context,
    val database: MedboxDatabase = MedboxDatabase.getInstance(context.applicationContext),
    val preferencesStore: NativePreferencesStore = NativePreferencesStore(context.applicationContext),
    val secretStore: NativeSecretStore = NativeSecretStore(context.applicationContext),
    val alarmScheduler: AlarmScheduler = AlarmScheduler(context.applicationContext, database, preferencesStore)
) {
    private val appContext = context.applicationContext

    val photoDir: File = File(appContext.filesDir, PhotoStorageRepository.PHOTO_DIR_NAME)
    val medicationRepository = MedicationRepository(database)
    val intakeAndInventoryRepository = IntakeAndInventoryRepository(database)
    val assistantRepository = AssistantRepository(database)
    val photoStorageRepository = PhotoStorageRepository(database, photoDir)
    val intakeUseCases = IntakeUseCases(intakeAndInventoryRepository, alarmScheduler)
    val sortDraftStore = SortDraftStore(File(appContext.filesDir, "sort_wizard_draft.json"))
    internal val weeklyDraft = android.util.AtomicFile(File(appContext.noBackupFilesDir, "weekly_draft.json"))
    val ttsController: NativeTtsController by lazy { NativeTtsController(appContext) }
    val pillCounterOrchestrator = PillCounterOrchestrator()
    val securityAndStorageService = NativeSecurityAndStorageService(appContext, database, photoDir)
    val cloudSyncClient by lazy { CloudSyncClient(preferencesStore, secretStore) }
    val cloudSyncCoordinator by lazy {
        CloudSyncCoordinator(database, preferencesStore, cloudSyncClient, photoStorageRepository, alarmScheduler = alarmScheduler, appContext = appContext)
    }
    val lanSyncManager by lazy { LanSyncManager(database, secretStore) }
    val localBackupService by lazy { LocalBackupService(database) }
    val llmStreamingClient by lazy { LlmStreamingClient() }
    val assistantToolRegistry by lazy { AssistantToolRegistry(this) }
    val appUpdater by lazy { NativeAppUpdater(appContext) }

    fun isIgnoringBatteryOptimizations(): Boolean =
        NativePowerSettings.isIgnoringBatteryOptimizations(appContext)

    fun createLegacyMigrator(): LegacyIndexedDbMigrator = LegacyIndexedDbMigrator(
        db = database,
        preferencesStore = preferencesStore,
        secretStore = secretStore,
        stagingStore = LegacyStagingStore(File(appContext.filesDir, "legacy_migration_staging")),
        exporter = LegacyExportBridge(appContext),
        legacySecretSource = LegacyCapacitorSecureStorageReader(appContext),
        photoDir = photoDir
    )

    companion object {
        @Volatile
        private var instance: NativeAppContainer? = null

        fun getInstance(context: Context): NativeAppContainer {
            return instance ?: synchronized(this) {
                instance ?: NativeAppContainer(context.applicationContext).also { instance = it }
            }
        }
    }
}
