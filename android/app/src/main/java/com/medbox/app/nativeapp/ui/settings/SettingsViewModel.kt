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
import com.medbox.app.nativeapp.sync.backup.BackupImportPreview
import com.medbox.app.nativeapp.sync.cloud.CloudCrypto
import com.medbox.app.nativeapp.sync.lan.LanKnownPeer
import com.medbox.app.nativeapp.sync.lan.LanSyncCrypto
import com.medbox.app.nativeapp.sync.lan.LanSyncManager
import com.medbox.app.nativeapp.update.AppReleaseManifest
import com.medbox.app.nativeapp.update.NativeAppUpdater
import com.medbox.app.nativeapp.update.UpdateCheckResult
import com.medbox.app.nativeapp.update.UpdateDownloadProgress
import com.medbox.app.nativeapp.update.VerifiedApkInfo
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
    val cloudUsername: String = "",
    val lanLocalIp: String? = null,
    val lanKnownPeers: List<LanKnownPeer> = emptyList(),
    val diagnosticsText: String = ""
)

data class UpdateUiState(
    val checking: Boolean = false,
    val downloading: Boolean = false,
    val checkResult: UpdateCheckResult? = null,
    val progress: UpdateDownloadProgress = UpdateDownloadProgress(),
    val verifiedApk: VerifiedApkInfo? = null,
    val statusText: String? = null,
    val errorText: String? = null
)

data class SettingsUiState(
    val prefs: NativeUserPreferences = NativeUserPreferences(),
    val periods: List<ReminderPeriodEntity> = emptyList(),
    val activeMedCount: Int = 0,
    val system: SettingsSystemSnapshot = SettingsSystemSnapshot(),
    val busy: Boolean = false,
    val cloudStatusText: String? = null,
    val lanStatusText: String? = null,
    val update: UpdateUiState = UpdateUiState()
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

    internal val appContainer get() = container

    private val systemSnapshotFlow = MutableStateFlow(SettingsSystemSnapshot())
    private val busyFlow = MutableStateFlow(false)
    private val statusPairFlow = MutableStateFlow<Pair<String?, String?>>(null to null)
    private val updateStateFlow = MutableStateFlow(UpdateUiState())

    private val _events = MutableSharedFlow<SettingsEvent>(extraBufferCapacity = 8)
    val events = _events.asSharedFlow()

    init {
        viewModelScope.launch {
            runCatching { container.medicationRepository.seedDefaultReminderPeriodsIfEmpty(clock()) }
        }
        refreshSystemStatus()
    }

    val uiState: StateFlow<SettingsUiState> = combine(
        combine(
            container.preferencesStore.preferencesFlow,
            container.medicationRepository.observeReminderPeriods(),
            container.medicationRepository.observeActiveMedications()
        ) { prefs, periods, meds -> Triple(prefs, periods, meds) },
        systemSnapshotFlow,
        busyFlow,
        statusPairFlow,
        combine(updateStateFlow, container.appUpdater.progress) { u, prog -> u.copy(progress = prog) }
    ) { (prefs, periods, meds), sys, busy, statuses, update ->
        SettingsUiState(
            prefs = prefs,
            periods = periods.sortedBy { slotOrder(it.slot) },
            activeMedCount = meds.size,
            system = sys,
            busy = busy,
            cloudStatusText = statuses.first,
            lanStatusText = statuses.second,
            update = update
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
                val cloudSession = runCatching { container.cloudSyncClient.getStoredSession() }.getOrNull()
                val lanIp = runCatching { container.lanSyncManager.getLocalPrivateIpv4() }.getOrNull()
                val lanPeers = runCatching { container.lanSyncManager.listKnownPeers() }.getOrDefault(emptyList())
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
                    hasCloudSession = cloudSession != null,
                    cloudUsername = cloudSession?.username.orEmpty(),
                    lanLocalIp = lanIp,
                    lanKnownPeers = lanPeers,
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
            _events.tryEmit(SettingsEvent.ShowMessage("没有可用的中文语音，请检查系统语音设置"))
        }
    }

    // ─── Reminders & Periods ─────────────────────────────────────────────────────

    fun setNotificationsEnabled(enabled: Boolean) = viewModelScope.launch {
        container.preferencesStore.setNotificationsEnabled(enabled)
        val result = runCatching { container.alarmScheduler.reconcileFromDatabase(clock()) }
        refreshSystemStatus()
        val message = when {
            result.isFailure -> "提醒设置已保存，请检查闹钟权限后重试"
            !enabled -> "已暂停所有定时提醒"
            !container.alarmScheduler.checkPermissions().allCriticalReady -> "请补齐强提醒权限"
            else -> "已开启用药定时提醒"
        }
        _events.emit(SettingsEvent.ShowMessage(message))
    }

    fun setAlarmRingtone(ringtone: AlarmRingtonePreference) = viewModelScope.launch {
        container.preferencesStore.setAlarmRingtone(ringtone)
    }

    fun setSystemAlarmRingtone(uri: String, title: String) = viewModelScope.launch {
        container.preferencesStore.setSystemAlarmRingtone(uri, title)
        val label = title.ifBlank { if (uri == "silent") "静音" else "系统默认闹钟铃声" }
        _events.emit(SettingsEvent.ShowMessage("闹钟铃声已设为「$label」"))
    }

    fun resetSystemAlarmRingtone() = viewModelScope.launch {
        container.preferencesStore.setSystemAlarmRingtone("", "")
        _events.emit(SettingsEvent.ShowMessage("已恢复系统默认闹钟铃声"))
    }

    fun setAlarmSlideUnlock(enabled: Boolean) = viewModelScope.launch {
        container.preferencesStore.setAlarmSlideUnlockEnabled(enabled)
        runCatching { container.alarmScheduler.reconcileFromDatabase(clock()) }
    }

    fun setAlarmScanVerify(enabled: Boolean) = viewModelScope.launch {
        val prefs = uiState.value.prefs
        val token = prefs.alarmScanVerifyToken.ifBlank { "medbox-unlock:${UUID.randomUUID()}" }
        container.preferencesStore.setAlarmScanVerify(enabled, prefs.alarmScanVerifyMode.ifBlank { "generated" }, token, prefs.alarmScanVerifyCustomLabel)
        runCatching { container.alarmScheduler.reconcileFromDatabase(clock()) }
    }

    fun bindCustomAlarmScanCode(rawCode: String, customLabel: String = "") = viewModelScope.launch {
        val clean = rawCode.trim()
        if (clean.isEmpty()) return@launch
        val label = customLabel.trim().ifBlank { inferScanCodeLabel(clean) }
        container.preferencesStore.setAlarmScanVerify(
            enabled = true,
            mode = "custom",
            token = clean,
            customLabel = label
        )
        runCatching { container.alarmScheduler.reconcileFromDatabase(clock()) }
        _events.emit(SettingsEvent.ShowMessage("已绑定「$label」作为闹钟解锁码"))
    }

    fun useGeneratedAlarmScanCode(regenerate: Boolean = false) = viewModelScope.launch {
        val prefs = uiState.value.prefs
        val existing = prefs.alarmScanVerifyToken
        val token = if (!regenerate && existing.startsWith("medbox-unlock:")) {
            existing
        } else {
            "medbox-unlock:${UUID.randomUUID()}"
        }
        container.preferencesStore.setAlarmScanVerify(
            enabled = true,
            mode = "generated",
            token = token,
            customLabel = ""
        )
        runCatching { container.alarmScheduler.reconcileFromDatabase(clock()) }
        if (regenerate) {
            _events.emit(SettingsEvent.ShowMessage("已重新生成系统解锁码"))
        }
    }

    private fun inferScanCodeLabel(raw: String): String {
        val lower = raw.lowercase()
        return when {
            "alipay" in lower -> "支付宝二维码"
            "weixin" in lower || lower.startsWith("wxp://") -> "微信二维码"
            lower.startsWith("http://") || lower.startsWith("https://") -> "网页二维码"
            raw.all { it.isDigit() } && raw.length in 8..20 -> "商品/药盒条码"
            else -> "自定义生活码"
        }
    }

    fun setInventoryDeductionMode(mode: InventoryDeductionMode) = viewModelScope.launch {
        container.preferencesStore.setInventoryDeductionMode(mode)
    }

    fun updateReminderPeriod(period: ReminderPeriodEntity) = viewModelScope.launch {
        container.medicationRepository.upsertReminderPeriod(period.copy(updatedAt = clock()))
        reportPeriodUpdate("已更新「${period.name ?: period.slot}」提醒")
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
        reportPeriodUpdate("已新增时段「$cleanName」($time)")
    }

    private suspend fun reportPeriodUpdate(success: String) {
        val message = try {
            container.alarmScheduler.reconcileFromDatabase(clock())
            success
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            "设置已保存，系统提醒未能更新，请检查提醒权限后重试"
        }
        _events.emit(SettingsEvent.ShowMessage(message))
    }

    fun deleteCustomReminderPeriod(slot: String) = viewModelScope.launch {
        if (container.medicationRepository.deleteCustomReminderPeriod(slot)) {
            reportPeriodUpdate("已删除自定义时段")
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
            _events.emit(SettingsEvent.ShowMessage("模型配置已加密保存"))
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

    // ─── Cloud Sync Operations ───────────────────────────────────────────────────

    fun loginCloud(username: String, password: String) {
        if (username.trim().isEmpty() || password.isEmpty()) {
            _events.tryEmit(SettingsEvent.ShowMessage("请先填写账号与密码"))
            return
        }
        viewModelScope.launch {
            busyFlow.value = true
            try {
                val deviceName = NativePowerSettings.getDeviceInfo().model.ifBlank { "Android 设备" }
                val session = container.cloudSyncClient.login(username, password, deviceName)
                statusPairFlow.value = "已登录 ${session.username}" to statusPairFlow.value.second
                refreshSystemStatus()
                _events.emit(SettingsEvent.ShowMessage("云端登录成功：${session.username}"))
            } catch (err: Throwable) {
                val msg = err.message ?: "云端登录失败，请检查账号密码或网络"
                statusPairFlow.value = msg to statusPairFlow.value.second
                _events.emit(SettingsEvent.ShowMessage(msg))
            } finally {
                busyFlow.value = false
            }
        }
    }

    fun logoutCloud() {
        viewModelScope.launch {
            busyFlow.value = true
            try {
                container.cloudSyncClient.logout()
                statusPairFlow.value = "已退出登录，仅本机使用" to statusPairFlow.value.second
                refreshSystemStatus()
                _events.emit(SettingsEvent.ShowMessage("已退出云端登录"))
            } finally {
                busyFlow.value = false
            }
        }
    }

    fun triggerCloudPull() {
        viewModelScope.launch {
            busyFlow.value = true
            try {
                val res = container.cloudSyncCoordinator.synchronize()
                runCatching { container.alarmScheduler.reconcileFromDatabase(clock()) }
                refreshSystemStatus()
                val msg = when {
                    res.mergedMedCount == 0 && res.mergedPeriodCount == 0 && res.pushedCount == 0 ->
                        "云端与本机已是最新一致"
                    else ->
                        "同步完成：合入 ${res.mergedMedCount} 种药 / ${res.mergedPeriodCount} 个时段，上传 ${res.pushedCount} 项"
                }
                statusPairFlow.value = msg to statusPairFlow.value.second
                _events.emit(SettingsEvent.ShowMessage(msg))
            } catch (err: Throwable) {
                val msg = err.message ?: "同步失败，本机数据不受影响"
                statusPairFlow.value = msg to statusPairFlow.value.second
                _events.emit(SettingsEvent.ShowMessage(msg))
            } finally {
                busyFlow.value = false
            }
        }
    }

    // ─── LAN Sync Operations ─────────────────────────────────────────────────────

    fun addLanPeer(deviceName: String, host: String, port: Int, secretBase64Url: String) {
        val cleanHost = host.trim()
        if (!LanSyncManager.isPrivateIpv4(cleanHost)) {
            _events.tryEmit(SettingsEvent.ShowMessage("请输入对方设备的局域网地址（如 192.168.1.5）"))
            return
        }
        val cleanSecret = secretBase64Url.trim()
        if (cleanSecret.length < 8) {
            _events.tryEmit(SettingsEvent.ShowMessage("配对密钥长度不足"))
            return
        }
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                container.lanSyncManager.upsertKnownPeer(
                    LanKnownPeer(
                        deviceId = "peer_${UUID.randomUUID().toString().take(8)}",
                        deviceName = deviceName.trim().ifEmpty { cleanHost },
                        host = cleanHost,
                        port = port.coerceIn(1024, 65535),
                        secretBase64Url = cleanSecret
                    )
                )
            }
            refreshSystemStatus()
            _events.emit(SettingsEvent.ShowMessage("已保存配对设备「${deviceName.trim().ifEmpty { cleanHost }}」"))
        }
    }

    fun removeLanPeer(deviceId: String) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { container.lanSyncManager.removeKnownPeer(deviceId) }
            refreshSystemStatus()
            _events.emit(SettingsEvent.ShowMessage("已移除该局域网配对设备"))
        }
    }

    fun probeLanPeers() {
        viewModelScope.launch {
            busyFlow.value = true
            try {
                val localId = uiState.value.prefs.cloudDeviceId.ifBlank { "android_native" }
                val ips = container.lanSyncManager.broadcastDiscoveryProbe(localId)
                val msg = if (ips.isEmpty()) "没有发现设备，请确认对方已打开接收" else "发现局域网设备：${ips.joinToString("、")}"
                statusPairFlow.value = statusPairFlow.value.first to msg
                _events.emit(SettingsEvent.ShowMessage(msg))
            } finally {
                busyFlow.value = false
            }
        }
    }

    fun syncWithLanPeer(peer: LanKnownPeer) {
        viewModelScope.launch {
            busyFlow.value = true
            try {
                val secretBytes = runCatching { CloudCrypto.base64UrlDecode(peer.secretBase64Url) }
                    .getOrElse { peer.secretBase64Url.toByteArray(Charsets.UTF_8) }
                val deviceName = NativePowerSettings.getDeviceInfo().model.ifBlank { "本机" }
                val summary = container.lanSyncManager.syncWithPeerTcp(
                    host = peer.host,
                    port = peer.port,
                    sessionId = LanSyncCrypto.createSessionId(),
                    secretBytes = secretBytes,
                    localDeviceId = uiState.value.prefs.cloudDeviceId.ifBlank { "android_native" },
                    localDeviceName = deviceName
                )
                runCatching { container.alarmScheduler.reconcileFromDatabase(clock()) }
                val msg = "已与「${summary.peerName}」同步完成（药品 ${summary.mergedMedCount} / 打卡 ${summary.mergedLogCount}）"
                statusPairFlow.value = statusPairFlow.value.first to msg
                _events.emit(SettingsEvent.ShowMessage(msg))
            } catch (err: Throwable) {
                val msg = err.message ?: "连接失败，请确认两台设备在同一 Wi-Fi"
                statusPairFlow.value = statusPairFlow.value.first to msg
                _events.emit(SettingsEvent.ShowMessage(msg))
            } finally {
                busyFlow.value = false
            }
        }
    }

    // ─── Local Backup Export / Import ────────────────────────────────────────────

    suspend fun exportBackupJson(password: String?): String = withContext(Dispatchers.IO) {
        container.localBackupService.exportJson(password?.trim()?.takeIf { it.isNotEmpty() })
    }

    suspend fun previewBackupImport(rawText: String, password: String?): Result<BackupImportPreview> =
        withContext(Dispatchers.IO) {
            runCatching { container.localBackupService.previewImport(rawText, password?.trim()?.takeIf { it.isNotEmpty() }) }
        }

    fun applyBackupImport(rawText: String, password: String?) {
        viewModelScope.launch {
            busyFlow.value = true
            try {
                val summary = withContext(Dispatchers.IO) {
                    container.localBackupService.applyImport(rawText, password?.trim()?.takeIf { it.isNotEmpty() })
                }
                runCatching { container.alarmScheduler.reconcileFromDatabase(clock()) }
                refreshSystemStatus()
                _events.emit(
                    SettingsEvent.ShowMessage(
                        "备份导入完成：药品 ${summary.importedMeds} · 打卡 ${summary.importedLogs} · 流水 ${summary.importedInventoryOps}"
                    )
                )
            } catch (err: Throwable) {
                _events.emit(SettingsEvent.ShowMessage(err.message ?: "备份导入失败"))
            } finally {
                busyFlow.value = false
            }
        }
    }

    // ─── Native App Updater (4-thread Range + 4-layer Verification) ───────────────

    fun checkForAppUpdate() {
        viewModelScope.launch {
            updateStateFlow.value = updateStateFlow.value.copy(checking = true, errorText = null, statusText = "正在检查新版本...")
            try {
                val res = container.appUpdater.checkForUpdates()
                val status = if (res.hasUpdate && res.latest != null) {
                    "发现新版本 v${res.latest.version}"
                } else {
                    "当前已是最新版本 v${res.currentVersion}"
                }
                updateStateFlow.value = updateStateFlow.value.copy(
                    checking = false,
                    checkResult = res,
                    statusText = status,
                    errorText = null
                )
                _events.emit(SettingsEvent.ShowMessage(status))
            } catch (err: Throwable) {
                val msg = err.message ?: "检查更新失败，请检查网络连接"
                updateStateFlow.value = updateStateFlow.value.copy(checking = false, errorText = msg, statusText = null)
                _events.emit(SettingsEvent.ShowMessage(msg))
            }
        }
    }

    fun downloadAndVerifyUpdate(manifest: AppReleaseManifest) {
        viewModelScope.launch {
            updateStateFlow.value = updateStateFlow.value.copy(
                downloading = true,
                verifiedApk = null,
                errorText = null,
                statusText = "正在下载..."
            )
            try {
                val verified = container.appUpdater.downloadAndVerifyApk(manifest)
                val msg = "下载完成，可以安装 v${verified.versionName}"
                updateStateFlow.value = updateStateFlow.value.copy(
                    downloading = false,
                    verifiedApk = verified,
                    statusText = msg,
                    errorText = null
                )
                _events.emit(SettingsEvent.ShowMessage(msg))
            } catch (err: Throwable) {
                val msg = err.message ?: "下载失败，再次点击可继续下载"
                updateStateFlow.value = updateStateFlow.value.copy(downloading = false, errorText = msg, statusText = null)
                _events.emit(SettingsEvent.ShowMessage(msg))
            }
        }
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
