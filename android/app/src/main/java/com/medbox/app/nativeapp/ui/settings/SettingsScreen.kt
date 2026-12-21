@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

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
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.ui.platform.LocalDensity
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Check
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.QrCodeScanner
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
import com.medbox.app.nativeapp.data.repository.MedboxJson
import com.medbox.app.nativeapp.domain.schedule.ReminderPlanBuilder
import kotlinx.serialization.encodeToString
import com.medbox.app.nativeapp.data.preferences.AlarmRingtonePreference
import com.medbox.app.nativeapp.data.preferences.AssistantPermissionMode
import com.medbox.app.nativeapp.data.preferences.InventoryDeductionMode
import com.medbox.app.nativeapp.data.preferences.SortTtsRate
import com.medbox.app.nativeapp.data.preferences.ThemePreference
import com.medbox.app.nativeapp.data.preferences.ThemeAccent
import com.medbox.app.nativeapp.data.preferences.LayoutDensity
import com.medbox.app.nativeapp.data.preferences.TextScale
import com.medbox.app.nativeapp.data.preferences.MotionLevel
import com.medbox.app.nativeapp.sync.cloud.CloudAutoSync
import com.medbox.app.nativeapp.sync.cloud.FamilyPanel
import com.medbox.app.nativeapp.ui.theme.accentScheme
import com.medbox.app.lansync.ResumableHttpDownloader
import com.medbox.app.nativeapp.platform.media.rememberCameraCaptureLauncher
import com.medbox.app.nativeapp.platform.power.NativePowerSettings
import com.medbox.app.nativeapp.platform.scanner.NativeBarcodeScannerSheet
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
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.ui.graphics.graphicsLayer
import com.medbox.app.nativeapp.ui.theme.medboxSpatial
import com.medbox.app.nativeapp.ui.theme.SlotAccentColors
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
    val syncStatus by CloudAutoSync.status.collectAsStateWithLifecycle()
    val reviewCount = state.periods.count { it.needsTimeReview(state.prefs.reviewedReminderTimes) }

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

    val handleAvatarUri: (android.net.Uri) -> Unit = { uri ->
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
    val avatarPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) handleAvatarUri(uri)
    }
    val avatarCameraLauncher = rememberCameraCaptureLauncher(onPhotoCaptured = handleAvatarUri)

    LazyColumn(
        contentPadding = PaddingValues(
            start = MedboxSpacing.Space4,
            end = MedboxSpacing.Space4,
            top = 6.dp,
            bottom = 96.dp
        ),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = modifier
            .fillMaxSize()
            .testTag("settings_home_screen")
    ) {
        item(key = "settings_title") {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "设置",
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.weight(1f).testTag("settings_heading").semantics { heading() }
                )
                Surface(
                    onClick = { showProfileSheet = true },
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = MedboxPillShape,
                    modifier = Modifier.fillMaxWidth(0.68f).testTag("settings_profile_card")
                ) {
                    Row(
                        modifier = Modifier.padding(6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val avatar = Modifier.size(38.dp).clip(MedboxPillShape)
                        val bitmap = avatarBitmap
                        if (bitmap != null) {
                            Image(bitmap, null, avatar, contentScale = ContentScale.Crop)
                        } else {
                            Image(androidx.compose.ui.res.painterResource(com.medbox.app.R.drawable.user_avatar_3d), null, avatar)
                        }
                        Column(Modifier.weight(1f)) {
                            Text(
                                state.prefs.userProfileName.ifBlank { "小药盒用户" },
                                style = MaterialTheme.typography.labelLarge,
                                maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                modifier = Modifier.testTag("settings_profile_name")
                            )
                            Text(
                                text = if (state.system.hasCloudSession) syncStatus ?: "已登录" else "仅本机使用",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                        Icon(Icons.Rounded.Edit, "编辑资料", Modifier.size(16.dp))
                        Spacer(Modifier.width(2.dp))
                    }
                }
            }
        }

        item(key = "settings_overview") {
            val usage = state.system.storageUsage
            val metrics = listOf(
                "在库药品" to state.activeMedCount,
                "用药记录" to usage?.intakeLogCount,
                "库存流水" to usage?.inventoryOpCount
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                metrics.forEachIndexed { index, (label, value) ->
                    Column(
                        modifier = Modifier.weight(1f)
                            .clip(RoundedCornerShape(
                                topStart = if (index == 0) 20.dp else 6.dp,
                                bottomStart = if (index == 0) 20.dp else 6.dp,
                                topEnd = if (index == metrics.lastIndex) 20.dp else 6.dp,
                                bottomEnd = if (index == metrics.lastIndex) 20.dp else 6.dp
                            ))
                            .background(MaterialTheme.colorScheme.secondaryContainer)
                            .padding(vertical = 7.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            value?.toString() ?: "—",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                        Text(label, style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer)
                    }
                }
            }
        }
        item(key = "settings_theme") {
            ThemePicker(state.prefs.themePreference, viewModel::setTheme, "settings_theme_seg")
        }
        item(key = "settings_group_daily") {
            SettingsNavCard(title = "通用设置") {
                SettingsRowItem(
                    icon = Icons.Rounded.NotificationsActive,
                    title = "时段与闹钟",
                    subtitle = when {
                        !state.prefs.notificationsEnabled -> "已暂停"
                        reviewCount > 0 -> "${reviewCount} 个时间待核对"
                        !state.system.permissions.allCriticalReady -> "待授权"
                        else -> "已开 ${state.periods.count { it.enabled }} 个时段"
                    },
                    onClick = { onNavigateRoute(SecondaryRoutes.SETTINGS_REMINDERS) },
                    testTag = "settings_row_reminders"
                )
                SettingsRowItem(
                    icon = Icons.Rounded.VolumeUp,
                    title = "外观与语音",
                    subtitle = state.prefs.layoutDensity.label,
                    onClick = { onNavigateRoute(SecondaryRoutes.SETTINGS_APPEARANCE) },
                    testTag = "settings_row_appearance"
                )
                SettingsRowItem(
                    icon = Icons.Rounded.BatteryChargingFull,
                    title = "权限与后台运行",
                    subtitle = if (state.system.permissions.allCriticalReady && state.system.ignoringBatteryOpt) "正常" else "待检查",
                    onClick = { onNavigateRoute(SecondaryRoutes.SETTINGS_KEEP_ALIVE) },
                    testTag = "settings_row_keep_alive"
                )
                SettingsRowItem(
                    icon = Icons.Rounded.CalendarMonth,
                    title = "用药历史",
                    subtitle = "近 90 天",
                    onClick = { onNavigateRoute(SecondaryRoutes.HISTORY) },
                    testTag = "settings_row_history"
                )
            }
        }

        // Sync, AI & Data group
        item(key = "settings_group_sync") {
            SettingsNavCard(title = "助手与数据", accent = MedboxThemeTokens.extendedColors.morning) {
                SettingsRowItem(
                    icon = Icons.Rounded.AutoAwesome,
                    title = "AI 助手",
                    subtitle = if (state.system.hasStoredAiKey) "已设置密钥" else "未设置密钥",
                    onClick = { onNavigateRoute(SecondaryRoutes.SETTINGS_AI) },
                    testTag = "settings_row_ai"
                )
                SettingsRowItem(
                    icon = Icons.Rounded.CloudSync,
                    title = "账号与云同步",
                    subtitle = if (state.system.hasCloudSession) "" else "未登录",
                    onClick = { onNavigateRoute(SecondaryRoutes.SETTINGS_CLOUD) },
                    testTag = "settings_row_cloud"
                )
                SettingsRowItem(
                    icon = Icons.Rounded.Wifi,
                    title = "局域网同步",
                    subtitle = if (state.prefs.lanAutoSyncEnabled) "自动同步" else "手动同步",
                    onClick = { onNavigateRoute(SecondaryRoutes.SETTINGS_SYNC) },
                    testTag = "settings_row_sync"
                )
                SettingsRowItem(
                    icon = Icons.Rounded.Storage,
                    title = "备份与存储",
                    subtitle = state.system.storageUsage?.let {
                        "${it.photoCount} 张照片"
                    } ?: "导入与清理",
                    onClick = { onNavigateRoute(SecondaryRoutes.SETTINGS_STORAGE) },
                    testTag = "settings_row_storage"
                )
            }
        }

        // Update & About group
        item(key = "settings_group_about") {
            SettingsNavCard(title = "应用与诊断", accent = MedboxThemeTokens.extendedColors.evening) {
                SettingsRowItem(
                    icon = Icons.Rounded.SystemUpdate,
                    title = "软件更新",
                    subtitle = "v${BuildConfig.VERSION_NAME}",
                    onClick = { onNavigateRoute(SecondaryRoutes.SETTINGS_UPDATE) },
                    testTag = "settings_row_update"
                )
                SettingsRowItem(
                    icon = Icons.Rounded.Info,
                    title = "关于与诊断",
                    subtitle = "",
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
                    label = { Text("昵称") },
                    singleLine = true,
                    shape = RoundedCornerShape(18.dp),
                    colors = com.medbox.app.nativeapp.ui.components.medboxExpressiveFieldColors(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("profile_name_input")
                )
                SettingsActions {
                    MedboxButton(
                        text = "拍照",
                        onClick = avatarCameraLauncher,
                        variant = MedboxButtonVariant.Tonal,
                        leadingIcon = Icons.Rounded.PhotoCamera,
                        modifier = Modifier.weight(1f)
                    )
                    MedboxButton(
                        text = "选相册",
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

internal fun ReminderPeriodEntity.times() =
    (listOf(time) + ReminderPlanBuilder.parseExtraTimes(extraTimesJson)).distinct()

// Flag unlikely imported defaults for review only. Shift workers can keep their own times.
internal fun ReminderPeriodEntity.needsTimeReview(reviewed: Set<String>): Boolean {
    if (isCustom || !enabled || "$slot=$time" in reviewed) return false
    val hour = time.substringBefore(':').toIntOrNull() ?: return true
    return when (slot) {
        "morning" -> hour !in 3..12
        "noon" -> hour !in 10..16
        "evening" -> hour !in 15..23
        "bedtime" -> hour in 4..17
        else -> false
    }
}

internal fun ReminderPeriodEntity.withTimes(times: List<String>): ReminderPeriodEntity {
    require(times.isNotEmpty() && times.distinct().size == times.size)
    return copy(time = times.first(), extraTimesJson = MedboxJson.encodeToString(times.drop(1).sorted()))
}

@Composable
private fun PeriodTimesEditor(
    period: ReminderPeriodEntity,
    onDismiss: () -> Unit,
    onAcknowledge: (() -> Unit)?,
    onSave: (ReminderPeriodEntity) -> Unit
) {
    var times by remember(period) { mutableStateOf(period.times()) }
    var editing by remember(period) { mutableStateOf<Int?>(null) }
    var duplicate by remember(period) { mutableStateOf(false) }
    val index = editing
    if (index != null) {
        val initial = times.getOrNull(index) ?: times.first()
        MedboxTimePickerSheet(
            title = if (index == 0) "主提醒" else "额外提醒",
            initialHour = initial.substringBefore(':').toIntOrNull() ?: 8,
            initialMinute = initial.substringAfter(':').toIntOrNull() ?: 0,
            onConfirm = { hour, minute ->
                val value = "%02d:%02d".format(java.util.Locale.ROOT, hour, minute)
                duplicate = times.indices.any { it != index && times[it] == value }
                if (!duplicate) {
                    times = times.toMutableList().apply {
                        if (index == size) add(value) else set(index, value)
                    }
                }
                editing = null
            },
            onDismiss = { editing = null }
        )
        return
    }
    MedboxBottomSheet(title = "${period.name ?: period.slot}提醒", onDismissRequest = onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (times.size > 1) Text("额外提醒不增加服药次数", style = MaterialTheme.typography.bodySmall)
            if (duplicate) Text("时间重复", color = MaterialTheme.colorScheme.error)
            times.forEachIndexed { i, time ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    MedboxButton(
                        text = if (i == 0) "主提醒  $time" else "额外提醒  $time",
                        variant = MedboxButtonVariant.Tonal,
                        modifier = Modifier.weight(1f),
                        onClick = { duplicate = false; editing = i }
                    )
                    if (i > 0) MedboxIconButton(
                        icon = Icons.Rounded.DeleteOutline,
                        contentDescriptionText = "移除 $time 提醒",
                        onClick = { duplicate = false; times = times - time }
                    )
                }
            }
            MedboxButton(
                text = "添加提醒时间",
                leadingIcon = Icons.Rounded.Add,
                variant = MedboxButtonVariant.Outlined,
                modifier = Modifier.fillMaxWidth(),
                onClick = { duplicate = false; editing = times.size }
            )
            if (onAcknowledge != null && times == period.times()) {
                MedboxButton("时间无误", onClick = onAcknowledge, modifier = Modifier.fillMaxWidth())
            } else {
                MedboxButton(
                    text = "保存",
                    modifier = Modifier.fillMaxWidth(),
                    enabled = times != period.times(),
                    onClick = { onSave(period.withTimes(times)) }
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
    val context = LocalContext.current
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var editingPeriod by remember { mutableStateOf<ReminderPeriodEntity?>(null) }
    var showAddPeriodSheet by remember { mutableStateOf(false) }
    var showUnlockQr by remember { mutableStateOf(false) }
    var showBindLifeCodeScanner by remember { mutableStateOf(false) }

    val ringtonePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode != android.app.Activity.RESULT_OK) return@rememberLauncherForActivityResult
        val pickedUri = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            result.data?.getParcelableExtra(android.media.RingtoneManager.EXTRA_RINGTONE_PICKED_URI, android.net.Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            result.data?.getParcelableExtra(android.media.RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
        }
        if (pickedUri == null) {
            viewModel.setSystemAlarmRingtone("silent", "静音")
        } else {
            val title = runCatching {
                android.media.RingtoneManager.getRingtone(context, pickedUri)?.getTitle(context)
            }.getOrNull().orEmpty().ifBlank { "系统铃声" }
            viewModel.setSystemAlarmRingtone(pickedUri.toString(), title)
        }
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) viewModel.refreshSystemStatus()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        viewModel.refreshSystemStatus()
    }

    SettingsSubpageScaffold(title = "提醒与时段", onBack = onBack, testTag = "subpage_reminders") {
        val pendingReview = state.periods.filter { it.needsTimeReview(state.prefs.reviewedReminderTimes) }
        if (pendingReview.isNotEmpty()) SettingsSectionCard("核对提醒时间") {
            pendingReview.forEach { period ->
                MedboxButton(
                    text = "${period.name ?: period.slot}   ${period.time}",
                    onClick = { editingPeriod = period },
                    variant = MedboxButtonVariant.Tonal,
                    leadingIcon = Icons.Rounded.Edit,
                    modifier = Modifier.fillMaxWidth().testTag("review_time_${period.slot}")
                )
            }
        }
        SettingsSectionCard("提醒与库存") {
            SettingsSwitchRow(
                title = "用药提醒",
                checked = state.prefs.notificationsEnabled,
                onCheckedChange = viewModel::setNotificationsEnabled,
                testTag = "reminders_master_switch"
            )
            MedboxSegmentedControl(
                options = listOf(
                    MedboxSegmentOption(InventoryDeductionMode.Sort, "分药扣库存"),
                    MedboxSegmentOption(InventoryDeductionMode.Intake, "服药扣库存")
                ),
                selectedValue = state.prefs.inventoryDeductionMode,
                onSelect = viewModel::setInventoryDeductionMode,
                itemTagPrefix = "reminders_deduct_seg"
            )
        }

        SettingsSectionCard("用药强提醒") {
            val permissions = state.system.permissions
            if (!permissions.notificationsEnabled) {
                PermissionActionRow("通知权限", "允许接收用药闹钟", false, "去开启", {
                    if (Build.VERSION.SDK_INT >= 33) permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    else NativePowerSettings.openNotificationSettings(context)
                }, "reminders_notification_permission")
            }
            if (!permissions.exactAlarmAllowed) {
                PermissionActionRow("精确闹钟", "开启后才能准时响铃", false, "去开启", {
                    NativePowerSettings.openExactAlarmSettings(context)
                }, "reminders_exact_permission")
            }
            if (!permissions.fullScreenAllowed) {
                PermissionActionRow("全屏提醒", "锁屏时直接显示服药页", false, "去开启", {
                    NativePowerSettings.openFullScreenIntentSettings(context)
                }, "reminders_fullscreen_permission")
            }
            MedboxButton(
                text = "测试响铃（最长 30 秒）",
                variant = MedboxButtonVariant.Tonal,
                modifier = Modifier.fillMaxWidth().testTag("reminders_test_strong"),
                enabled = permissions.notificationsEnabled,
                onClick = {
                    runCatching {
                        com.medbox.app.AlarmContractBridge.testStrongAlarm(context, state.prefs.alarmSlideUnlockEnabled)
                    }.onFailure {
                        android.widget.Toast.makeText(context, "请检查提醒权限后重试", android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
            )
        }

        SettingsSectionCard("服药时段") {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                state.periods.forEachIndexed { idx, period ->
                    Surface(
                        onClick = { editingPeriod = period },
                        shape = com.medbox.app.nativeapp.ui.components.medboxExpressiveItemShape(
                            index = idx,
                            totalCount = state.periods.size,
                            outerRadius = 20.dp,
                            innerRadius = 6.dp
                        ),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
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
                                text = period.name?.ifBlank { null } ?: period.slot,
                                style = MaterialTheme.typography.titleSmall
                            )
                            Text(
                                text = "${remember(period) { period.times().joinToString("、") }} · ${if (period.mode == "light") "通知" else "闹钟"}",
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
            }
            MedboxButton(
                text = "添加时段",
                onClick = { showAddPeriodSheet = true },
                variant = MedboxButtonVariant.Tonal,
                leadingIcon = Icons.Rounded.Add,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("reminders_add_period_btn")
            )
        }

        SettingsSectionCard("用药闹钟") {
            val currentRingtoneLabel = when {
                state.prefs.alarmRingtoneUri == "silent" -> "静音"
                state.prefs.alarmRingtoneTitle.isNotBlank() -> state.prefs.alarmRingtoneTitle
                else -> "系统默认"
            }
            Text(
                text = "铃声 · $currentRingtoneLabel",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            SettingsActions {
                MedboxButton(
                    text = "更换铃声",
                    onClick = {
                        val existingUri = when {
                            state.prefs.alarmRingtoneUri == "silent" -> null
                            state.prefs.alarmRingtoneUri.isNotBlank() ->
                                runCatching { android.net.Uri.parse(state.prefs.alarmRingtoneUri) }.getOrNull()
                            else -> android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_ALARM)
                        }
                        val intent = android.content.Intent(android.media.RingtoneManager.ACTION_RINGTONE_PICKER).apply {
                            putExtra(android.media.RingtoneManager.EXTRA_RINGTONE_TYPE, android.media.RingtoneManager.TYPE_ALL)
                            putExtra(android.media.RingtoneManager.EXTRA_RINGTONE_TITLE, "选择用药闹钟系统铃声")
                            putExtra(android.media.RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
                            putExtra(android.media.RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, true)
                            putExtra(android.media.RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, existingUri)
                        }
                        runCatching { ringtonePickerLauncher.launch(intent) }.onFailure {
                            android.widget.Toast.makeText(context, "系统未提供铃声选择器", android.widget.Toast.LENGTH_SHORT).show()
                        }
                    },
                    variant = MedboxButtonVariant.Tonal,
                    leadingIcon = Icons.Rounded.VolumeUp,
                    modifier = Modifier.weight(1f).testTag("reminders_pick_system_ringtone")
                )
                if (state.prefs.alarmRingtoneUri.isNotBlank()) {
                    MedboxButton(
                        text = "恢复默认",
                        onClick = viewModel::resetSystemAlarmRingtone,
                        variant = MedboxButtonVariant.Outlined,
                        modifier = Modifier.weight(1f).testTag("reminders_reset_ringtone")
                    )
                }
            }
            SettingsSwitchRow(
                title = "滑动关闭",
                checked = state.prefs.alarmSlideUnlockEnabled,
                onCheckedChange = viewModel::setAlarmSlideUnlock
            )
            SettingsSwitchRow(
                title = "扫码关闭",
                subtitle = "扫码后整组记为已服",
                checked = state.prefs.alarmScanVerifyEnabled,
                onCheckedChange = viewModel::setAlarmScanVerify
            )
            if (state.prefs.alarmScanVerifyEnabled) {
                val isCustomMode = state.prefs.alarmScanVerifyMode == "custom"
                MedboxSegmentedControl(
                    options = listOf(
                        MedboxSegmentOption("generated", "系统码"),
                        MedboxSegmentOption("custom", "自定义码")
                    ),
                    selectedValue = if (isCustomMode) "custom" else "generated",
                    onSelect = { selected ->
                        if (selected == "custom") {
                            showBindLifeCodeScanner = true
                        } else {
                            viewModel.useGeneratedAlarmScanCode(regenerate = false)
                        }
                    },
                    itemTagPrefix = "reminders_scan_mode_seg"
                )
                if (isCustomMode && state.prefs.alarmScanVerifyToken.isNotBlank()) {
                    val boundLabel = state.prefs.alarmScanVerifyCustomLabel.ifBlank { "自定义生活码" }
                    Text(
                        text = "已绑定 · $boundLabel",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    MedboxButton(
                        text = "重新绑定",
                        onClick = { showBindLifeCodeScanner = true },
                        variant = MedboxButtonVariant.Tonal,
                        leadingIcon = Icons.Rounded.QrCodeScanner,
                        modifier = Modifier.fillMaxWidth().testTag("reminders_bind_custom_qr")
                    )
                } else if (isCustomMode) {
                    MedboxButton(
                        text = "扫码绑定",
                        onClick = { showBindLifeCodeScanner = true },
                        variant = MedboxButtonVariant.Filled,
                        leadingIcon = Icons.Rounded.QrCodeScanner,
                        modifier = Modifier.fillMaxWidth().testTag("reminders_bind_custom_qr")
                    )
                } else if (state.prefs.alarmScanVerifyToken.isNotBlank()) {
                    SettingsActions {
                        MedboxButton(
                            text = "查看解锁码",
                            onClick = { showUnlockQr = true },
                            variant = MedboxButtonVariant.Tonal,
                            modifier = Modifier.weight(1f).testTag("reminders_unlock_qr")
                        )
                        MedboxButton(
                            text = "绑定其他码",
                            onClick = { showBindLifeCodeScanner = true },
                            variant = MedboxButtonVariant.Outlined,
                            leadingIcon = Icons.Rounded.QrCodeScanner,
                            modifier = Modifier.weight(1f).testTag("reminders_bind_custom_qr")
                        )
                    }
                }
            }
        }
    }

    if (showBindLifeCodeScanner) {
        NativeBarcodeScannerSheet(
            title = "扫二维码或条形码",
            qrOnly = false,
            onCodeDetected = { code ->
                showBindLifeCodeScanner = false
                viewModel.bindCustomAlarmScanCode(code)
            },
            onDismiss = { showBindLifeCodeScanner = false }
        )
    }

    if (showUnlockQr && state.prefs.alarmScanVerifyToken.isNotBlank()) {
        MedboxBottomSheet(title = "闹钟解锁码", onDismissRequest = { showUnlockQr = false }) {
            Column(verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space3)) {
                PairingQr(state.prefs.alarmScanVerifyToken)
            }
        }
    }

    editingPeriod?.let { original ->
        val current = state.periods.find { it.slot == original.slot }
        if (current != null) {
            PeriodTimesEditor(
                current,
                onDismiss = { editingPeriod = null },
                onAcknowledge = if (current.needsTimeReview(state.prefs.reviewedReminderTimes)) {
                    { viewModel.acknowledgeTime(current); editingPeriod = null }
                } else null
            ) {
                viewModel.updateReminderPeriod(it)
                editingPeriod = null
            }
        }
    }

    if (showAddPeriodSheet) {
        var name by remember { mutableStateOf("") }
        var time by remember { mutableStateOf("15:00") }
        var pickingTime by remember { mutableStateOf(false) }
        if (pickingTime) {
            MedboxTimePickerSheet(
                title = "主提醒",
                initialHour = time.substringBefore(':').toInt(),
                initialMinute = time.substringAfter(':').toInt(),
                onConfirm = { hour, minute ->
                    time = "%02d:%02d".format(java.util.Locale.ROOT, hour, minute)
                    pickingTime = false
                },
                onDismiss = { pickingTime = false }
            )
        } else MedboxBottomSheet(title = "添加时段", onDismissRequest = { showAddPeriodSheet = false }) {
            Column(verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space3)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(12) },
                    label = { Text("时段名称") },
                    placeholder = { Text("例如：下午茶、加餐前") },
                    singleLine = true,
                    shape = RoundedCornerShape(18.dp),
                    colors = com.medbox.app.nativeapp.ui.components.medboxExpressiveFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
                MedboxButton(
                    text = "主提醒  $time",
                    onClick = { pickingTime = true },
                    variant = MedboxButtonVariant.Tonal,
                    modifier = Modifier.fillMaxWidth()
                )
                MedboxButton(
                    text = "添加时段",
                    onClick = {
                        viewModel.addCustomReminderPeriod(name, time)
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

private val LayoutDensity.label get() = when (this) {
    LayoutDensity.Compact -> "紧凑"
    LayoutDensity.Standard -> "标准"
    LayoutDensity.Care -> "关怀"
}

@Composable
private fun AccentPicker(value: ThemeAccent?, onSelect: (ThemeAccent) -> Unit) {
    val colors = listOf(
        ThemeAccent.Forest to "松绿", ThemeAccent.Ocean to "海蓝",
        ThemeAccent.Iris to "鸢紫", ThemeAccent.Rose to "玫红"
    )
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        colors.forEach { (accent, name) ->
            val scheme = remember(accent) { accentScheme(accent, false) }
            val active = value == accent
            Surface(
                selected = active, onClick = { onSelect(accent) },
                shape = RoundedCornerShape(if (active) 24.dp else 12.dp),
                color = scheme.primaryContainer,
                modifier = Modifier.weight(1f).defaultMinSize(minHeight = MedboxThemeTokens.minTouchTarget)
                    .testTag("accent_${accent.name}").semantics { contentDescription = name }
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Box(
                        modifier = Modifier.size(if (active) 32.dp else 24.dp).clip(MedboxPillShape).background(scheme.primary),
                        contentAlignment = Alignment.Center
                    ) {
                        if (active) Icon(Icons.Rounded.Check, null, Modifier.size(18.dp), tint = scheme.onPrimary)
                    }
                }
            }
        }
    }
}

@Composable
fun SettingsAppearanceSubpage(
    viewModel: SettingsViewModel,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    val pref = state.prefs.appearance
    SettingsSubpageScaffold(title = "外观与语音", onBack = onBack, testTag = "subpage_appearance") {
        SettingsSectionCard("主题") {
            ThemePicker(state.prefs.themePreference, viewModel::setTheme, "appearance_theme_seg")
            val supported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
            AccentPicker(pref.accent.takeUnless { supported && state.prefs.dynamicColorEnabled }, viewModel::setAccent)
            if (supported) SettingsSwitchRow(
                title = "跟随壁纸",
                checked = state.prefs.dynamicColorEnabled,
                onCheckedChange = viewModel::setDynamicColor,
                testTag = "appearance_dynamic_switch"
            )
        }
        SettingsSectionCard("布局") {
            MedboxSegmentedControl(
                options = LayoutDensity.entries.map { MedboxSegmentOption(it, it.label) },
                selectedValue = state.prefs.layoutDensity, onSelect = viewModel::setDensity,
                itemTagProvider = { index, option ->
                    if (option.value == LayoutDensity.Care) "appearance_care_switch" else "appearance_density_$index"
                }
            )
            Text("字号", style = MaterialTheme.typography.labelLarge)
            MedboxSegmentedControl(
                options = listOf(
                    MedboxSegmentOption(TextScale.Small, "较小"),
                    MedboxSegmentOption(TextScale.System, "系统"),
                    MedboxSegmentOption(TextScale.Large, "较大")
                ),
                selectedValue = pref.text, onSelect = viewModel::setTextScale,
                itemTagPrefix = "appearance_font"
            )
            Text("动效", style = MaterialTheme.typography.labelLarge)
            MedboxSegmentedControl(
                options = listOf(
                    MedboxSegmentOption(MotionLevel.Off, "关闭"),
                    MedboxSegmentOption(MotionLevel.Gentle, "柔和"),
                    MedboxSegmentOption(MotionLevel.Expressive, "灵动")
                ),
                selectedValue = pref.motion, onSelect = viewModel::setMotion,
                itemTagPrefix = "appearance_motion"
            )
        }

        SettingsSectionCard("分药播报") {
            SettingsSwitchRow(
                title = "自动朗读",
                checked = state.prefs.sortTtsEnabled,
                onCheckedChange = { viewModel.setSortTts(it, state.prefs.sortTtsRate) }
            )
            MedboxSegmentedControl(
                options = listOf(
                    MedboxSegmentOption(SortTtsRate.Normal, "正常"),
                    MedboxSegmentOption(SortTtsRate.Slow, "慢速")
                ),
                selectedValue = state.prefs.sortTtsRate,
                onSelect = { viewModel.setSortTts(state.prefs.sortTtsEnabled, it) },
                itemTagPrefix = "appearance_tts_rate"
            )
            MedboxButton(
                text = "试听",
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

    SettingsSubpageScaffold(title = "权限与后台运行", onBack = onBack, testTag = "subpage_keep_alive") {
        SettingsSectionCard("提醒权限") {
            PermissionActionRow(
                title = "通知权限",
                explanation = "接收用药和更新通知",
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
                title = "精确闹钟",
                explanation = "锁屏时准点响铃",
                granted = state.system.permissions.exactAlarmAllowed,
                actionLabel = "去开启",
                onAction = { NativePowerSettings.openExactAlarmSettings(context) },
                testTag = "perm_row_exact_alarm"
            )
            PermissionActionRow(
                title = "全屏提醒",
                explanation = "锁屏时亮屏提醒",
                granted = state.system.permissions.fullScreenAllowed,
                actionLabel = "去开启",
                onAction = { NativePowerSettings.openFullScreenIntentSettings(context) },
                testTag = "perm_row_fullscreen"
            )
            PermissionActionRow(
                title = "电池优化白名单",
                explanation = "避免省电模式延迟提醒",
                granted = state.system.ignoringBatteryOpt,
                actionLabel = "加入白名单",
                onAction = { NativePowerSettings.requestIgnoreBatteryOptimizations(context) },
                testTag = "perm_row_battery"
            )
        }

        SettingsSectionCard(state.system.deviceInfo.oemDisplayName) {
            MedboxButton(
                text = "后台运行设置",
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

    SettingsSubpageScaffold(title = "AI 助手", onBack = onBack, testTag = "subpage_ai") {
        SettingsSectionCard("操作权限") {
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
            if (state.prefs.assistantPermissionMode == AssistantPermissionMode.Balanced) Text(
                text = "可自动打卡，删除或批量修改需确认",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        SettingsSectionCard("模型设置") {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2)
            ) {
                Icon(Icons.Rounded.Security, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                MedboxStatusBadge(
                    label = if (state.system.hasStoredAiKey) "密钥已加密" else "未配置密钥",
                    tone = if (state.system.hasStoredAiKey) MedboxStatusTone.Ok else MedboxStatusTone.Muted
                )
            }
            OutlinedTextField(
                value = baseUrl,
                onValueChange = { baseUrl = it },
                label = { Text("接口地址") },
                placeholder = { Text("https://api.openai.com/v1") },
                singleLine = true,
                shape = RoundedCornerShape(18.dp),
                colors = com.medbox.app.nativeapp.ui.components.medboxExpressiveFieldColors(),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("ai_base_url_input")
            )
            OutlinedTextField(
                value = model,
                onValueChange = { model = it },
                label = { Text("模型名称") },
                placeholder = { Text("如 gpt-4o-mini") },
                singleLine = true,
                shape = RoundedCornerShape(18.dp),
                colors = com.medbox.app.nativeapp.ui.components.medboxExpressiveFieldColors(),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("ai_model_input")
            )
            OutlinedTextField(
                value = apiKeyInput,
                onValueChange = { apiKeyInput = it },
                label = { Text(if (state.system.hasStoredAiKey) "新密钥（留空不改）" else "API Key") },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                shape = RoundedCornerShape(18.dp),
                colors = com.medbox.app.nativeapp.ui.components.medboxExpressiveFieldColors(),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("ai_key_input")
            )
            SettingsActions {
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
                        message = if (backupPassword.isNotBlank()) "已导出加密备份" else "已导出备份"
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
        SettingsSectionCard("本机备份") {
            OutlinedTextField(
                value = backupPassword,
                onValueChange = { backupPassword = it },
                label = { Text("备份密码（可选）") },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                shape = RoundedCornerShape(18.dp),
                colors = com.medbox.app.nativeapp.ui.components.medboxExpressiveFieldColors(),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("storage_backup_password_input")
            )
            Text(
                text = "不含密钥，导入时保留现有数据",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            SettingsActions {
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

        SettingsSectionCard("存储用量") {
            if (usage != null) {
                StorageStatRow("数据库", NativeSecurityAndStorageService.formatBytes(usage.dbBytes))
                StorageStatRow("药盒照片（${usage.photoCount} 张）", NativeSecurityAndStorageService.formatBytes(usage.photosBytes))
                StorageStatRow("临时缓存", NativeSecurityAndStorageService.formatBytes(usage.cacheBytes))
                StorageStatRow("记录总数", "药品 ${usage.medCount} · 打卡 ${usage.intakeLogCount} · 流水 ${usage.inventoryOpCount}")
            }
            MedboxButton(
                text = "清理缓存和无关联图片",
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
            FlowRow(
                itemVerticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space1),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(text = "v1.4.3 数据", style = MaterialTheme.typography.titleSmall)
                MedboxStatusBadge(
                    label = if (state.prefs.legacyMigrationCompleted) "已完成" else "待核对",
                    tone = if (state.prefs.legacyMigrationCompleted) MedboxStatusTone.Ok else MedboxStatusTone.Info
                )
            }
            MedboxButton(
                text = "核对旧数据",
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
            title = "导入预览",
            onDismissRequest = {
                importPreview = null
                pendingImportRaw = null
            }
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2)) {
                StorageStatRow("备份类型", if (preview.encrypted) "加密备份" else "普通备份")
                StorageStatRow("预计新增药品", "${preview.addedMeds} 项")
                StorageStatRow("预计更新药品", "${preview.updatedMeds} 项")
                StorageStatRow("保留本机较新", "${preview.skippedMeds} 项")
                StorageStatRow("包含记录", "规则 ${preview.totalRules} · 打卡 ${preview.totalLogs} · 流水 ${preview.totalInventoryOps}")
                preview.warnings.forEach { warn ->
                    Text(text = warn, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                Spacer(modifier = Modifier.height(MedboxSpacing.Space2))
                MedboxButton(
                    text = "确认合并",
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

    SettingsSubpageScaffold(title = "局域网同步", onBack = onBack, testTag = "subpage_lan") {
        SettingsSectionCard("扫码同步") { LanQrPanel(viewModel) }
        SettingsSectionCard("本机网络") {
            StorageStatRow("本机地址", state.system.lanLocalIp ?: "未连接局域网 Wi-Fi")
            StorageStatRow("传输 / 发现端口", "TCP ${LanSyncManager.DEFAULT_SYNC_PORT} / UDP ${LanSyncManager.DISCOVERY_UDP_PORT}")
            if (!state.lanStatusText.isNullOrBlank()) {
                Text(
                    text = state.lanStatusText!!,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            SettingsActions {
                MedboxButton(
                    text = "搜索设备",
                    onClick = viewModel::probeLanPeers,
                    variant = MedboxButtonVariant.Tonal,
                    loading = state.busy,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("lan_probe_btn")
                )
                MedboxButton(
                    text = "添加设备",
                    onClick = { showAddPeerSheet = true },
                    variant = MedboxButtonVariant.Outlined,
                    leadingIcon = Icons.Rounded.Add,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("lan_add_peer_btn")
                )
            }
        }

        if (state.system.lanKnownPeers.isNotEmpty()) {
            SettingsSectionCard("已配对设备") {
                state.system.lanKnownPeers.forEachIndexed { idx, peer ->
                    Surface(
                        shape = com.medbox.app.nativeapp.ui.components.medboxExpressiveItemShape(
                            index = idx,
                            totalCount = state.system.lanKnownPeers.size,
                            outerRadius = 20.dp,
                            innerRadius = 6.dp
                        ),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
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

        SettingsSectionCard("同步选项") {
            SettingsSwitchRow(
                title = "同一 Wi-Fi 下自动同步",
                checked = p.lanAutoSyncEnabled,
                onCheckedChange = {
                    viewModel.updateLanPreferences(
                        it, p.lanAutoSyncSilent, p.lanAutoSyncIntervalMinutes, p.lanAllowRemoteOverwrite,
                        p.lanSyncExtraInventory, p.lanSyncExtraReminderPeriods, p.lanSyncExtraPhotos, p.lanSyncExtraApiConfig
                    )
                }
            )
            SettingsSwitchRow(
                title = "同步库存",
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
        MedboxBottomSheet(title = "添加设备", onDismissRequest = { showAddPeerSheet = false }) {
            Column(verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space3)) {
                OutlinedTextField(
                    value = peerName,
                    onValueChange = { peerName = it.take(24) },
                    label = { Text("设备名称") },
                    singleLine = true,
                    shape = RoundedCornerShape(18.dp),
                    colors = com.medbox.app.nativeapp.ui.components.medboxExpressiveFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = peerHost,
                    onValueChange = { peerHost = it.take(32) },
                    label = { Text("局域网地址") },
                    singleLine = true,
                    shape = RoundedCornerShape(18.dp),
                    colors = com.medbox.app.nativeapp.ui.components.medboxExpressiveFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = peerPort,
                    onValueChange = { peerPort = it.filter(Char::isDigit).take(5) },
                    label = { Text("端口") },
                    singleLine = true,
                    shape = RoundedCornerShape(18.dp),
                    colors = com.medbox.app.nativeapp.ui.components.medboxExpressiveFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = peerSecret,
                    onValueChange = { peerSecret = it },
                    label = { Text("配对共享密钥") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    shape = RoundedCornerShape(18.dp),
                    colors = com.medbox.app.nativeapp.ui.components.medboxExpressiveFieldColors(),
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
    val syncStatus by CloudAutoSync.status.collectAsStateWithLifecycle()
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
        SettingsSectionCard(if (state.system.hasCloudSession) "当前账号" else "登录") {
            CloudQrPanel(viewModel, state)
            AnimatedContent(
                targetState = state.system.hasCloudSession,
                transitionSpec = { riseEnter togetherWith riseExit },
                label = "cloud_session"
            ) { loggedIn ->
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space3)
                ) {
                    if (loggedIn) {
                        StorageStatRow(state.system.cloudUsername.ifBlank { "当前账号" }, syncStatus ?: "已登录")
                        SettingsActions {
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
                        OutlinedTextField(
                            value = username,
                            onValueChange = { username = it.take(40) },
                            label = { Text("云端用户名") },
                            singleLine = true,
                            shape = RoundedCornerShape(18.dp),
                            colors = com.medbox.app.nativeapp.ui.components.medboxExpressiveFieldColors(),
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
                            shape = RoundedCornerShape(18.dp),
                            colors = com.medbox.app.nativeapp.ui.components.medboxExpressiveFieldColors(),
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
            }
            if (!state.system.hasCloudSession && !state.cloudStatusText.isNullOrBlank()) {
                Text(
                    text = state.cloudStatusText!!,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
        if (state.system.hasCloudSession) SettingsSectionCard("家庭药箱") { FamilyPanel() }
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
        SettingsSectionCard("当前版本  v${BuildConfig.VERSION_NAME}") {
            if (!NativeAppUpdater.canRequestPackageInstalls(context)) {
                StorageStatRow("安装权限", "安装前申请")
            }
            MedboxButton(
                text = "检查新版本",
                onClick = viewModel::checkForAppUpdate,
                loading = u.checking,
                enabled = !u.downloading,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("update_check_btn")
            )
            if (!u.statusText.isNullOrBlank() && !u.checking && !u.downloading && u.checkResult?.hasUpdate != true) {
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
                                            MedboxSnackbarVisuals(message = "请在系统设置中允许安装，再返回重试")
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

private val LocalGroupAccent = androidx.compose.runtime.staticCompositionLocalOf<SlotAccentColors?> { null }

@Composable
private fun ThemePicker(selected: ThemePreference, onSelect: (ThemePreference) -> Unit, prefix: String) {
    MedboxSegmentedControl(
        options = listOf(
            MedboxSegmentOption(ThemePreference.System, "跟随系统", Icons.Rounded.PhoneAndroid),
            MedboxSegmentOption(ThemePreference.Light, "浅色", Icons.Rounded.LightMode),
            MedboxSegmentOption(ThemePreference.Dark, "深色", Icons.Rounded.DarkMode)
        ),
        selectedValue = selected, onSelect = onSelect, itemTagPrefix = prefix
    )
}

@Composable
private fun SettingsGlyph(icon: ImageVector) {
    val accent = LocalGroupAccent.current
    val baseBg = accent?.bg ?: MaterialTheme.colorScheme.primaryContainer
    val baseFg = accent?.fg ?: MaterialTheme.colorScheme.primary
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(if (MedboxThemeTokens.careMode) 36.dp else 30.dp)
            .clip(MedboxPillShape)
            .background(baseBg)
    ) {
        Icon(icon, null, Modifier.size(18.dp), tint = baseFg)
    }
}

@Composable
private fun SettingsActions(content: @Composable FlowRowScope.() -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val paired = maxWidth >= 280.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            maxItemsInEachRow = if (paired) 2 else 1,
            verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
            horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
            content = content
        )
    }
}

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
            .background(MaterialTheme.colorScheme.background)
            .testTag(testTag)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 4.dp)
        ) {
            MedboxIconButton(
                icon = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescriptionText = "返回设置",
                onClick = onBack,
                modifier = Modifier.clip(MedboxPillShape).background(MaterialTheme.colorScheme.surface)
                    .testTag("settings_subpage_back_btn")
            )
            Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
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
    accent: SlotAccentColors? = null,
    content: @Composable () -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelMedium,
            color = accent?.fg ?: MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(start = 8.dp, bottom = 4.dp).semantics { heading() }
        )
        androidx.compose.runtime.CompositionLocalProvider(LocalGroupAccent provides accent) {
            Column(
                verticalArrangement = Arrangement.spacedBy(2.dp),
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp))
            ) { content() }
        }
    }
}

@Composable
private fun SettingsRowItem(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    testTag: String
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.975f else 1f, medboxSpatial(), label = "settingsPress")
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(6.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        interactionSource = interactionSource,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = MedboxThemeTokens.minTouchTarget)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .testTag(testTag)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space3),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp)
        ) {
            SettingsGlyph(icon)
            BoxWithConstraints(Modifier.weight(1f)) {
                val compact = !MedboxThemeTokens.careMode &&
                    maxWidth >= 218.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
                if (compact) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(title, style = MaterialTheme.typography.titleSmall)
                        Spacer(Modifier.weight(1f))
                        if (subtitle.isNotBlank()) Text(subtitle, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else {
                    Column {
                        Text(title, style = MaterialTheme.typography.titleSmall)
                        if (subtitle.isNotBlank()) Text(subtitle, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            Icon(Icons.Rounded.ChevronRight, null, Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun SettingsSectionCard(
    title: String,
    content: @Composable () -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .padding(start = MedboxSpacing.Space2, bottom = MedboxSpacing.Space2)
                .semantics { heading() }
        )
        Surface(
            shape = MedboxShapes.large,
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space3),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(MedboxSpacing.Space4)
            ) {
                content()
            }
        }
    }
}

@Composable
private fun SettingsSwitchRow(
    title: String,
    subtitle: String? = null,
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
            if (!subtitle.isNullOrBlank()) Text(text = subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier
            .fillMaxWidth()
            .testTag(testTag)
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space1),
            modifier = Modifier.fillMaxWidth().padding(vertical = MedboxSpacing.Space2)
        ) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
                verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space1),
                itemVerticalAlignment = Alignment.CenterVertically
            ) {
                Text(text = title, style = MaterialTheme.typography.titleSmall)
                if (granted) {
                    MedboxStatusBadge(label = "已开启", tone = MedboxStatusTone.Ok)
                } else {
                    MedboxButton(
                        text = actionLabel,
                        onClick = onAction,
                        variant = MedboxButtonVariant.Tonal
                    )
                }
            }
            if (!granted) Text(
                text = explanation,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun StorageStatRow(label: String, value: String) {
    FlowRow(
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space1),
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(text = label, modifier = Modifier.padding(end = MedboxSpacing.Space3), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(text = value, style = MaterialTheme.typography.labelLarge)
    }
}
