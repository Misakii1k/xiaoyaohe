package com.medbox.app.nativeapp.data.preferences

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.medboxPreferencesDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "medbox_native_preferences"
)

enum class ThemePreference(val raw: String) {
    System("system"),
    Light("light"),
    Dark("dark");

    companion object {
        fun fromRaw(raw: String?): ThemePreference =
            entries.firstOrNull { it.raw == raw } ?: System
    }
}

enum class InventoryDeductionMode(val raw: String) {
    Sort("sort"),
    Intake("intake");

    companion object {
        fun fromRaw(raw: String?): InventoryDeductionMode =
            entries.firstOrNull { it.raw == raw } ?: Sort
    }
}

enum class SortTtsRate(val raw: String) {
    Normal("normal"),
    Slow("slow");

    companion object {
        fun fromRaw(raw: String?): SortTtsRate =
            entries.firstOrNull { it.raw == raw } ?: Normal
    }
}

enum class AlarmRingtonePreference(val raw: String) {
    MorningEnergy("morning_energy"),
    System("system");

    companion object {
        fun fromRaw(raw: String?): AlarmRingtonePreference =
            entries.firstOrNull { it.raw == raw } ?: MorningEnergy
    }
}

enum class AssistantPermissionMode(val raw: String) {
    Balanced("balanced"),
    Strict("strict"),
    Readonly("readonly");

    companion object {
        fun fromRaw(raw: String?): AssistantPermissionMode =
            entries.firstOrNull { it.raw == raw } ?: Balanced
    }
}

enum class ThemeAccent { Forest, Ocean, Iris, Rose }
enum class LayoutDensity { Compact, Standard, Care }
enum class TextScale(val factor: Float) { Small(.92f), System(1f), Large(1.15f) }
enum class MotionLevel { Off, Gentle, Expressive }

data class AppearancePreference(
    val accent: ThemeAccent = ThemeAccent.Forest,
    val compact: Boolean = false,
    val text: TextScale = TextScale.System,
    val motion: MotionLevel = MotionLevel.Expressive
)

data class NativeUserPreferences(
    val themePreference: ThemePreference = ThemePreference.System,
    val dynamicColorEnabled: Boolean = false,
    val careModeEnabled: Boolean = false,
    val inventoryDeductionMode: InventoryDeductionMode = InventoryDeductionMode.Sort,
    val notificationsEnabled: Boolean = true,
    val alarmRingtone: AlarmRingtonePreference = AlarmRingtonePreference.System,
    val alarmRingtoneUri: String = "",
    val alarmRingtoneTitle: String = "",
    val alarmSlideUnlockEnabled: Boolean = true,
    val alarmScanVerifyEnabled: Boolean = false,
    val alarmScanVerifyMode: String = "generated",
    val alarmScanVerifyToken: String = "",
    val alarmScanVerifyCustomLabel: String = "",
    val sortTtsEnabled: Boolean = true,
    val sortTtsRate: SortTtsRate = SortTtsRate.Normal,
    val assistantPermissionMode: AssistantPermissionMode = AssistantPermissionMode.Balanced,
    val assistantLastActiveAt: Long = 0L,
    val userProfileName: String = "",
    val userAvatarId: String = "",
    val lanDeviceId: String = "",
    val lanDeviceName: String = "",
    val lanAutoSyncEnabled: Boolean = false,
    val lanAutoSyncSilent: Boolean = true,
    val lanAutoSyncIntervalMinutes: Int = 10,
    val lanAllowRemoteOverwrite: Boolean = false,
    val lanSyncExtraInventory: Boolean = false,
    val lanSyncExtraReminderPeriods: Boolean = false,
    val lanSyncExtraPhotos: Boolean = false,
    val lanSyncExtraApiConfig: Boolean = false,
    val cloudDeviceId: String = "",
    val cloudOwnerId: String = "",
    val cloudOwnerName: String = "",
    val aiConsentJson: String = "{}",
    val dismissedUpdateVersion: String = "",
    val updatePromptLastDate: String = "",
    val legacyMigrationCompleted: Boolean = false,
    val legacyMigrationVersion: String = "",
    val appearance: AppearancePreference = AppearancePreference(),
    val reviewedReminderTimes: Set<String> = emptySet()
) {
    val layoutDensity: LayoutDensity get() = when {
        careModeEnabled -> LayoutDensity.Care
        appearance.compact -> LayoutDensity.Compact
        else -> LayoutDensity.Standard
    }
}

/**
 * Non-sensitive preference storage backed by Jetpack Preferences DataStore.
 * Secrets (AI keys, cloud tokens, LAN shared keys) MUST NEVER be written here;
 * use [com.medbox.app.nativeapp.data.security.NativeSecretStore] instead.
 */
class NativePreferencesStore(
    private val dataStore: DataStore<Preferences>,
    private val alarmContext: Context? = null
) {
    constructor(context: Context) : this(context.applicationContext.medboxPreferencesDataStore, context.applicationContext)

    val preferencesFlow: Flow<NativeUserPreferences> = dataStore.data.map { prefs ->
        NativeUserPreferences(
            themePreference = ThemePreference.fromRaw(prefs[Keys.THEME_PREFERENCE]),
            dynamicColorEnabled = prefs[Keys.DYNAMIC_COLOR] ?: false,
            careModeEnabled = prefs[Keys.CARE_MODE] ?: false,
            reviewedReminderTimes = prefs[Keys.REVIEWED_TIMES].orEmpty(),
            appearance = AppearancePreference(
                accent = ThemeAccent.entries.find { it.name == prefs[Keys.ACCENT] } ?: ThemeAccent.Forest,
                compact = prefs[Keys.COMPACT] ?: false,
                text = TextScale.entries.find { it.name == prefs[Keys.TEXT_SCALE] } ?: TextScale.System,
                motion = MotionLevel.entries.find { it.name == prefs[Keys.MOTION] } ?: MotionLevel.Expressive
            ),
            inventoryDeductionMode = InventoryDeductionMode.fromRaw(prefs[Keys.INVENTORY_DEDUCTION_MODE]),
            notificationsEnabled = prefs[Keys.NOTIFICATIONS_ENABLED] ?: true,
            alarmRingtone = AlarmRingtonePreference.System,
            alarmRingtoneUri = prefs[Keys.ALARM_RINGTONE_URI] ?: "",
            alarmRingtoneTitle = prefs[Keys.ALARM_RINGTONE_TITLE] ?: "",
            alarmSlideUnlockEnabled = prefs[Keys.ALARM_SLIDE_UNLOCK] ?: true,
            alarmScanVerifyEnabled = prefs[Keys.ALARM_SCAN_VERIFY_ENABLED] ?: false,
            alarmScanVerifyMode = prefs[Keys.ALARM_SCAN_VERIFY_MODE] ?: "generated",
            alarmScanVerifyToken = prefs[Keys.ALARM_SCAN_VERIFY_TOKEN] ?: "",
            alarmScanVerifyCustomLabel = prefs[Keys.ALARM_SCAN_VERIFY_CUSTOM_LABEL] ?: "",
            sortTtsEnabled = prefs[Keys.SORT_TTS_ENABLED] ?: true,
            sortTtsRate = SortTtsRate.fromRaw(prefs[Keys.SORT_TTS_RATE]),
            assistantPermissionMode = AssistantPermissionMode.fromRaw(prefs[Keys.ASSISTANT_PERMISSION_MODE]),
            assistantLastActiveAt = prefs[Keys.ASSISTANT_LAST_ACTIVE_AT] ?: 0L,
            userProfileName = prefs[Keys.USER_PROFILE_NAME] ?: "",
            userAvatarId = prefs[Keys.USER_AVATAR_ID] ?: "",
            lanDeviceId = prefs[Keys.LAN_DEVICE_ID] ?: "",
            lanDeviceName = prefs[Keys.LAN_DEVICE_NAME] ?: "",
            lanAutoSyncEnabled = prefs[Keys.LAN_AUTO_SYNC_ENABLED] ?: false,
            lanAutoSyncSilent = prefs[Keys.LAN_AUTO_SYNC_SILENT] ?: true,
            lanAutoSyncIntervalMinutes = (prefs[Keys.LAN_AUTO_SYNC_INTERVAL_MINUTES] ?: 10).coerceAtLeast(1),
            lanAllowRemoteOverwrite = prefs[Keys.LAN_ALLOW_REMOTE_OVERWRITE] ?: false,
            lanSyncExtraInventory = prefs[Keys.LAN_SYNC_EXTRA_INVENTORY] ?: false,
            lanSyncExtraReminderPeriods = prefs[Keys.LAN_SYNC_EXTRA_REMINDER_PERIODS] ?: false,
            lanSyncExtraPhotos = prefs[Keys.LAN_SYNC_EXTRA_PHOTOS] ?: false,
            lanSyncExtraApiConfig = prefs[Keys.LAN_SYNC_EXTRA_API_CONFIG] ?: false,
            cloudDeviceId = prefs[Keys.CLOUD_DEVICE_ID] ?: "",
            cloudOwnerId = prefs[Keys.CLOUD_OWNER_ID] ?: "",
            cloudOwnerName = prefs[Keys.CLOUD_OWNER_NAME] ?: "",
            aiConsentJson = prefs[Keys.AI_CONSENT_JSON] ?: "{}",
            dismissedUpdateVersion = prefs[Keys.DISMISSED_UPDATE_VERSION] ?: "",
            updatePromptLastDate = prefs[Keys.UPDATE_PROMPT_LAST_DATE] ?: "",
            legacyMigrationCompleted = prefs[Keys.LEGACY_MIGRATION_COMPLETED] ?: false,
            legacyMigrationVersion = prefs[Keys.LEGACY_MIGRATION_VERSION] ?: ""
        )
    }

    suspend fun snapshot(): NativeUserPreferences = preferencesFlow.first()

    suspend fun setThemePreference(value: ThemePreference) {
        dataStore.edit { it[Keys.THEME_PREFERENCE] = value.raw }
    }

    suspend fun setDynamicColorEnabled(enabled: Boolean) {
        dataStore.edit { it[Keys.DYNAMIC_COLOR] = enabled }
    }

    suspend fun setAccent(accent: ThemeAccent) {
        dataStore.edit {
            it[Keys.DYNAMIC_COLOR] = false
            it[Keys.ACCENT] = accent.name
        }
    }

    suspend fun setLayoutDensity(density: LayoutDensity) {
        val care = density == LayoutDensity.Care
        dataStore.edit {
            it[Keys.CARE_MODE] = care
            it[Keys.COMPACT] = density == LayoutDensity.Compact
        }
        alarmContext?.let { com.medbox.app.AlarmContractBridge.setCareModePreference(it, care) }
    }

    suspend fun setTextScale(text: TextScale) {
        dataStore.edit { it[Keys.TEXT_SCALE] = text.name }
    }

    suspend fun setMotionLevel(motion: MotionLevel) {
        dataStore.edit { it[Keys.MOTION] = motion.name }
    }

    suspend fun acknowledgeTime(slot: String, time: String) {
        dataStore.edit { prefs ->
            prefs[Keys.REVIEWED_TIMES] = prefs[Keys.REVIEWED_TIMES].orEmpty()
                .filterNot { it.startsWith("$slot=") }.toSet() + "$slot=$time"
        }
    }

    suspend fun setCareModeEnabled(enabled: Boolean) {
        dataStore.edit { it[Keys.CARE_MODE] = enabled }
        alarmContext?.let { com.medbox.app.AlarmContractBridge.setCareModePreference(it, enabled) }
    }

    suspend fun setInventoryDeductionMode(mode: InventoryDeductionMode) {
        dataStore.edit { it[Keys.INVENTORY_DEDUCTION_MODE] = mode.raw }
    }

    suspend fun setNotificationsEnabled(enabled: Boolean) {
        dataStore.edit { it[Keys.NOTIFICATIONS_ENABLED] = enabled }
    }

    suspend fun setAlarmRingtone(ringtone: AlarmRingtonePreference) {
        dataStore.edit { it[Keys.ALARM_RINGTONE] = AlarmRingtonePreference.System.raw }
        alarmContext?.let { com.medbox.app.AlarmContractBridge.setRingtonePreference(it, "system") }
    }

    suspend fun setSystemAlarmRingtone(uri: String, title: String) {
        val cleanUri = uri.trim()
        val cleanTitle = title.trim()
        dataStore.edit {
            it[Keys.ALARM_RINGTONE] = AlarmRingtonePreference.System.raw
            it[Keys.ALARM_RINGTONE_URI] = cleanUri
            it[Keys.ALARM_RINGTONE_TITLE] = cleanTitle
        }
        alarmContext?.let {
            com.medbox.app.AlarmContractBridge.setRingtonePreference(it, cleanUri.ifEmpty { "system" })
        }
    }

    suspend fun setAlarmSlideUnlockEnabled(enabled: Boolean) {
        dataStore.edit { it[Keys.ALARM_SLIDE_UNLOCK] = enabled }
    }

    suspend fun setAlarmScanVerify(enabled: Boolean, mode: String, token: String, customLabel: String = "") {
        dataStore.edit {
            it[Keys.ALARM_SCAN_VERIFY_ENABLED] = enabled
            it[Keys.ALARM_SCAN_VERIFY_MODE] = mode
            it[Keys.ALARM_SCAN_VERIFY_TOKEN] = token
            it[Keys.ALARM_SCAN_VERIFY_CUSTOM_LABEL] = customLabel
        }
    }

    suspend fun setSortTts(enabled: Boolean, rate: SortTtsRate) {
        dataStore.edit {
            it[Keys.SORT_TTS_ENABLED] = enabled
            it[Keys.SORT_TTS_RATE] = rate.raw
        }
    }

    suspend fun setAssistantPermissionMode(mode: AssistantPermissionMode) {
        dataStore.edit { it[Keys.ASSISTANT_PERMISSION_MODE] = mode.raw }
    }

    suspend fun setAssistantLastActiveAt(epochMillis: Long) {
        dataStore.edit { it[Keys.ASSISTANT_LAST_ACTIVE_AT] = epochMillis }
    }

    suspend fun setUserProfile(name: String, avatarId: String) {
        dataStore.edit {
            it[Keys.USER_PROFILE_NAME] = name.trim().take(24)
            it[Keys.USER_AVATAR_ID] = avatarId
        }
    }

    suspend fun setLanSyncPreferences(
        autoEnabled: Boolean,
        silent: Boolean,
        intervalMinutes: Int,
        allowRemoteOverwrite: Boolean,
        extraInventory: Boolean,
        extraReminderPeriods: Boolean,
        extraPhotos: Boolean,
        extraApiConfig: Boolean
    ) {
        dataStore.edit {
            it[Keys.LAN_AUTO_SYNC_ENABLED] = autoEnabled
            it[Keys.LAN_AUTO_SYNC_SILENT] = silent
            it[Keys.LAN_AUTO_SYNC_INTERVAL_MINUTES] = intervalMinutes.coerceAtLeast(1)
            it[Keys.LAN_ALLOW_REMOTE_OVERWRITE] = allowRemoteOverwrite
            it[Keys.LAN_SYNC_EXTRA_INVENTORY] = extraInventory
            it[Keys.LAN_SYNC_EXTRA_REMINDER_PERIODS] = extraReminderPeriods
            it[Keys.LAN_SYNC_EXTRA_PHOTOS] = extraPhotos
            it[Keys.LAN_SYNC_EXTRA_API_CONFIG] = extraApiConfig
        }
    }

    suspend fun setAiConsentJson(json: String) {
        dataStore.edit { it[Keys.AI_CONSENT_JSON] = json }
    }

    suspend fun setCloudIdentity(ownerId: String, ownerName: String, deviceId: String) {
        dataStore.edit {
            it[Keys.CLOUD_OWNER_ID] = ownerId
            it[Keys.CLOUD_OWNER_NAME] = ownerName
            it[Keys.CLOUD_DEVICE_ID] = deviceId
        }
    }

    suspend fun setUpdatePromptState(dismissedVersion: String?, lastPromptDate: String?) {
        dataStore.edit {
            if (dismissedVersion != null) it[Keys.DISMISSED_UPDATE_VERSION] = dismissedVersion
            if (lastPromptDate != null) it[Keys.UPDATE_PROMPT_LAST_DATE] = lastPromptDate
        }
    }

    suspend fun markLegacyMigrationCompleted(sourceVersion: String) {
        dataStore.edit {
            it[Keys.LEGACY_MIGRATION_COMPLETED] = true
            it[Keys.LEGACY_MIGRATION_VERSION] = sourceVersion
        }
    }

    suspend fun importLegacyPreferences(imported: NativeUserPreferences) {
        dataStore.edit {
            it[Keys.THEME_PREFERENCE] = imported.themePreference.raw
            it[Keys.DYNAMIC_COLOR] = imported.dynamicColorEnabled
            it[Keys.CARE_MODE] = imported.careModeEnabled
            it[Keys.ACCENT] = imported.appearance.accent.name
            it[Keys.COMPACT] = imported.appearance.compact
            it[Keys.TEXT_SCALE] = imported.appearance.text.name
            it[Keys.MOTION] = imported.appearance.motion.name
            it[Keys.INVENTORY_DEDUCTION_MODE] = imported.inventoryDeductionMode.raw
            it[Keys.NOTIFICATIONS_ENABLED] = imported.notificationsEnabled
            it[Keys.ALARM_RINGTONE] = imported.alarmRingtone.raw
            it[Keys.ALARM_SLIDE_UNLOCK] = imported.alarmSlideUnlockEnabled
            it[Keys.ALARM_SCAN_VERIFY_ENABLED] = imported.alarmScanVerifyEnabled
            it[Keys.ALARM_SCAN_VERIFY_MODE] = imported.alarmScanVerifyMode
            it[Keys.ALARM_SCAN_VERIFY_TOKEN] = imported.alarmScanVerifyToken
            it[Keys.ALARM_SCAN_VERIFY_CUSTOM_LABEL] = imported.alarmScanVerifyCustomLabel
            it[Keys.SORT_TTS_ENABLED] = imported.sortTtsEnabled
            it[Keys.SORT_TTS_RATE] = imported.sortTtsRate.raw
            it[Keys.ASSISTANT_PERMISSION_MODE] = imported.assistantPermissionMode.raw
            it[Keys.ASSISTANT_LAST_ACTIVE_AT] = imported.assistantLastActiveAt
            it[Keys.USER_PROFILE_NAME] = imported.userProfileName.trim().take(24)
            it[Keys.USER_AVATAR_ID] = imported.userAvatarId
            it[Keys.LAN_DEVICE_ID] = imported.lanDeviceId
            it[Keys.LAN_DEVICE_NAME] = imported.lanDeviceName
            it[Keys.LAN_AUTO_SYNC_ENABLED] = imported.lanAutoSyncEnabled
            it[Keys.LAN_AUTO_SYNC_SILENT] = imported.lanAutoSyncSilent
            it[Keys.LAN_AUTO_SYNC_INTERVAL_MINUTES] = imported.lanAutoSyncIntervalMinutes.coerceAtLeast(1)
            it[Keys.LAN_ALLOW_REMOTE_OVERWRITE] = imported.lanAllowRemoteOverwrite
            it[Keys.LAN_SYNC_EXTRA_INVENTORY] = imported.lanSyncExtraInventory
            it[Keys.LAN_SYNC_EXTRA_REMINDER_PERIODS] = imported.lanSyncExtraReminderPeriods
            it[Keys.LAN_SYNC_EXTRA_PHOTOS] = imported.lanSyncExtraPhotos
            it[Keys.LAN_SYNC_EXTRA_API_CONFIG] = imported.lanSyncExtraApiConfig
            it[Keys.CLOUD_DEVICE_ID] = imported.cloudDeviceId
            it[Keys.CLOUD_OWNER_ID] = imported.cloudOwnerId
            it[Keys.CLOUD_OWNER_NAME] = imported.cloudOwnerName
            it[Keys.AI_CONSENT_JSON] = imported.aiConsentJson
            it[Keys.DISMISSED_UPDATE_VERSION] = imported.dismissedUpdateVersion
            it[Keys.UPDATE_PROMPT_LAST_DATE] = imported.updatePromptLastDate
        }
        alarmContext?.let {
            com.medbox.app.AlarmContractBridge.setRingtonePreference(it, imported.alarmRingtone.raw)
            com.medbox.app.AlarmContractBridge.setCareModePreference(it, imported.careModeEnabled)
        }
    }

    object Keys {
        val THEME_PREFERENCE = stringPreferencesKey("theme_preference")
        val DYNAMIC_COLOR = booleanPreferencesKey("dynamic_color_enabled")
        val CARE_MODE = booleanPreferencesKey("care_mode_enabled")
        val ACCENT = stringPreferencesKey("appearance_accent")
        val COMPACT = booleanPreferencesKey("appearance_compact")
        val TEXT_SCALE = stringPreferencesKey("appearance_text")
        val MOTION = stringPreferencesKey("appearance_motion")
        val REVIEWED_TIMES = stringSetPreferencesKey("reviewed_reminder_times")
        val INVENTORY_DEDUCTION_MODE = stringPreferencesKey("inventory_deduction_mode")
        val NOTIFICATIONS_ENABLED = booleanPreferencesKey("notifications_enabled")
        val ALARM_RINGTONE = stringPreferencesKey("alarm_ringtone")
        val ALARM_RINGTONE_URI = stringPreferencesKey("alarm_ringtone_uri")
        val ALARM_RINGTONE_TITLE = stringPreferencesKey("alarm_ringtone_title")
        val ALARM_SLIDE_UNLOCK = booleanPreferencesKey("alarm_slide_unlock")
        val ALARM_SCAN_VERIFY_ENABLED = booleanPreferencesKey("alarm_scan_verify_enabled")
        val ALARM_SCAN_VERIFY_MODE = stringPreferencesKey("alarm_scan_verify_mode")
        val ALARM_SCAN_VERIFY_TOKEN = stringPreferencesKey("alarm_scan_verify_token")
        val ALARM_SCAN_VERIFY_CUSTOM_LABEL = stringPreferencesKey("alarm_scan_verify_custom_label")
        val SORT_TTS_ENABLED = booleanPreferencesKey("sort_tts_enabled")
        val SORT_TTS_RATE = stringPreferencesKey("sort_tts_rate")
        val ASSISTANT_PERMISSION_MODE = stringPreferencesKey("assistant_permission_mode")
        val ASSISTANT_LAST_ACTIVE_AT = longPreferencesKey("assistant_last_active_at")
        val USER_PROFILE_NAME = stringPreferencesKey("user_profile_name")
        val USER_AVATAR_ID = stringPreferencesKey("user_avatar_id")
        val LAN_DEVICE_ID = stringPreferencesKey("lan_device_id")
        val LAN_DEVICE_NAME = stringPreferencesKey("lan_device_name")
        val LAN_AUTO_SYNC_ENABLED = booleanPreferencesKey("lan_auto_sync_enabled")
        val LAN_AUTO_SYNC_SILENT = booleanPreferencesKey("lan_auto_sync_silent")
        val LAN_AUTO_SYNC_INTERVAL_MINUTES = intPreferencesKey("lan_auto_sync_interval_minutes")
        val LAN_ALLOW_REMOTE_OVERWRITE = booleanPreferencesKey("lan_allow_remote_overwrite")
        val LAN_SYNC_EXTRA_INVENTORY = booleanPreferencesKey("lan_sync_extra_inventory")
        val LAN_SYNC_EXTRA_REMINDER_PERIODS = booleanPreferencesKey("lan_sync_extra_reminder_periods")
        val LAN_SYNC_EXTRA_PHOTOS = booleanPreferencesKey("lan_sync_extra_photos")
        val LAN_SYNC_EXTRA_API_CONFIG = booleanPreferencesKey("lan_sync_extra_api_config")
        val CLOUD_DEVICE_ID = stringPreferencesKey("cloud_device_id")
        val CLOUD_OWNER_ID = stringPreferencesKey("cloud_owner_id")
        val CLOUD_OWNER_NAME = stringPreferencesKey("cloud_owner_name")
        val AI_CONSENT_JSON = stringPreferencesKey("ai_consent_json")
        val DISMISSED_UPDATE_VERSION = stringPreferencesKey("dismissed_update_version")
        val UPDATE_PROMPT_LAST_DATE = stringPreferencesKey("update_prompt_last_date")
        val LEGACY_MIGRATION_COMPLETED = booleanPreferencesKey("legacy_migration_completed")
        val LEGACY_MIGRATION_VERSION = stringPreferencesKey("legacy_migration_version")
    }
}
