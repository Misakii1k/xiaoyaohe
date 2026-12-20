package com.medbox.app.nativeapp.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.medbox.app.nativeapp.NativeAppContainer
import com.medbox.app.nativeapp.data.entity.ReminderPeriodEntity
import com.medbox.app.nativeapp.data.preferences.AlarmRingtonePreference
import com.medbox.app.nativeapp.data.preferences.AssistantPermissionMode
import com.medbox.app.nativeapp.data.preferences.InventoryDeductionMode
import com.medbox.app.nativeapp.data.preferences.NativeUserPreferences
import com.medbox.app.nativeapp.data.preferences.SortTtsRate
import com.medbox.app.nativeapp.data.preferences.ThemePreference
import com.medbox.app.nativeapp.data.repository.MedboxJson
import com.medbox.app.nativeapp.platform.power.NativeDeviceInfo
import com.medbox.app.nativeapp.platform.power.NativePowerSettings
import com.medbox.app.nativeapp.platform.reminders.ReminderPermissionStatus
import com.medbox.app.nativeapp.platform.security.ChannelGradeSnapshot
import com.medbox.app.nativeapp.platform.security.NativeSecurityAndStorageService
import com.medbox.app.nativeapp.platform.security.StorageUsageSummary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.util.UUID

@Serializable
data class SecureAiLlmConfig(
    val provider: String = "openai",
    val baseUrl: String = "",
    val model: String = "",
    val apiKey: String = ""
)

data class SettingsSystemSnapshot(
    val permissions: ReminderPermissionStatus = ReminderPermissionStatus(true, true, true, false),
    val ignoringBatteryOpt: Boolean = false,
    val deviceInfo: NativeDeviceInfo = NativePowerSettings.getDeviceInfo(),
    val channels: ChannelGradeSnapshot = ChannelGradeSnapshot(null, null, true),
    val storageUsage: StorageUsageSummary? = null,
    val avatarPath: String? = null,
    val hasStoredAiKey: Boolean = false,
    val storedAiProvider: String = "openai",
    val storedAiBaseUrl: String = "",
    val storedAiModel: String = "",
    val hasCloudSession: Boolean = false,
    val diagnosticsText: String = ""
)

data class SettingsUiState(
    val prefs: NativeUserPreferences = NativeUserPreferences(),
    val periods: List<ReminderPeriodEntity> = emptyList(),
    val activeMedCount: Int = 0,
    val system: SettingsSystemSnapshot = SettingsSystemSnapshot(),
    val busy: Boolean = false
)

sealed interface SettingsEvent {
    data class ShowMessage(val message: String) : SettingsEvent
}

class SettingsViewModel(
    private val container: NativeAppContainer,
    private val securityService: NativeSecurityAndStorageService,
    private val isBatteryWhitelisted: () -> Boolean,
    private val clock: () -> Long = { System.currentTimeMillis() }
) : ViewModel() {

    private val systemSnapshotFlow = MutableStateFlow(SettingsSystemSnapshot())
    private val busyFlow = MutableStateFlow(false)

    private val _events = MutableSharedFlow<SettingsEvent>(extraBufferCapacity = 8)
    val events = _events.asSharedFlow()

    init {
        viewModelScope.launch {
            runCatching { container.medicationRepository.seedDefaultReminderPeriodsIfEmpty(clock()) }
        }
        refreshSystemStatus()
    }

    val uiState: StateFlow<SettingsUiState> = combine(
        container.preferencesStore.preferencesFlow,
        container.medicationRepository.observeReminderPeriods(),
        container.medicationRepository.observeActiveMedications(),
        systemSnapshotFlow,
        busyFlow
    ) { prefs, periods, meds, sys, busy ->
        SettingsUiState(
            prefs = prefs,
            periods = periods.sortedBy { slotOrder(it.slot) },
            activeMedCount = meds.size,
            system = sys,
            busy = busy
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = SettingsUiState()
    )

    fun refreshSystemStatus() {
        viewModelScope.launch {
            val snap = withContext(Dispatchers.IO) {
                val perms = container.alarmScheduler.checkPermissions()
                val battery = runCatching { isBatteryWhitelisted() }.getOrDefault(false)
                val device = NativePowerSettings.getDeviceInfo()
                val channels = runCatching { securityService.inspectNotificationChannels() }
                    .getOrDefault(ChannelGradeSnapshot(null, null, true))
                val usage = runCatching { securityService.computeStorageSummary() }.getOrNull()
                val avatarPath = securityService.getAvatarPathIfExists()
                val aiConfigRaw = runCatching { container.secretStore.get(SECRET_AI_LLM_CONFIG) }.getOrNull()
                val aiCfg = aiConfigRaw?.let { runCatching { MedboxJson.decodeFromString<SecureAiLlmConfig>(it) }.getOrNull() }
                val cloudToken = runCatching { container.secretStore.get(SECRET_CLOUD_ACCOUNT) }.getOrNull()
                val diag = runCatching { securityService.buildSanitizedDiagnosticsReport(perms, battery) }.getOrDefault("")
                SettingsSystemSnapshot(
                    permissions = perms,
                    ignoringBatteryOpt = battery,
                    deviceInfo = device,
                    channels = channels,
                    storageUsage = usage,
                    avatarPath = avatarPath,
                    hasStoredAiKey = !aiCfg?.apiKey.isNullOrBlank(),
                    storedAiProvider = aiCfg?.provider ?: "openai",
                    storedAiBaseUrl = aiCfg?.baseUrl.orEmpty(),
                    storedAiModel = aiCfg?.model.orEmpty(),
                    hasCloudSession = !cloudToken.isNullOrBlank(),
                    diagnosticsText = diag
                )
            }
            systemSnapshotFlow.value = snap
        }
    }

    // ─── Profile & Avatar ────────────────────────────────────────────────────────

    fun updateProfileName(name: String) {
        viewModelScope.launch {
            val currentAvatar = uiState.value.prefs.userAvatarId
            container.preferencesStore.setUserProfile(name, currentAvatar)
            _events.emit(SettingsEvent.ShowMessage("已更新个人称呼"))
        }
    }

    fun saveCustomAvatar(jpegBytes: ByteArray) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { securityService.saveAvatarBytes(jpegBytes) }
            container.preferencesStore.setUserProfile(uiState.value.prefs.userProfileName, "custom_local")
            refreshSystemStatus()
            _events.emit(SettingsEvent.ShowMessage("头像已更新并保存在本机"))
        }
    }

    fun clearCustomAvatar() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { securityService.clearAvatar() }
            container.preferencesStore.setUserProfile(uiState.value.prefs.userProfileName, "")
            refreshSystemStatus()
            _events.emit(SettingsEvent.ShowMessage("已恢复默认头像"))
        }
    }

    // ─── Appearance & Voice ──────────────────────────────────────────────────────

    fun setTheme(pref: ThemePreference) = viewModelScope.launch {
        container.preferencesStore.setThemePreference(pref)
    }

    fun setDynamicColor(enabled: Boolean) = viewModelScope.launch {
        container.preferencesStore.setDynamicColorEnabled(enabled)
    }

    fun setCareMode(enabled: Boolean) = viewModelScope.launch {
        container.preferencesStore.setCareModeEnabled(enabled)
    }

    fun setSortTts(enabled: Boolean, rate: SortTtsRate) = viewModelScope.launch {
        container.preferencesStore.setSortTts(enabled, rate)
    }

    fun testTtsPlayback() {
        val ok = container.ttsController.speak(
            "小药盒语音测试：早上请服用 1 片，祝您身体健康。",
            rate = uiState.value.prefs.sortTtsRate,
            interrupt = true
        )
        if (!ok) {
            _events.tryEmit(SettingsEvent.ShowMessage("本机暂未就绪中文语音引擎，请检查系统文字转语音设置"))
        }
    }

    // ─── Reminders & Periods ─────────────────────────────────────────────────────

    fun setNotificationsEnabled(enabled: Boolean) = viewModelScope.launch {
        container.preferencesStore.setNotificationsEnabled(enabled)
        runCatching { container.alarmScheduler.reconcileFromDatabase(clock()) }
        _events.emit(SettingsEvent.ShowMessage(if (enabled) "已开启用药定时提醒" else "已暂停所有定时提醒"))
    }

    fun setAlarmRingtone(ringtone: AlarmRingtonePreference) = viewModelScope.launch {
        container.preferencesStore.setAlarmRingtone(ringtone)
    }

    fun setAlarmSlideUnlock(enabled: Boolean) = viewModelScope.launch {
        container.preferencesStore.setAlarmSlideUnlockEnabled(enabled)
        runCatching { container.alarmScheduler.reconcileFromDatabase(clock()) }
    }

    fun setAlarmScanVerify(enabled: Boolean) = viewModelScope.launch {
        val prefs = uiState.value.prefs
        val token = prefs.alarmScanVerifyToken.ifBlank { "MEDBOX-${UUID.randomUUID().toString().take(8).uppercase()}" }
        container.preferencesStore.setAlarmScanVerify(enabled, prefs.alarmScanVerifyMode.ifBlank { "generated" }, token, prefs.alarmScanVerifyCustomLabel)
        runCatching { container.alarmScheduler.reconcileFromDatabase(clock()) }
    }

    fun setInventoryDeductionMode(mode: InventoryDeductionMode) = viewModelScope.launch {
        container.preferencesStore.setInventoryDeductionMode(mode)
    }

    fun updateReminderPeriod(period: ReminderPeriodEntity) = viewModelScope.launch {
        container.medicationRepository.upsertReminderPeriod(period.copy(updatedAt = clock()))
        runCatching { container.alarmScheduler.reconcileFromDatabase(clock()) }
        _events.emit(SettingsEvent.ShowMessage("已更新「${period.name ?: period.slot}」提醒时间"))
    }

    fun addCustomReminderPeriod(name: String, time: String) = viewModelScope.launch {
        val cleanName = name.trim().take(12)
        if (cleanName.isEmpty()) return@launch
        val slotKey = "custom_${UUID.randomUUID().toString().take(8)}"
        container.medicationRepository.upsertReminderPeriod(
            ReminderPeriodEntity(
                slot = slotKey,
                name = cleanName,
                isCustom = true,
                enabled = true,
                time = time,
                mode = "strong",
                updatedAt = clock()
            )
        )
        runCatching { container.alarmScheduler.reconcileFromDatabase(clock()) }
        _events.emit(SettingsEvent.ShowMessage("已新增时段「$cleanName」($time)"))
    }

    fun deleteCustomReminderPeriod(slot: String) = viewModelScope.launch {
        if (container.medicationRepository.deleteCustomReminderPeriod(slot)) {
            runCatching { container.alarmScheduler.reconcileFromDatabase(clock()) }
            _events.emit(SettingsEvent.ShowMessage("已删除自定义时段"))
        }
    }

    // ─── AI Permission & Keystore Secret Storage ─────────────────────────────────

    fun setAssistantPermissionMode(mode: AssistantPermissionMode) = viewModelScope.launch {
        container.preferencesStore.setAssistantPermissionMode(mode)
        _events.emit(SettingsEvent.ShowMessage("已更新 AI 工具权限档位"))
    }

    fun saveAiModelConfig(provider: String, baseUrl: String, model: String, apiKeyInput: String) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                val existing = runCatching {
                    container.secretStore.get(SECRET_AI_LLM_CONFIG)
                        ?.let { MedboxJson.decodeFromString<SecureAiLlmConfig>(it) }
                }.getOrNull()
                val effectiveKey = apiKeyInput.trim().ifEmpty { existing?.apiKey.orEmpty() }
                val cfg = SecureAiLlmConfig(
                    provider = provider.trim().ifEmpty { "openai" },
                    baseUrl = baseUrl.trim(),
                    model = model.trim(),
                    apiKey = effectiveKey
                )
                container.secretStore.put(SECRET_AI_LLM_CONFIG, MedboxJson.encodeToString(cfg))
            }
            refreshSystemStatus()
            _events.emit(SettingsEvent.ShowMessage("模型配置已通过 Android Keystore 硬件加密保存"))
        }
    }

    fun clearAiModelConfig() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                container.secretStore.remove(SECRET_AI_LLM_CONFIG)
            }
            refreshSystemStatus()
            _events.emit(SettingsEvent.ShowMessage("已清除本机保存的模型密钥"))
        }
    }

    // ─── LAN Preferences ─────────────────────────────────────────────────────────

    fun updateLanPreferences(
        autoEnabled: Boolean,
        silent: Boolean,
        intervalMinutes: Int,
        allowRemoteOverwrite: Boolean,
        extraInventory: Boolean,
        extraPeriods: Boolean,
        extraPhotos: Boolean,
        extraApiConfig: Boolean
    ) = viewModelScope.launch {
        container.preferencesStore.setLanSyncPreferences(
            autoEnabled = autoEnabled,
            silent = silent,
            intervalMinutes = intervalMinutes,
            allowRemoteOverwrite = allowRemoteOverwrite,
            extraInventory = extraInventory,
            extraReminderPeriods = extraPeriods,
            extraPhotos = extraPhotos,
            extraApiConfig = extraApiConfig
        )
        _events.emit(SettingsEvent.ShowMessage("局域网同步偏好已保存"))
    }

    // ─── Storage Maintenance ─────────────────────────────────────────────────────

    fun cleanCache() {
        viewModelScope.launch {
            busyFlow.value = true
            try {
                val freed = withContext(Dispatchers.IO) { securityService.cleanSafeCacheAndOrphans() }
                refreshSystemStatus()
                _events.emit(SettingsEvent.ShowMessage("已清理临时缓存 ${NativeSecurityAndStorageService.formatBytes(freed)}"))
            } finally {
                busyFlow.value = false
            }
        }
    }

    private fun slotOrder(slot: String): Int = when (slot) {
        "morning" -> 0
        "noon" -> 1
        "evening" -> 2
        "bedtime" -> 3
        else -> 10
    }

    companion object {
        const val SECRET_AI_LLM_CONFIG = "ai-llm-config-v1"
        const val SECRET_CLOUD_ACCOUNT = "cloud-account-v1"

        fun factory(
            container: NativeAppContainer,
            securityService: NativeSecurityAndStorageService,
            isBatteryWhitelisted: () -> Boolean
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return SettingsViewModel(container, securityService, isBatteryWhitelisted) as T
            }
        }
    }
}
