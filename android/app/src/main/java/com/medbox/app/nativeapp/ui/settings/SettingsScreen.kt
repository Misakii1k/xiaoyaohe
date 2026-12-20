package com.medbox.app.nativeapp.ui.settings

import android.Manifest
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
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
import com.medbox.app.nativeapp.platform.power.NativePowerSettings
import com.medbox.app.nativeapp.platform.security.NativeSecurityAndStorageService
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
import com.medbox.app.nativeapp.ui.theme.MedboxElevation
import com.medbox.app.nativeapp.ui.theme.MedboxPillShape
import com.medbox.app.nativeapp.ui.theme.MedboxShapes
import com.medbox.app.nativeapp.ui.theme.MedboxSpacing
import com.medbox.app.nativeapp.ui.theme.MedboxThemeTokens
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
            Surface(
                onClick = { showProfileSheet = true },
                shape = MedboxShapes.extraLarge,
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(MedboxElevation.BorderWidth, MaterialTheme.colorScheme.outlineVariant),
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
                            text = "在库 ${state.activeMedCount} 款药品 · 点按编辑昵称与头像",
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
                    subtitle = if (state.prefs.notificationsEnabled) "已开启 · ${state.periods.count { it.enabled }} 个活跃时段" else "定时提醒已暂停",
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
                    subtitle = "近 90 天日历、补卡与分药记录",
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
                    subtitle = if (state.system.hasStoredAiKey) "已安全加密存储（Android Keystore）" else "尚未配置自定义模型密钥",
                    badgeText = if (state.system.hasStoredAiKey) "已配置" else "未配置",
                    badgeTone = if (state.system.hasStoredAiKey) MedboxStatusTone.Ok else MedboxStatusTone.Muted,
                    onClick = { onNavigateRoute(SecondaryRoutes.SETTINGS_AI) },
                    testTag = "settings_row_ai"
                )
                SettingsRowItem(
                    icon = Icons.Rounded.CloudSync,
                    title = "账号与云同步",
                    subtitle = if (state.system.hasCloudSession) "已登录云端家庭药箱" else "纯本机离线模式（可随时登录同步）",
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
                    } ?: "管理本机数据与旧版无损导入",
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
                    subtitle = "通知通道等级校验与脱敏诊断报告",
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
                subtitle = "由本机 AlarmManager 精确调度，无需后台驻留网页",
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

        SettingsSectionCard("服药时段（早中晚睡前及自定义）") {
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
                subtitle = "需扫描药盒条码或专属二维码方可关闭闹钟",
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
                subtitle = "放大字号与按钮热区至 52dp，适合长辈日常使用",
                checked = state.prefs.careModeEnabled,
                onCheckedChange = viewModel::setCareMode,
                testTag = "appearance_care_switch"
            )
            SettingsSwitchRow(
                title = "壁纸动态取色（Android 12+）",
                subtitle = "保持 4 个服药时段色与状态警示色独立不变",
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
                explanation = "用于发送用药闹钟与系统更新静默提示；拒权时仍可在应用内查看今日计划。",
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
                explanation = "保证手机休眠或锁屏时按分钟准点响铃。",
                granted = state.system.permissions.exactAlarmAllowed,
                actionLabel = "去开启",
                onAction = { NativePowerSettings.openExactAlarmSettings(context) },
                testTag = "perm_row_exact_alarm"
            )
            PermissionActionRow(
                title = "锁屏全屏提醒权限",
                explanation = "允许强提醒在锁屏状态直接亮屏展示。",
                granted = state.system.permissions.fullScreenAllowed,
                actionLabel = "去开启",
                onAction = { NativePowerSettings.openFullScreenIntentSettings(context) },
                testTag = "perm_row_fullscreen"
            )
            PermissionActionRow(
                title = "电池优化白名单",
                explanation = "避免国产系统省电策略延迟闹钟；原生版已无需常驻保活前台通知。",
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
                text = "如发现锁屏后提醒延迟，请在系统应用管理中允许自启动与后台关联启动。",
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
                    AssistantPermissionMode.Balanced -> "常规打卡与查询自动执行，删除或批量改动需您确认。"
                    AssistantPermissionMode.Strict -> "所有会修改药箱或库存的工具都需要您先确认。"
                    AssistantPermissionMode.Readonly -> "仅允许查询药箱与知识问答，禁止修改任何数据。"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        SettingsSectionCard("模型接口与 Keystore 加密密钥") {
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
                label = { Text("接口地址 (Base URL)") },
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
    onOpenMigration: () -> Unit,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val usage = state.system.storageUsage

    SettingsSubpageScaffold(title = "数据备份与存储", onBack = onBack, testTag = "subpage_storage") {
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

        SettingsSectionCard("旧版数据无损迁移") {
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
}

// ─── Subpage 6 & 7: LAN & Cloud Sync Preferences (Phase 8 hooks in full engine) ─

@Composable
fun SettingsLanSubpage(
    viewModel: SettingsViewModel,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val p = state.prefs

    SettingsSubpageScaffold(title = "局域网同步设置", onBack = onBack, testTag = "subpage_lan") {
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
                subtitle = "同步余量与库存变动（不同步时仅同步药品和打卡）",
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
}

@Composable
fun SettingsCloudSubpage(
    viewModel: SettingsViewModel,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    SettingsSubpageScaffold(title = "账号与云同步", onBack = onBack, testTag = "subpage_cloud") {
        SettingsSectionCard("云端同步状态") {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(text = "登录状态", style = MaterialTheme.typography.titleSmall)
                MedboxStatusBadge(
                    label = if (state.system.hasCloudSession) "已登录" else "离线本地",
                    tone = if (state.system.hasCloudSession) MedboxStatusTone.Ok else MedboxStatusTone.Muted
                )
            }
            Text(
                text = "完整端到端加密云同步、扫码单向登录与家庭药箱将在阶段 8 接入，您当前的所有本机数据均离线安全保存在 Room 数据库中。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

// ─── Subpage 8 & 9: Update & About/Diagnostics ──────────────────────────────────

@Composable
fun SettingsUpdateSubpage(
    viewModel: SettingsViewModel,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    SettingsSubpageScaffold(title = "软件更新", onBack = onBack, testTag = "subpage_update") {
        SettingsSectionCard("版本与更新通知规则") {
            StorageStatRow("当前版本", "v${BuildConfig.VERSION_NAME} (code ${BuildConfig.VERSION_CODE})")
            StorageStatRow(
                "更新通知渠道",
                if (state.system.channels.updateChannelSilentVerified) "静默低优先级（已验证）" else "低优先级静默通道"
            )
            Text(
                text = "系统更新提醒仅使用低优先级静默通道（无声音、无振动、前台免打扰），并经 SHA-256 校验后交由系统安装器安装。阶段 9 将接入纯原生断点下载与一键安装。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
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
            StorageStatRow("运行引擎", "Kotlin + Jetpack Compose 原生")
            StorageStatRow("安全存储", "Android Keystore AES-256-GCM")
        }
        SettingsSectionCard("脱敏系统诊断报告") {
            Text(
                text = state.system.diagnosticsText.ifBlank { "正在收集本机状态..." },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("about_diagnostics_text")
            )
            MedboxButton(
                text = "复制脱敏诊断报告",
                onClick = {
                    clipboard.setText(AnnotatedString(state.system.diagnosticsText))
                    scope.launch {
                        snackbarHostState.showSnackbar(MedboxSnackbarVisuals(message = "已复制诊断摘要（不含密钥）"))
                    }
                },
                variant = MedboxButtonVariant.Tonal,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

// ─── Shared Settings Primitives ─────────────────────────────────────────────────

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
    Surface(
        onClick = onClick,
        shape = MedboxShapes.medium,
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = MedboxThemeTokens.minTouchTarget)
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
