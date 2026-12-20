package com.medbox.app.nativeapp.ui.settings

import android.Manifest
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.medbox.app.BuildConfig
import com.medbox.app.nativeapp.data.entity.ReminderPeriodEntity
import com.medbox.app.nativeapp.data.preferences.AlarmRingtonePreference
import com.medbox.app.nativeapp.data.preferences.AssistantPermissionMode
import com.medbox.app.nativeapp.data.preferences.InventoryDeductionMode
import com.medbox.app.nativeapp.data.preferences.SortTtsRate
import com.medbox.app.nativeapp.data.preferences.ThemePreference
import com.medbox.app.lansync.ResumableHttpDownloader
import com.medbox.app.nativeapp.platform.power.NativePowerSettings
import com.medbox.app.nativeapp.platform.security.NativeSecurityAndStorageService
import com.medbox.app.nativeapp.sync.backup.BackupImportPreview
import com.medbox.app.nativeapp.sync.lan.LanSyncManager
import com.medbox.app.nativeapp.update.NativeAppUpdater
import com.medbox.app.nativeapp.ui.components.MedboxBottomSheet
import com.medbox.app.nativeapp.ui.components.MedboxButton
import com.medbox.app.nativeapp.ui.components.MedboxButtonVariant
import com.medbox.app.nativeapp.ui.components.MedboxIconButton
import com.medbox.app.nativeapp.ui.components.MedboxSegmentOption
import com.medbox.app.nativeapp.ui.components.MedboxSegmentedControl
import com.medbox.app.nativeapp.ui.components.MedboxSnackbarVisuals
import com.medbox.app.nativeapp.ui.components.MedboxStatusBadge
import com.medbox.app.nativeapp.ui.components.MedboxStatusTone
import com.medbox.app.nativeapp.ui.components.MedboxTimePickerSheet
import com.medbox.app.nativeapp.ui.navigation.SecondaryRoutes
import com.medbox.app.nativeapp.ui.navigation.medboxShared
import com.medbox.app.nativeapp.ui.theme.MedboxElevation
import com.medbox.app.nativeapp.ui.theme.MedboxPillShape
import com.medbox.app.nativeapp.ui.theme.MedboxShapes
import com.medbox.app.nativeapp.ui.theme.MedboxSpacing
import com.medbox.app.nativeapp.ui.theme.MedboxThemeTokens
import com.medbox.app.nativeapp.ui.theme.medboxRiseTransitions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File

@Composable
fun SettingsHomeScreen(
    viewModel: SettingsViewModel,
    snackbarHostState: SnackbarHostState,
    onNavigateRoute: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    var showProfileSheet by remember { mutableStateOf(false) }

    // Refresh permission & battery states automatically when returning from Android System Settings
    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshSystemStatus()
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    LaunchedEffect(viewModel) {
        viewModel.events.collectLatest { event ->
            when (event) {
                is SettingsEvent.ShowMessage -> {
                    snackbarHostState.showSnackbar(MedboxSnackbarVisuals(message = event.message))
                }
            }
        }
    }

    val avatarBitmap by produceState<ImageBitmap?>(initialValue = null, state.system.avatarPath) {
        value = state.system.avatarPath?.let { path ->
            withContext(Dispatchers.IO) {
                if (File(path).isFile) BitmapFactory.decodeFile(path)?.asImageBitmap() else null
            }
        }
    }

    val avatarPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val bytes = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.use { stream ->
                        val bmp = BitmapFactory.decodeStream(stream) ?: return@use null
                        val maxSide = 512
                        val scaled = if (bmp.width > maxSide || bmp.height > maxSide) {
                            val ratio = maxSide.toFloat() / maxOf(bmp.width, bmp.height)
                            Bitmap.createScaledBitmap(bmp, (bmp.width * ratio).toInt().coerceAtLeast(1), (bmp.height * ratio).toInt().coerceAtLeast(1), true)
                        } else bmp
                        val out = ByteArrayOutputStream()
                        scaled.compress(Bitmap.CompressFormat.JPEG, 85, out)
                        if (scaled !== bmp) scaled.recycle()
                        bmp.recycle()
                        out.toByteArray()
                    }
                }.getOrNull()
            }
            if (bytes != null) viewModel.saveCustomAvatar(bytes)
        }
    }

    LazyColumn(
        contentPadding = PaddingValues(
            start = MedboxSpacing.Space4,
            end = MedboxSpacing.Space4,
            top = MedboxSpacing.Space3,
            bottom = MedboxSpacing.Space8
        ),
        verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space4),
        modifier = modifier
            .fillMaxSize()
            .testTag("settings_home_screen")
    ) {
        item(key = "settings_title") {
            Text(
                text = "我的与设置",
                style = MaterialTheme.typography.headlineLarge,
                modifier = Modifier
                    .testTag("settings_heading")
                    .semantics { heading() }
            )
        }

        // Profile hero card
        item(key = "settings_profile_hero") {
            val interactionSource = remember { MutableInteractionSource() }
            Surface(
                onClick = { showProfileSheet = true },
                shape = MedboxShapes.extraLarge,
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(MedboxElevation.BorderWidth, MaterialTheme.colorScheme.outlineVariant),
                interactionSource = interactionSource,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("settings_profile_card")
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space4),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(MedboxSpacing.Space4)
                ) {
                    if (avatarBitmap != null) {
                        Image(
                            bitmap = avatarBitmap!!,
                            contentDescription = "个人头像",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(60.dp)
                                .clip(MedboxPillShape)
                        )
                    } else {
                        Surface(
                            shape = MedboxPillShape,
                            color = MaterialTheme.colorScheme.primaryContainer,
                            modifier = Modifier.size(60.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Rounded.Person,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.size(30.dp)
                                )
                            }
                        }
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = state.prefs.userProfileName.ifBlank { "小药盒用户" },
                            style = MaterialTheme.typography.titleLarge,
                            modifier = Modifier.testTag("settings_profile_name")
                        )
                        Text(
                            text = "在库 ${state.activeMedCount} 款药品",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Icon(
                        imageVector = Icons.Rounded.Edit,
                        contentDescription = "编辑资料",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // Core daily settings group
        item(key = "settings_group_daily") {
            SettingsNavCard(title = "日常与提醒") {
                SettingsRowItem(
                    icon = Icons.Rounded.NotificationsActive,
                    title = "提醒时段与闹钟策略",
                    subtitle = if (state.prefs.notificationsEnabled) "已开启 · ${state.periods.count { it.enabled }} 个时段" else "定时提醒已暂停",
                    badgeText = if (state.prefs.notificationsEnabled) "已开启" else "已暂停",
                    badgeTone = if (state.prefs.notificationsEnabled) MedboxStatusTone.Ok else MedboxStatusTone.Muted,
                    onClick = { onNavigateRoute(SecondaryRoutes.SETTINGS_REMINDERS) },
                    testTag = "settings_row_reminders"
                )
                SettingsRowItem(
                    icon = Icons.Rounded.Palette,
                    title = "外观、大字与语音播报",
                    subtitle = "${themeLabel(state.prefs.themePreference)} · ${if (state.prefs.careModeEnabled) "关怀大字已开" else "标准字号"}",
                    onClick = { onNavigateRoute(SecondaryRoutes.SETTINGS_APPEARANCE) },
                    testTag = "settings_row_appearance"
                )
                SettingsRowItem(
                    icon = Icons.Rounded.BatteryChargingFull,
                    title = "权限与后台防杀保活",
                    subtitle = state.system.deviceInfo.oemDisplayName,
                    badgeText = if (state.system.permissions.allCriticalReady && state.system.ignoringBatteryOpt) "就绪" else "需检查",
                    badgeTone = if (state.system.permissions.allCriticalReady && state.system.ignoringBatteryOpt) MedboxStatusTone.Ok else MedboxStatusTone.Warn,
                    onClick = { onNavigateRoute(SecondaryRoutes.SETTINGS_KEEP_ALIVE) },
                    testTag = "settings_row_keep_alive"
                )
                SettingsRowItem(
                    icon = Icons.Rounded.CalendarMonth,
                    title = "查看用药历史",
                    subtitle = "近 90 天的服药与分药记录",
                    onClick = { onNavigateRoute(SecondaryRoutes.HISTORY) },
                    testTag = "settings_row_history"
                )
            }
        }

        // Sync, AI & Data group
        item(key = "settings_group_sync") {
            SettingsNavCard(title = "智能与多端同步") {
                SettingsRowItem(
                    icon = Icons.Rounded.AutoAwesome,
                    title = "AI 助手与模型密钥",
                    subtitle = if (state.system.hasStoredAiKey) "已加密保存" else "尚未配置自定义模型密钥",
                    badgeText = if (state.system.hasStoredAiKey) "已配置" else "未配置",
                    badgeTone = if (state.system.hasStoredAiKey) MedboxStatusTone.Ok else MedboxStatusTone.Muted,
                    onClick = { onNavigateRoute(SecondaryRoutes.SETTINGS_AI) },
                    testTag = "settings_row_ai"
                )
                SettingsRowItem(
                    icon = Icons.Rounded.CloudSync,
                    title = "账号与云同步",
                    subtitle = if (state.system.hasCloudSession) "已登录云端家庭药箱" else "未登录，仅本机使用",
                    onClick = { onNavigateRoute(SecondaryRoutes.SETTINGS_CLOUD) },
                    testTag = "settings_row_cloud"
                )
                SettingsRowItem(
                    icon = Icons.Rounded.Wifi,
                    title = "局域网设备同步",
                    subtitle = if (state.prefs.lanAutoSyncEnabled) "已开启自动同步" else "手动局域网互传与配对",
                    onClick = { onNavigateRoute(SecondaryRoutes.SETTINGS_SYNC) },
                    testTag = "settings_row_sync"
                )
                SettingsRowItem(
                    icon = Icons.Rounded.Storage,
                    title = "数据迁移、备份与缓存",
                    subtitle = state.system.storageUsage?.let {
                        "数据库 ${NativeSecurityAndStorageService.formatBytes(it.dbBytes)} · 照片 ${it.photoCount} 张"
                    } ?: "管理本机数据与旧版导入",
                    onClick = { onNavigateRoute(SecondaryRoutes.SETTINGS_STORAGE) },
                    testTag = "settings_row_storage"
                )
            }
        }

        // Update & About group
        item(key = "settings_group_about") {
            SettingsNavCard(title = "应用与诊断") {
                SettingsRowItem(
                    icon = Icons.Rounded.SystemUpdate,
                    title = "软件更新",
                    subtitle = "当前版本 v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                    onClick = { onNavigateRoute(SecondaryRoutes.SETTINGS_UPDATE) },
                    testTag = "settings_row_update"
                )
                SettingsRowItem(
                    icon = Icons.Rounded.Info,
                    title = "关于与系统诊断",
                    subtitle = "通知状态检查与诊断报告",
                    onClick = { onNavigateRoute(SecondaryRoutes.SETTINGS_ABOUT) },
                    testTag = "settings_row_about"
                )
            }
        }
    }

    if (showProfileSheet) {
        var nameInput by remember(state.prefs.userProfileName) { mutableStateOf(state.prefs.userProfileName) }
        MedboxBottomSheet(title = "编辑个人资料", onDismissRequest = { showProfileSheet = false }) {
            Column(verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space3)) {
                OutlinedTextField(
                    value = nameInput,
                    onValueChange = { nameInput = it.take(24) },
                    label = { Text("称呼 / 昵称") },
                    placeholder = { Text("例如：爸爸、妈妈、小王") },
                    singleLine = true,
                    shape = MedboxShapes.medium,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("profile_name_input")
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    MedboxButton(
                        text = "从相册选头像",
                        onClick = { avatarPicker.launch("image/*") },
                        variant = MedboxButtonVariant.Tonal,
                        leadingIcon = Icons.Rounded.PhotoLibrary,
                        modifier = Modifier.weight(1f)
                    )
                    if (state.system.avatarPath != null) {
                        MedboxButton(
                            text = "移除头像",
                            onClick = viewModel::clearCustomAvatar,
                            variant = MedboxButtonVariant.Outlined,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                MedboxButton(
                    text = "保存昵称",
                    onClick = {
                        viewModel.updateProfileName(nameInput)
                        showProfileSheet = false
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("profile_save_btn")
                )
            }
        }
    }
}

// ─── Subpage 1: Reminders & Periods ─────────────────────────────────────────────

@Composable
fun SettingsRemindersSubpage(
    viewModel: SettingsViewModel,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var editingPeriod by remember { mutableStateOf<ReminderPeriodEntity?>(null) }
    var showAddPeriodSheet by remember { mutableStateOf(false) }

    SettingsSubpageScaffold(title = "提醒与时段", onBack = onBack, testTag = "subpage_reminders") {
        SettingsSectionCard("总开关与扣库存策略") {
            SettingsSwitchRow(
                title = "启用定时用药提醒",
                subtitle = "到点由系统闹钟提醒",
                checked = state.prefs.notificationsEnabled,
                onCheckedChange = viewModel::setNotificationsEnabled,
                testTag = "reminders_master_switch"
            )
            Text(text = "库存扣减时机", style = MaterialTheme.typography.labelLarge)
            MedboxSegmentedControl(
                options = listOf(
                    MedboxSegmentOption(InventoryDeductionMode.Sort, "分药后扣"),
                    MedboxSegmentOption(InventoryDeductionMode.Intake, "服药后扣")
                ),
                selectedValue = state.prefs.inventoryDeductionMode,
                onSelect = viewModel::setInventoryDeductionMode,
                itemTagPrefix = "reminders_deduct_seg"
            )
        }

        SettingsSectionCard("服药时段") {
            state.periods.forEach { period ->
                Surface(
                    onClick = { editingPeriod = period },
                    shape = MedboxShapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(MedboxElevation.BorderWidth, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = MedboxThemeTokens.minTouchTarget)
                        .testTag("period_row_${period.slot}")
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = MedboxSpacing.Space3, vertical = MedboxSpacing.Space2)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${period.name?.ifBlank { null } ?: period.slot} · ${period.time}",
                                style = MaterialTheme.typography.titleSmall
                            )
                            Text(
                                text = if (period.mode == "light") "轻提醒通知" else "强提醒闹钟",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (period.isCustom) {
                            MedboxIconButton(
                                icon = Icons.Rounded.DeleteOutline,
                                contentDescriptionText = "删除自定义时段",
                                onClick = { viewModel.deleteCustomReminderPeriod(period.slot) },
                                tint = MaterialTheme.colorScheme.error
                            )
                        }
                        Switch(
                            checked = period.enabled,
                            onCheckedChange = { enabled ->
                                viewModel.updateReminderPeriod(period.copy(enabled = enabled))
                            }
                        )
                    }
                }
            }
            MedboxButton(
                text = "新增自定义时段",
                onClick = { showAddPeriodSheet = true },
                variant = MedboxButtonVariant.Tonal,
                leadingIcon = Icons.Rounded.Add,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("reminders_add_period_btn")
            )
        }

        SettingsSectionCard("强提醒解锁与铃声") {
            MedboxSegmentedControl(
                options = listOf(
                    MedboxSegmentOption(AlarmRingtonePreference.MorningEnergy, "朝气晨铃"),
                    MedboxSegmentOption(AlarmRingtonePreference.System, "系统默认")
                ),
                selectedValue = state.prefs.alarmRingtone,
                onSelect = viewModel::setAlarmRingtone,
                itemTagPrefix = "reminders_ringtone_seg"
            )
            SettingsSwitchRow(
                title = "滑动解除强提醒",
                subtitle = "防止误触直接关闭用药闹钟",
                checked = state.prefs.alarmSlideUnlockEnabled,
                onCheckedChange = viewModel::setAlarmSlideUnlock
            )
            SettingsSwitchRow(
                title = "扫码核验解除强提醒",
                subtitle = "需扫描药盒条码或二维码才能关闭闹钟",
                checked = state.prefs.alarmScanVerifyEnabled,
                onCheckedChange = viewModel::setAlarmScanVerify
            )
        }
    }

    val targetPeriod = editingPeriod
    if (targetPeriod != null) {
        val parts = targetPeriod.time.split(":")
        val h = parts.getOrNull(0)?.toIntOrNull() ?: 8
        val m = parts.getOrNull(1)?.toIntOrNull() ?: 0
        MedboxTimePickerSheet(
            title = "修改「${targetPeriod.name ?: targetPeriod.slot}」时间",
            initialHour = h,
            initialMinute = m,
            onConfirm = { hh, mm ->
                viewModel.updateReminderPeriod(targetPeriod.copy(time = "%02d:%02d".format(hh, mm)))
                editingPeriod = null
            },
            onDismiss = { editingPeriod = null }
        )
    }

    if (showAddPeriodSheet) {
        var name by remember { mutableStateOf("") }
        var time by remember { mutableStateOf("15:00") }
        MedboxBottomSheet(title = "新增自定义时段", onDismissRequest = { showAddPeriodSheet = false }) {
            Column(verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space3)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(12) },
                    label = { Text("时段名称") },
                    placeholder = { Text("例如：下午茶、加餐前") },
                    singleLine = true,
                    shape = MedboxShapes.medium,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = time,
                    onValueChange = { time = it.take(5) },
                    label = { Text("默认时间 (HH:mm)") },
                    singleLine = true,
                    shape = MedboxShapes.medium,
                    modifier = Modifier.fillMaxWidth()
                )
                MedboxButton(
                    text = "添加时段",
                    onClick = {
                        viewModel.addCustomReminderPeriod(name, time.ifBlank { "15:00" })
                        showAddPeriodSheet = false
                    },
                    enabled = name.trim().isNotEmpty(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

// ─── Subpage 2: Appearance & Voice ──────────────────────────────────────────────

@Composable
fun SettingsAppearanceSubpage(
    viewModel: SettingsViewModel,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    SettingsSubpageScaffold(title = "外观与语音播报", onBack = onBack, testTag = "subpage_appearance") {
        SettingsSectionCard("主题与色彩") {
            MedboxSegmentedControl(
                options = listOf(
                    MedboxSegmentOption(ThemePreference.System, "跟随系统"),
                    MedboxSegmentOption(ThemePreference.Light, "浅色"),
                    MedboxSegmentOption(ThemePreference.Dark, "深色")
                ),
                selectedValue = state.prefs.themePreference,
                onSelect = viewModel::setTheme,
                itemTagPrefix = "appearance_theme_seg"
            )
            SettingsSwitchRow(
                title = "关怀大字模式",
                subtitle = "放大字号和按钮，适合长辈使用",
                checked = state.prefs.careModeEnabled,
                onCheckedChange = viewModel::setCareMode,
                testTag = "appearance_care_switch"
            )
            SettingsSwitchRow(
                title = "壁纸动态取色（Android 12+）",
                subtitle = "服药时段色和警示色保持不变",
                checked = state.prefs.dynamicColorEnabled,
                onCheckedChange = viewModel::setDynamicColor,
                testTag = "appearance_dynamic_switch"
            )
        }

        SettingsSectionCard("分药语音播报（本机 TTS）") {
            SettingsSwitchRow(
                title = "分药向导自动语音播报",
                subtitle = "翻页自动朗读药名与各时段用量",
                checked = state.prefs.sortTtsEnabled,
                onCheckedChange = { viewModel.setSortTts(it, state.prefs.sortTtsRate) }
            )
            MedboxSegmentedControl(
                options = listOf(
                    MedboxSegmentOption(SortTtsRate.Normal, "正常语速"),
                    MedboxSegmentOption(SortTtsRate.Slow, "慢速更清晰")
                ),
                selectedValue = state.prefs.sortTtsRate,
                onSelect = { viewModel.setSortTts(state.prefs.sortTtsEnabled, it) },
                itemTagPrefix = "appearance_tts_rate"
            )
            MedboxButton(
                text = "试听中文语音播报",
                onClick = viewModel::testTtsPlayback,
                variant = MedboxButtonVariant.Tonal,
                leadingIcon = Icons.Rounded.VolumeUp,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("appearance_tts_test_btn")
            )
        }
    }
}

// ─── Subpage 3: Permissions & OEM Keep-Alive ────────────────────────────────────

@Composable
fun SettingsKeepAliveSubpage(
    viewModel: SettingsViewModel,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        viewModel.refreshSystemStatus()
    }

    SettingsSubpageScaffold(title = "权限与后台保活", onBack = onBack, testTag = "subpage_keep_alive") {
        SettingsSectionCard("闹钟与提醒必备权限") {
            PermissionActionRow(
                title = "通知权限",
                explanation = "用于发送用药闹钟和更新提示。",
                granted = state.system.permissions.notificationsEnabled,
                actionLabel = "去授权",
                onAction = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        NativePowerSettings.openNotificationSettings(context)
                    }
                },
                testTag = "perm_row_notifications"
            )
            PermissionActionRow(
                title = "精确闹钟权限",
                explanation = "休眠或锁屏时也能准点响铃。",
                granted = state.system.permissions.exactAlarmAllowed,
                actionLabel = "去开启",
                onAction = { NativePowerSettings.openExactAlarmSettings(context) },
                testTag = "perm_row_exact_alarm"
            )
            PermissionActionRow(
                title = "锁屏全屏提醒权限",
                explanation = "锁屏时直接亮屏提醒。",
                granted = state.system.permissions.fullScreenAllowed,
                actionLabel = "去开启",
                onAction = { NativePowerSettings.openFullScreenIntentSettings(context) },
                testTag = "perm_row_fullscreen"
            )
            PermissionActionRow(
                title = "电池优化白名单",
                explanation = "避免省电策略延迟闹钟。",
                granted = state.system.ignoringBatteryOpt,
                actionLabel = "加入白名单",
                onAction = { NativePowerSettings.requestIgnoreBatteryOptimizations(context) },
                testTag = "perm_row_battery"
            )
        }

        SettingsSectionCard("机型自启动与防杀直达") {
            Text(
                text = "当前识别机型：${state.system.deviceInfo.oemDisplayName}",
                style = MaterialTheme.typography.titleSmall
            )
            Text(
                text = "锁屏后提醒延迟时，请在系统应用管理里允许自启动和后台关联启动。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            MedboxButton(
                text = "打开本机后台防杀设置",
                onClick = { NativePowerSettings.openOemKeepAliveSettings(context) },
                variant = MedboxButtonVariant.Tonal,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("keep_alive_oem_btn")
            )
            MedboxButton(
                text = "刷新权限状态",
                onClick = viewModel::refreshSystemStatus,
                variant = MedboxButtonVariant.Outlined,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

// ─── Subpage 4: AI Assistant & Keystore Config ──────────────────────────────────

@Composable
fun SettingsAiSubpage(
    viewModel: SettingsViewModel,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var baseUrl by remember(state.system.storedAiBaseUrl) { mutableStateOf(state.system.storedAiBaseUrl) }
    var model by remember(state.system.storedAiModel) { mutableStateOf(state.system.storedAiModel) }
    var apiKeyInput by remember { mutableStateOf("") }

    SettingsSubpageScaffold(title = "AI 助手与模型密钥", onBack = onBack, testTag = "subpage_ai") {
        SettingsSectionCard("助手操作权限档位") {
            MedboxSegmentedControl(
                options = listOf(
                    MedboxSegmentOption(AssistantPermissionMode.Balanced, "均衡"),
                    MedboxSegmentOption(AssistantPermissionMode.Strict, "逐项确认"),
                    MedboxSegmentOption(AssistantPermissionMode.Readonly, "仅查询")
                ),
                selectedValue = state.prefs.assistantPermissionMode,
                onSelect = viewModel::setAssistantPermissionMode,
                itemTagPrefix = "ai_perm_seg"
            )
            Text(
                text = when (state.prefs.assistantPermissionMode) {
                    AssistantPermissionMode.Balanced -> "打卡和查询自动执行，删除或批量修改需要确认。"
                    AssistantPermissionMode.Strict -> "修改药箱或库存的操作都需要先确认。"
                    AssistantPermissionMode.Readonly -> "只能查询药箱和问答，不能修改数据。"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        SettingsSectionCard("模型接口与加密密钥") {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2)
            ) {
                Icon(Icons.Rounded.Security, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                MedboxStatusBadge(
                    label = if (state.system.hasStoredAiKey) "密钥已硬件加密存储" else "未配置密钥",
                    tone = if (state.system.hasStoredAiKey) MedboxStatusTone.Ok else MedboxStatusTone.Muted
                )
            }
            OutlinedTextField(
                value = baseUrl,
                onValueChange = { baseUrl = it },
                label = { Text("接口地址") },
                placeholder = { Text("https://api.openai.com/v1") },
                singleLine = true,
                shape = MedboxShapes.medium,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("ai_base_url_input")
            )
            OutlinedTextField(
                value = model,
                onValueChange = { model = it },
                label = { Text("模型名称") },
                placeholder = { Text("例如：gpt-4o-mini / deepseek-chat") },
                singleLine = true,
                shape = MedboxShapes.medium,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("ai_model_input")
            )
            OutlinedTextField(
                value = apiKeyInput,
                onValueChange = { apiKeyInput = it },
                label = { Text(if (state.system.hasStoredAiKey) "更换 API Key（留空保留原密钥）" else "API Key") },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                shape = MedboxShapes.medium,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("ai_key_input")
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
                modifier = Modifier.fillMaxWidth()
            ) {
                if (state.system.hasStoredAiKey) {
                    MedboxButton(
                        text = "清除密钥",
                        onClick = {
                            viewModel.clearAiModelConfig()
                            apiKeyInput = ""
                        },
                        variant = MedboxButtonVariant.Danger,
                        modifier = Modifier.weight(1f)
                    )
                }
                MedboxButton(
                    text = "加密保存",
                    onClick = {
                        viewModel.saveAiModelConfig("openai", baseUrl, model, apiKeyInput)
                        apiKeyInput = ""
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("ai_save_config_btn")
                )
            }
        }
    }
}

// ─── Subpage 5: Storage, Cache & Legacy Migration ───────────────────────────────

@Composable
fun SettingsStorageSubpage(
    viewModel: SettingsViewModel,
    snackbarHostState: SnackbarHostState,
    onOpenMigration: () -> Unit,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val usage = state.system.storageUsage
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var backupPassword by remember { mutableStateOf("") }
    var pendingImportRaw by remember { mutableStateOf<String?>(null) }
    var importPreview by remember { mutableStateOf<BackupImportPreview?>(null) }
    var importError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(viewModel) {
        viewModel.events.collectLatest { event ->
            if (event is SettingsEvent.ShowMessage) {
                snackbarHostState.showSnackbar(MedboxSnackbarVisuals(message = event.message))
            }
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            runCatching {
                val json = viewModel.exportBackupJson(backupPassword)
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(json.toByteArray(Charsets.UTF_8))
                    }
                }
            }.onSuccess {
                snackbarHostState.showSnackbar(
                    MedboxSnackbarVisuals(
                        message = if (backupPassword.isNotBlank()) "加密备份已导出（不含密钥）" else "本机备份已导出（不含密钥）"
                    )
                )
            }.onFailure { err ->
                snackbarHostState.showSnackbar(MedboxSnackbarVisuals(message = err.message ?: "导出失败"))
            }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val raw = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                }.getOrNull()
            }
            if (raw.isNullOrBlank()) {
                snackbarHostState.showSnackbar(MedboxSnackbarVisuals(message = "未能读取备份文件内容"))
                return@launch
            }
            pendingImportRaw = raw
            viewModel.previewBackupImport(raw, backupPassword).onSuccess { prev ->
                importPreview = prev
                importError = null
            }.onFailure { err ->
                importPreview = null
                importError = err.message ?: "无法解析备份文件"
            }
        }
    }

    SettingsSubpageScaffold(title = "数据备份与存储", onBack = onBack, testTag = "subpage_storage") {
        SettingsSectionCard("本地备份导出与合并导入") {
            OutlinedTextField(
                value = backupPassword,
                onValueChange = { backupPassword = it },
                label = { Text("备份密码（可选）") },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                shape = MedboxShapes.medium,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("storage_backup_password_input")
            )
            Text(
                text = "备份包含药品、提醒、打卡和库存记录，不含密钥；导入时合并，不会清空已有数据。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
                modifier = Modifier.fillMaxWidth()
            ) {
                MedboxButton(
                    text = "导出备份",
                    onClick = { exportLauncher.launch("xiaoyaohe-backup.json") },
                    variant = MedboxButtonVariant.Tonal,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("storage_export_backup_btn")
                )
                MedboxButton(
                    text = "导入合并",
                    onClick = { importLauncher.launch(arrayOf("application/json", "text/plain", "*/*")) },
                    variant = MedboxButtonVariant.Outlined,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("storage_import_backup_btn")
                )
            }
            if (!importError.isNullOrBlank()) {
                Text(
                    text = importError!!,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }

        SettingsSectionCard("本机存储概览") {
            if (usage != null) {
                StorageStatRow("Room 数据库", NativeSecurityAndStorageService.formatBytes(usage.dbBytes))
                StorageStatRow("药盒照片（${usage.photoCount} 张）", NativeSecurityAndStorageService.formatBytes(usage.photosBytes))
                StorageStatRow("临时缓存", NativeSecurityAndStorageService.formatBytes(usage.cacheBytes))
                StorageStatRow("记录总数", "药品 ${usage.medCount} · 打卡 ${usage.intakeLogCount} · 流水 ${usage.inventoryOpCount}")
            }
            MedboxButton(
                text = "清理临时缓存与孤立图片",
                onClick = viewModel::cleanCache,
                variant = MedboxButtonVariant.Tonal,
                leadingIcon = Icons.Rounded.CleaningServices,
                loading = state.busy,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("storage_clean_cache_btn")
            )
        }

        SettingsSectionCard("旧版数据迁移") {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(text = "v1.4.3 旧数据导入状态", style = MaterialTheme.typography.titleSmall)
                MedboxStatusBadge(
                    label = if (state.prefs.legacyMigrationCompleted) "已完成" else "待核对",
                    tone = if (state.prefs.legacyMigrationCompleted) MedboxStatusTone.Ok else MedboxStatusTone.Info
                )
            }
            MedboxButton(
                text = "检查或重新核对旧版数据",
                onClick = onOpenMigration,
                leadingIcon = Icons.Rounded.Sync,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }

    val preview = importPreview
    val rawToApply = pendingImportRaw
    if (preview != null && rawToApply != null) {
        MedboxBottomSheet(
            title = "备份导入预扫描确认",
            onDismissRequest = {
                importPreview = null
                pendingImportRaw = null
            }
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2)) {
                StorageStatRow("备份类型", if (preview.encrypted) "加密备份" else "标准 JSON 备份")
                StorageStatRow("预计新增药品", "${preview.addedMeds} 项")
                StorageStatRow("预计更新药品", "${preview.updatedMeds} 项")
                StorageStatRow("保留本机较新", "${preview.skippedMeds} 项")
                StorageStatRow("包含记录", "规则 ${preview.totalRules} · 打卡 ${preview.totalLogs} · 流水 ${preview.totalInventoryOps}")
                preview.warnings.forEach { warn ->
                    Text(text = warn, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                Spacer(modifier = Modifier.height(MedboxSpacing.Space2))
                MedboxButton(
                    text = "确认非破坏式合并导入",
                    onClick = {
                        viewModel.applyBackupImport(rawToApply, backupPassword)
                        importPreview = null
                        pendingImportRaw = null
                    },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

// ─── Subpage 6 & 7: LAN & Cloud Sync ────────────────────────────────────────────

@Composable
fun SettingsLanSubpage(
    viewModel: SettingsViewModel,
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val p = state.prefs
    var showAddPeerSheet by remember { mutableStateOf(false) }

    LaunchedEffect(viewModel) {
        viewModel.events.collectLatest { event ->
            if (event is SettingsEvent.ShowMessage) {
                snackbarHostState.showSnackbar(MedboxSnackbarVisuals(message = event.message))
            }
        }
    }

    SettingsSubpageScaffold(title = "局域网同步设置", onBack = onBack, testTag = "subpage_lan") {
        SettingsSectionCard("本机网络与同网段发现") {
            StorageStatRow("本机局域网地址", state.system.lanLocalIp ?: "未连接局域网 Wi-Fi")
            StorageStatRow("传输端口 / 发现端口", "TCP ${LanSyncManager.DEFAULT_SYNC_PORT} / UDP ${LanSyncManager.DISCOVERY_UDP_PORT}")
            if (!state.lanStatusText.isNullOrBlank()) {
                Text(
                    text = state.lanStatusText!!,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
                modifier = Modifier.fillMaxWidth()
            ) {
                MedboxButton(
                    text = "探测同网段设备",
                    onClick = viewModel::probeLanPeers,
                    variant = MedboxButtonVariant.Tonal,
                    loading = state.busy,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("lan_probe_btn")
                )
                MedboxButton(
                    text = "添加配对设备",
                    onClick = { showAddPeerSheet = true },
                    variant = MedboxButtonVariant.Outlined,
                    leadingIcon = Icons.Rounded.Add,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("lan_add_peer_btn")
                )
            }
        }

        SettingsSectionCard("已配对设备") {
            if (state.system.lanKnownPeers.isEmpty()) {
                Text(
                    text = "还没有配对设备。配对后可在同一局域网内加密互传。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                state.system.lanKnownPeers.forEach { peer ->
                    Surface(
                        shape = MedboxShapes.medium,
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(MedboxElevation.BorderWidth, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("lan_peer_${peer.deviceId}")
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(MedboxSpacing.Space3)
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(text = peer.deviceName, style = MaterialTheme.typography.titleSmall)
                                Text(
                                    text = "${peer.host}:${peer.port}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            MedboxButton(
                                text = "同步",
                                onClick = { viewModel.syncWithLanPeer(peer) },
                                variant = MedboxButtonVariant.Tonal,
                                enabled = !state.busy
                            )
                            MedboxIconButton(
                                icon = Icons.Rounded.DeleteOutline,
                                contentDescriptionText = "移除配对设备",
                                onClick = { viewModel.removeLanPeer(peer.deviceId) },
                                tint = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }
            }
        }

        SettingsSectionCard("局域网同步偏好") {
            SettingsSwitchRow(
                title = "自动局域网同步",
                subtitle = "同一 Wi-Fi 下与已配对家人手机定时同步",
                checked = p.lanAutoSyncEnabled,
                onCheckedChange = {
                    viewModel.updateLanPreferences(
                        it, p.lanAutoSyncSilent, p.lanAutoSyncIntervalMinutes, p.lanAllowRemoteOverwrite,
                        p.lanSyncExtraInventory, p.lanSyncExtraReminderPeriods, p.lanSyncExtraPhotos, p.lanSyncExtraApiConfig
                    )
                }
            )
            SettingsSwitchRow(
                title = "共用库存同步",
                subtitle = "同步余量和库存变动；关闭后只同步药品和打卡",
                checked = p.lanSyncExtraInventory,
                onCheckedChange = {
                    viewModel.updateLanPreferences(
                        p.lanAutoSyncEnabled, p.lanAutoSyncSilent, p.lanAutoSyncIntervalMinutes, p.lanAllowRemoteOverwrite,
                        it, p.lanSyncExtraReminderPeriods, p.lanSyncExtraPhotos, p.lanSyncExtraApiConfig
                    )
                }
            )
            SettingsSwitchRow(
                title = "同步药盒照片",
                subtitle = "局域网传输药品照片附件",
                checked = p.lanSyncExtraPhotos,
                onCheckedChange = {
                    viewModel.updateLanPreferences(
                        p.lanAutoSyncEnabled, p.lanAutoSyncSilent, p.lanAutoSyncIntervalMinutes, p.lanAllowRemoteOverwrite,
                        p.lanSyncExtraInventory, p.lanSyncExtraReminderPeriods, it, p.lanSyncExtraApiConfig
                    )
                }
            )
        }
    }

    if (showAddPeerSheet) {
        var peerName by remember { mutableStateOf("") }
        var peerHost by remember { mutableStateOf("192.168.") }
        var peerPort by remember { mutableStateOf(LanSyncManager.DEFAULT_SYNC_PORT.toString()) }
        var peerSecret by remember { mutableStateOf("") }
        MedboxBottomSheet(title = "添加局域网配对设备", onDismissRequest = { showAddPeerSheet = false }) {
            Column(verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space3)) {
                OutlinedTextField(
                    value = peerName,
                    onValueChange = { peerName = it.take(24) },
                    label = { Text("设备名称") },
                    placeholder = { Text("例如：妈妈的手机") },
                    singleLine = true,
                    shape = MedboxShapes.medium,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = peerHost,
                    onValueChange = { peerHost = it.take(32) },
                    label = { Text("局域网地址") },
                    singleLine = true,
                    shape = MedboxShapes.medium,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = peerPort,
                    onValueChange = { peerPort = it.filter(Char::isDigit).take(5) },
                    label = { Text("端口") },
                    singleLine = true,
                    shape = MedboxShapes.medium,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = peerSecret,
                    onValueChange = { peerSecret = it },
                    label = { Text("配对共享密钥") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    shape = MedboxShapes.medium,
                    modifier = Modifier.fillMaxWidth()
                )
                MedboxButton(
                    text = "保存配对设备",
                    onClick = {
                        viewModel.addLanPeer(
                            deviceName = peerName,
                            host = peerHost,
                            port = peerPort.toIntOrNull() ?: LanSyncManager.DEFAULT_SYNC_PORT,
                            secretBase64Url = peerSecret
                        )
                        showAddPeerSheet = false
                    },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

@Composable
fun SettingsCloudSubpage(
    viewModel: SettingsViewModel,
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    val (riseEnter, riseExit) = medboxRiseTransitions()

    LaunchedEffect(viewModel) {
        viewModel.events.collectLatest { event ->
            if (event is SettingsEvent.ShowMessage) {
                snackbarHostState.showSnackbar(MedboxSnackbarVisuals(message = event.message))
            }
        }
    }

    SettingsSubpageScaffold(title = "账号与云同步", onBack = onBack, testTag = "subpage_cloud") {
        SettingsSectionCard("云同步状态") {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(text = "账号状态", style = MaterialTheme.typography.titleSmall)
                MedboxStatusBadge(
                    label = if (state.system.hasCloudSession) "已登录" else "未登录",
                    tone = if (state.system.hasCloudSession) MedboxStatusTone.Ok else MedboxStatusTone.Muted
                )
            }
            AnimatedContent(
                targetState = state.system.hasCloudSession,
                transitionSpec = { riseEnter togetherWith riseExit },
                label = "cloud_session"
            ) { loggedIn ->
                if (loggedIn) {
                    StorageStatRow("当前账号", state.system.cloudUsername.ifBlank { "已登录账号" })
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        MedboxButton(
                            text = "立即同步",
                            onClick = viewModel::triggerCloudPull,
                            loading = state.busy,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("cloud_pull_btn")
                        )
                        MedboxButton(
                            text = "退出登录",
                            onClick = viewModel::logoutCloud,
                            variant = MedboxButtonVariant.Danger,
                            enabled = !state.busy,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("cloud_logout_btn")
                        )
                    }
                } else {
                    Text(
                        text = "不登录也能离线使用。登录后数据在本机加密同步，密码不会上传。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = username,
                        onValueChange = { username = it.take(40) },
                        label = { Text("云端用户名") },
                        singleLine = true,
                        shape = MedboxShapes.medium,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("cloud_username_input")
                    )
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text("主密码") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        shape = MedboxShapes.medium,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("cloud_password_input")
                    )
                    MedboxButton(
                        text = "登录",
                        onClick = {
                            viewModel.loginCloud(username, password)
                            password = ""
                        },
                        loading = state.busy,
                        enabled = username.trim().isNotEmpty() && password.isNotEmpty(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("cloud_login_btn")
                    )
                }
            }
            if (!state.cloudStatusText.isNullOrBlank()) {
                Text(
                    text = state.cloudStatusText!!,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}

// ─── Subpage 8 & 9: Update & About/Diagnostics ──────────────────────────────────

@Composable
fun SettingsUpdateSubpage(
    viewModel: SettingsViewModel,
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val u = state.update

    LaunchedEffect(viewModel) {
        viewModel.events.collectLatest { event ->
            if (event is SettingsEvent.ShowMessage) {
                snackbarHostState.showSnackbar(MedboxSnackbarVisuals(message = event.message))
            }
        }
    }

    SettingsSubpageScaffold(title = "软件更新", onBack = onBack, testTag = "subpage_update") {
        SettingsSectionCard("应用更新") {
            StorageStatRow("当前版本", "v${BuildConfig.VERSION_NAME}")
            StorageStatRow(
                "更新提醒",
                if (state.system.channels.updateChannelSilentVerified) "静默通知（已验证）" else "静默通知"
            )
            StorageStatRow(
                "安装未知应用授权",
                if (NativeAppUpdater.canRequestPackageInstalls(context)) "已授权" else "安装前会先申请授权"
            )
            Text(
                text = "下载中断后可以接着下；更新提醒不响铃、不弹窗。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            MedboxButton(
                text = "检查新版本",
                onClick = viewModel::checkForAppUpdate,
                loading = u.checking,
                enabled = !u.downloading,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("update_check_btn")
            )
            if (!u.statusText.isNullOrBlank()) {
                Text(
                    text = u.statusText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            if (!u.errorText.isNullOrBlank()) {
                Text(
                    text = u.errorText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }

        val (riseEnter, riseExit) = medboxRiseTransitions()
        val latest = u.checkResult?.latest
        val showNewVersion = latest != null && u.checkResult?.hasUpdate == true
        AnimatedVisibility(
            visible = showNewVersion,
            enter = riseEnter,
            exit = riseExit
        ) {
            if (latest != null) {
            SettingsSectionCard("发现新版本 v${latest.version}") {
                if (latest.releaseDate.isNotBlank()) {
                    StorageStatRow("发布日期", latest.releaseDate)
                }
                if (latest.fileSize != null) {
                    StorageStatRow("安装包大小", ResumableHttpDownloader.formatBytes(latest.fileSize))
                }
                if (latest.releaseNotes.isNotBlank()) {
                    Text(
                        text = latest.releaseNotes,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                if (u.downloading) {
                    val speedText = if (u.progress.speedBytesPerSec > 0L) {
                        "${ResumableHttpDownloader.formatBytes(u.progress.speedBytesPerSec)}/s"
                    } else "计算中"
                    StorageStatRow(
                        "下载进度",
                        "${u.progress.percent}% · $speedText"
                    )
                }
                val verified = u.verifiedApk
                if (verified != null) {
                    MedboxButton(
                        text = "立即安装 v${verified.versionName}",
                        onClick = {
                            runCatching {
                                val launched = NativeAppUpdater.launchSystemInstaller(context, verified.file, latest.versionCode)
                                if (!launched) {
                                    scope.launch {
                                        snackbarHostState.showSnackbar(
                                            MedboxSnackbarVisuals(message = "请先在系统设置里允许安装应用，返回后再点安装")
                                        )
                                    }
                                }
                            }.onFailure { err ->
                                scope.launch {
                                    snackbarHostState.showSnackbar(
                                        MedboxSnackbarVisuals(message = err.message ?: "安装包安全校验未通过")
                                    )
                                }
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("update_install_btn")
                    )
                } else {
                    MedboxButton(
                        text = if (u.downloading) "正在下载..." else "下载安装包",
                        onClick = { viewModel.downloadAndVerifyUpdate(latest) },
                        loading = u.downloading,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("update_download_btn")
                    )
                }
            }
            }
        }
    }
}

@Composable
fun SettingsAboutSubpage(
    viewModel: SettingsViewModel,
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()

    SettingsSubpageScaffold(title = "关于与诊断", onBack = onBack, testTag = "subpage_about") {
        SettingsSectionCard("关于小药盒") {
            StorageStatRow("应用版本", "v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            StorageStatRow("应用类型", "原生安卓应用")
            StorageStatRow("密钥存储", "系统加密存储")
        }
        SettingsSectionCard("系统诊断报告") {
            Text(
                text = state.system.diagnosticsText.ifBlank { "正在收集本机状态..." },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("about_diagnostics_text")
            )
            MedboxButton(
                text = "复制诊断报告",
                onClick = {
                    clipboard.setText(AnnotatedString(state.system.diagnosticsText))
                    scope.launch {
                        snackbarHostState.showSnackbar(MedboxSnackbarVisuals(message = "已复制诊断报告（不含密钥）"))
                    }
                },
                variant = MedboxButtonVariant.Tonal,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

// ─── Shared Settings Primitives ─────────────────────────────────────────────────

/** The settings row that opens a subpage, matched by test tag, so the row can morph into the page. */
private fun settingsSharedKey(subpageTag: String): String =
    if (subpageTag == "subpage_lan") "settings_row_sync" else "settings_row_${subpageTag.removePrefix("subpage_")}"

@Composable
private fun SettingsSubpageScaffold(
    title: String,
    onBack: () -> Unit,
    testTag: String,
    content: @Composable () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .medboxShared(settingsSharedKey(testTag))
            .background(MaterialTheme.colorScheme.background)
            .testTag(testTag)
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(MedboxElevation.BorderWidth, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = MedboxSpacing.Space2, vertical = MedboxSpacing.Space2)
            ) {
                MedboxIconButton(
                    icon = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescriptionText = "返回设置",
                    onClick = onBack,
                    modifier = Modifier.testTag("settings_subpage_back_btn")
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.semantics { heading() }
                )
            }
        }
        Column(
            verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space4),
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(MedboxSpacing.Space4)
        ) {
            content()
            Spacer(modifier = Modifier.height(MedboxSpacing.Space4))
        }
    }
}

@Composable
private fun SettingsNavCard(
    title: String,
    content: @Composable () -> Unit
) {
    Surface(
        shape = MedboxShapes.large,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(MedboxElevation.BorderWidth, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space1),
            modifier = Modifier.padding(MedboxSpacing.Space3)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = MedboxSpacing.Space2, vertical = MedboxSpacing.Space1)
            )
            content()
        }
    }
}

@Composable
private fun SettingsRowItem(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    testTag: String,
    badgeText: String? = null,
    badgeTone: MedboxStatusTone = MedboxStatusTone.Muted
) {
    val interactionSource = remember { MutableInteractionSource() }
    Surface(
        onClick = onClick,
        shape = MedboxShapes.medium,
        color = MaterialTheme.colorScheme.surface,
        interactionSource = interactionSource,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = MedboxThemeTokens.minTouchTarget)
            .medboxShared(testTag)
            .testTag(testTag)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space3),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = MedboxSpacing.Space2, vertical = MedboxSpacing.Space3)
        ) {
            Icon(imageVector = icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Column(modifier = Modifier.weight(1f)) {
                Text(text = title, style = MaterialTheme.typography.titleSmall)
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (badgeText != null) {
                MedboxStatusBadge(label = badgeText, tone = badgeTone)
            }
            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun SettingsSectionCard(
    title: String,
    content: @Composable () -> Unit
) {
    Surface(
        shape = MedboxShapes.large,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(MedboxElevation.BorderWidth, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space3),
            modifier = Modifier
                .fillMaxWidth()
                .padding(MedboxSpacing.Space4)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() }
            )
            content()
        }
    }
}

@Composable
private fun SettingsSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String? = null
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = MedboxThemeTokens.minTouchTarget)
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = MedboxSpacing.Space3)) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge)
            Text(text = subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = if (testTag != null) Modifier.testTag(testTag) else Modifier
        )
    }
}

@Composable
private fun PermissionActionRow(
    title: String,
    explanation: String,
    granted: Boolean,
    actionLabel: String,
    onAction: () -> Unit,
    testTag: String
) {
    Surface(
        shape = MedboxShapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(MedboxElevation.BorderWidth, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(testTag)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space3),
            modifier = Modifier
                .fillMaxWidth()
                .padding(MedboxSpacing.Space3)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2)
                ) {
                    Text(text = title, style = MaterialTheme.typography.titleSmall)
                    MedboxStatusBadge(
                        label = if (granted) "已就绪" else "未开启",
                        tone = if (granted) MedboxStatusTone.Ok else MedboxStatusTone.Warn
                    )
                }
                Text(
                    text = explanation,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (!granted) {
                MedboxButton(
                    text = actionLabel,
                    onClick = onAction,
                    variant = MedboxButtonVariant.Tonal
                )
            }
        }
    }
}

@Composable
private fun StorageStatRow(label: String, value: String) {
    Row(
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(text = label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(text = value, style = MaterialTheme.typography.labelLarge)
    }
}

private fun themeLabel(pref: ThemePreference): String = when (pref) {
    ThemePreference.System -> "跟随系统"
    ThemePreference.Light -> "浅色模式"
    ThemePreference.Dark -> "深色模式"
}
