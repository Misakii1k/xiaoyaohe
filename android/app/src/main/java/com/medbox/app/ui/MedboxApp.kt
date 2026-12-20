package com.medbox.app.ui

import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.EventNote
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.Medication
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Widgets
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.EventNote
import androidx.compose.material.icons.rounded.FormatSize
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.Medication
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.Widgets
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.medbox.app.BuildConfig
import com.medbox.app.data.LegacyJsonParsers
import com.medbox.app.data.MedboxLocalStore
import com.medbox.app.data.NativeMedication
import com.medbox.app.data.NativeTodayDose
import com.medbox.app.migration.LegacyMigrationState
import com.medbox.app.migration.LegacyWebDataMigrator
import com.medbox.app.ui.components.ExpressiveButton
import com.medbox.app.ui.components.ExpressiveCircularWavyProgressIndicator
import com.medbox.app.ui.components.ExpressiveConnectedButtonGroup
import com.medbox.app.ui.theme.LocalMedboxExtendedColors
import com.medbox.app.ui.theme.MedboxTheme
import com.medbox.app.update.NativeAppUpdater
import com.medbox.app.update.NativeUpdateBottomSheet
import com.medbox.app.update.NativeUpdateState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class MainTab(
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
) {
    TODAY("今日", Icons.Rounded.EventNote, Icons.Outlined.EventNote),
    MEDS("药品", Icons.Rounded.Medication, Icons.Outlined.Medication),
    SORT("分药", Icons.Rounded.Widgets, Icons.Outlined.Widgets),
    INVENTORY("库存", Icons.Rounded.Inventory2, Icons.Outlined.Inventory2),
    PROFILE("我的", Icons.Rounded.Person, Icons.Outlined.Person),
}

private data class SampleMedDose(
    val id: String,
    val name: String,
    val dose: String,
    val slot: String,
    val taken: Boolean,
)

@Composable
fun MedboxApp() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val localStore = remember { MedboxLocalStore.getInstance(context.applicationContext) }
    val migrator = remember { LegacyWebDataMigrator(context.applicationContext, localStore) }
    val migrationState by migrator.state.collectAsState()
    val updater = remember { NativeAppUpdater(context.applicationContext) }
    val updateState by updater.state.collectAsState()

    var darkTheme by rememberSaveable { mutableStateOf(false) }
    var dynamicColor by rememberSaveable { mutableStateOf(false) }
    var careMode by rememberSaveable { mutableStateOf(false) }
    var currentTab by rememberSaveable { mutableStateOf(MainTab.TODAY) }
    var showUpdateSheet by rememberSaveable { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }

    var medications by remember { mutableStateOf<List<NativeMedication>>(emptyList()) }
    var todayDoses by remember { mutableStateOf<List<NativeTodayDose>>(emptyList()) }

    suspend fun reloadLocalData() {
        val (loadedMeds, loadedDoses, legacyCareMode) = withContext(Dispatchers.IO) {
            Triple(
                localStore.listActiveMedications(),
                localStore.buildTodayDoses(),
                localStore.readLegacyCareModePreference(),
            )
        }
        medications = loadedMeds
        todayDoses = loadedDoses
        if (legacyCareMode != null) {
            careMode = legacyCareMode
        }
    }

    // 启动时自动检查并导入旧版架构数据（覆盖安装后首次启动一次性无感迁移）
    LaunchedEffect(Unit) {
        reloadLocalData()
        val result = migrator.runAutoMigrationIfNeeded()
        if (result is LegacyMigrationState.Completed && result.newlyImported) {
            reloadLocalData()
            snackbarHostState.showSnackbar(
                message = "已自动导入旧版数据：${result.stats.summaryText()}",
                duration = SnackbarDuration.Long,
            )
        } else if (result is LegacyMigrationState.Failed) {
            snackbarHostState.showSnackbar(
                message = "旧版数据自动导入未完成，可在「我的」中重试",
                duration = SnackbarDuration.Short,
            )
        }
    }

    // 启动静默检查纯安卓更新（不打扰，有新版时在「我的」底栏点亮徽标）
    LaunchedEffect(Unit) {
        updater.checkForUpdate(manual = false)
    }

    val hasUpdateBadge = updateState is NativeUpdateState.Available ||
        updateState is NativeUpdateState.ReadyToInstall

    MedboxTheme(
        darkTheme = darkTheme,
        dynamicColor = dynamicColor,
        careMode = careMode,
    ) {
        val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

        Scaffold(
            modifier = Modifier
                .fillMaxSize()
                .nestedScroll(scrollBehavior.nestedScrollConnection),
            containerColor = MaterialTheme.colorScheme.surface,
            snackbarHost = { SnackbarHost(snackbarHostState) },
            topBar = {
                LargeTopAppBar(
                    title = {
                        Text(
                            text = when (currentTab) {
                                MainTab.TODAY -> "今日用药"
                                MainTab.MEDS -> "药品库"
                                MainTab.SORT -> "智能分药"
                                MainTab.INVENTORY -> "药箱库存"
                                MainTab.PROFILE -> "我的与设置"
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    actions = {
                        FilledTonalButton(
                            onClick = {
                                scope.launch {
                                    snackbarHostState.showSnackbar("AI 助手原生模块将在 Phase 4 接入")
                                }
                            },
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                            modifier = Modifier
                                .padding(end = 12.dp)
                                .heightIn(min = 40.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.AutoAwesome,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("AI 助手", maxLines = 1, softWrap = false)
                        }
                    },
                    scrollBehavior = scrollBehavior,
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                        scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                    ),
                )
            },
            bottomBar = {
                NavigationBar(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                ) {
                    MainTab.entries.forEach { tab ->
                        val selected = currentTab == tab
                        NavigationBarItem(
                            selected = selected,
                            onClick = { currentTab = tab },
                            icon = {
                                val iconVector = if (selected) tab.selectedIcon else tab.unselectedIcon
                                if (tab == MainTab.PROFILE && hasUpdateBadge) {
                                    BadgedBox(badge = { Badge() }) {
                                        Icon(iconVector, contentDescription = tab.label)
                                    }
                                } else {
                                    Icon(iconVector, contentDescription = tab.label)
                                }
                            },
                            label = { Text(tab.label, maxLines = 1, softWrap = false) },
                        )
                    }
                }
            },
            floatingActionButton = {
                if (currentTab == MainTab.MEDS || currentTab == MainTab.INVENTORY) {
                    FloatingActionButton(
                        onClick = {
                            scope.launch {
                                snackbarHostState.showSnackbar("原生新增药品抽屉将在 Phase 3 接入")
                            }
                        },
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = "添加")
                    }
                }
            },
        ) { innerPadding ->
            when (currentTab) {
                MainTab.TODAY -> TodayScreen(
                    contentPadding = innerPadding,
                    migrationState = migrationState,
                    realDoses = todayDoses,
                    onToggleRealDose = { dose, taken ->
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                localStore.setTodayDoseTaken(dose, taken)
                            }
                            reloadLocalData()
                            if (taken) {
                                val result = snackbarHostState.showSnackbar(
                                    message = "已记录服用 ${dose.name}",
                                    actionLabel = "撤销",
                                    duration = SnackbarDuration.Short,
                                )
                                if (result == SnackbarResult.ActionPerformed) {
                                    withContext(Dispatchers.IO) {
                                        localStore.setTodayDoseTaken(dose, false)
                                    }
                                    reloadLocalData()
                                }
                            }
                        }
                    },
                    onShowUndoSnackbar = { medName, undo ->
                        scope.launch {
                            val result = snackbarHostState.showSnackbar(
                                message = "已记录服用 $medName",
                                actionLabel = "撤销",
                                duration = SnackbarDuration.Short,
                            )
                            if (result == SnackbarResult.ActionPerformed) {
                                undo()
                            }
                        }
                    },
                )

                MainTab.MEDS -> if (medications.isNotEmpty()) {
                    ImportedMedicationsScreen(
                        contentPadding = innerPadding,
                        medications = medications,
                    )
                } else {
                    PlaceholderPhaseScreen(
                        contentPadding = innerPadding,
                        title = "药品库 · Phase 3 接入",
                        subtitle = "若从旧版覆盖安装，系统会自动导入原有药品；新增与编辑抽屉将在 Phase 3 接入。",
                    )
                }

                MainTab.SORT -> PlaceholderPhaseScreen(
                    contentPadding = innerPadding,
                    title = "分药向导 · Phase 3 接入",
                    subtitle = "将接入分药核对流、分药后/服药后扣库存双模式与原生 TTS 语音播报。",
                )

                MainTab.INVENTORY -> if (medications.isNotEmpty()) {
                    ImportedInventoryScreen(
                        contentPadding = innerPadding,
                        medications = medications,
                    )
                } else {
                    PlaceholderPhaseScreen(
                        contentPadding = innerPadding,
                        title = "药箱库存 · Phase 3/4 接入",
                        subtitle = "将接入库存健康概览、CameraX 条码与效期扫描、以及 Kotlin 本地数药片视觉引擎。",
                    )
                }

                MainTab.PROFILE -> ProfileAndSettingsScreen(
                    contentPadding = innerPadding,
                    darkTheme = darkTheme,
                    onDarkThemeChange = { darkTheme = it },
                    dynamicColor = dynamicColor,
                    onDynamicColorChange = { dynamicColor = it },
                    careMode = careMode,
                    onCareModeChange = { careMode = it },
                    migrationState = migrationState,
                    onRetryLegacyMigration = {
                        scope.launch {
                            val res = migrator.runManualMigration()
                            reloadLocalData()
                            when (res) {
                                is LegacyMigrationState.Completed -> snackbarHostState.showSnackbar(
                                    "已导入旧版数据：${res.stats.summaryText()}",
                                )
                                is LegacyMigrationState.NoLegacyData -> snackbarHostState.showSnackbar(
                                    "未检测到旧版小药盒本地数据",
                                )
                                is LegacyMigrationState.Failed -> snackbarHostState.showSnackbar(
                                    res.message,
                                )
                                else -> Unit
                            }
                        }
                    },
                    updateState = updateState,
                    onCheckUpdate = {
                        showUpdateSheet = true
                        scope.launch {
                            updater.checkForUpdate(manual = true)
                        }
                    },
                    onOpenUpdateSheet = { showUpdateSheet = true },
                )
            }
        }

        if (showUpdateSheet) {
            NativeUpdateBottomSheet(
                state = updateState,
                onDismiss = { showUpdateSheet = false },
                onStartDownload = { release ->
                    scope.launch { updater.downloadAndVerify(release) }
                },
                onInstall = { _, apkFile ->
                    val launched = updater.launchSystemInstaller(apkFile)
                    if (!launched) {
                        Toast.makeText(context, "请先允许「安装未知应用」权限", Toast.LENGTH_LONG).show()
                    }
                },
                onSnooze = {
                    updater.snoozeUntilTomorrow()
                    showUpdateSheet = false
                },
                onSkip = { code ->
                    updater.skipVersion(code)
                    showUpdateSheet = false
                },
            )
        }
    }
}

@Composable
private fun TodayScreen(
    contentPadding: PaddingValues,
    migrationState: LegacyMigrationState,
    realDoses: List<NativeTodayDose>,
    onToggleRealDose: (NativeTodayDose, Boolean) -> Unit,
    onShowUndoSnackbar: (String, () -> Unit) -> Unit,
) {
    val extended = LocalMedboxExtendedColors.current
    val useRealData = realDoses.isNotEmpty()

    val slotOptions = if (useRealData) {
        val presentSlots = listOf("morning", "noon", "evening", "bedtime")
            .filter { key -> realDoses.any { it.slotKey == key } }
            .map { LegacyJsonParsers.slotLabel(it) }
        listOf("全部") + presentSlots
    } else {
        listOf("全部", "早间", "晚间")
    }
    var selectedSlotIndex by rememberSaveable { mutableIntStateOf(0) }
    val safeSelectedIndex = selectedSlotIndex.coerceIn(0, (slotOptions.size - 1).coerceAtLeast(0))

    val sampleDoses = remember {
        mutableStateListOf(
            SampleMedDose("1", "氨氯地平片 5mg", "1 片 · 饭后服", "早间", true),
            SampleMedDose("2", "复合维生素 B", "2 片 · 随餐服", "早间", false),
            SampleMedDose("3", "阿托伐他汀钙片 10mg", "1 片 · 睡前服", "晚间", false),
        )
    }

    val totalCount = if (useRealData) realDoses.size else sampleDoses.size
    val takenCount = if (useRealData) realDoses.count { it.taken } else sampleDoses.count { it.taken }
    val progress = if (totalCount == 0) 0f else takenCount.toFloat() / totalCount.toFloat()

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = contentPadding.calculateTopPadding() + 8.dp,
            bottom = contentPadding.calculateBottomPadding() + 24.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (migrationState is LegacyMigrationState.Migrating) {
            item {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = migrationState.stageText,
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        }

        item {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                shape = RoundedCornerShape(28.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(20.dp),
                ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(96.dp)) {
                        ExpressiveCircularWavyProgressIndicator(
                            progress = progress,
                            modifier = Modifier.size(96.dp),
                        )
                        Text(
                            text = "${(progress * 100).toInt()}%",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "今日已服 $takenCount / $totalCount 项",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = if (useRealData) {
                                "已同步本地用药计划 · v${BuildConfig.VERSION_NAME}"
                            } else {
                                "示例预览 · v${BuildConfig.VERSION_NAME}"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        item {
            ExpressiveConnectedButtonGroup(
                options = slotOptions,
                selectedIndex = safeSelectedIndex,
                onSelect = { selectedSlotIndex = it },
            )
        }

        if (useRealData) {
            val visible = realDoses.filter {
                safeSelectedIndex == 0 || it.slotLabel == slotOptions[safeSelectedIndex]
            }
            items(visible.size, key = { visible[it].id }) { idx ->
                val item = visible[idx]
                val slotTone = when (item.slotKey) {
                    "morning" -> extended.morning
                    "noon" -> extended.noon
                    "bedtime" -> extended.bedtime
                    else -> extended.evening
                }
                DoseCardRow(
                    slotLabel = item.slotLabel,
                    slotContainer = slotTone.container,
                    slotOnContainer = slotTone.onContainer,
                    name = item.name,
                    doseDesc = item.doseLabel,
                    taken = item.taken,
                    onMarkTaken = { onToggleRealDose(item, true) },
                )
            }
        } else {
            val visible = sampleDoses.filter {
                safeSelectedIndex == 0 || it.slot == slotOptions[safeSelectedIndex]
            }
            items(visible.size, key = { visible[it].id }) { idx ->
                val item = visible[idx]
                val slotTone = if (item.slot == "早间") extended.morning else extended.evening
                DoseCardRow(
                    slotLabel = item.slot,
                    slotContainer = slotTone.container,
                    slotOnContainer = slotTone.onContainer,
                    name = item.name,
                    doseDesc = item.dose,
                    taken = item.taken,
                    onMarkTaken = {
                        val realIdx = sampleDoses.indexOfFirst { it.id == item.id }
                        if (realIdx >= 0) {
                            sampleDoses[realIdx] = item.copy(taken = true)
                            onShowUndoSnackbar(item.name) {
                                val undoIdx = sampleDoses.indexOfFirst { it.id == item.id }
                                if (undoIdx >= 0) {
                                    sampleDoses[undoIdx] = sampleDoses[undoIdx].copy(taken = false)
                                }
                            }
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun DoseCardRow(
    slotLabel: String,
    slotContainer: androidx.compose.ui.graphics.Color,
    slotOnContainer: androidx.compose.ui.graphics.Color,
    name: String,
    doseDesc: String,
    taken: Boolean,
    onMarkTaken: () -> Unit,
) {
    val extended = LocalMedboxExtendedColors.current
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Surface(
                        color = slotContainer,
                        shape = CircleShape,
                    ) {
                        Text(
                            text = slotLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = slotOnContainer,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                        )
                    }
                    Text(
                        text = name,
                        style = MaterialTheme.typography.titleMedium,
                        textDecoration = if (taken) TextDecoration.LineThrough else null,
                        color = if (taken) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = doseDesc,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (taken) {
                Surface(
                    color = extended.ok.container,
                    shape = CircleShape,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            Icons.Rounded.Check,
                            contentDescription = null,
                            tint = extended.ok.onContainer,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = "已服",
                            style = MaterialTheme.typography.labelLarge,
                            color = extended.ok.onContainer,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            } else {
                ExpressiveButton(onClick = onMarkTaken) {
                    Text("已服", maxLines = 1, softWrap = false)
                }
            }
        }
    }
}

@Composable
private fun ImportedMedicationsScreen(
    contentPadding: PaddingValues,
    medications: List<NativeMedication>,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = contentPadding.calculateTopPadding() + 8.dp,
            bottom = contentPadding.calculateBottomPadding() + 88.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text(
                text = "已同步 ${medications.size} 种药品",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
            )
        }
        items(medications.size, key = { medications[it].id }) { idx ->
            val med = medications[idx]
            val slotSummary = med.slots.joinToString(" · ") { LegacyJsonParsers.slotLabel(it) }
                .ifBlank { "按需服用" }
            val detail = listOfNotNull(
                med.dosageText.takeIf { it.isNotBlank() },
                med.amountPerDose.takeIf { it.isNotBlank() }?.let { "每次 $it" },
                slotSummary,
            ).joinToString(" · ")

            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = med.name,
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.weight(1f),
                        )
                        if (med.remaining != null) {
                            val remText = if (med.remaining % 1.0 == 0.0) {
                                med.remaining.toInt().toString()
                            } else {
                                med.remaining.toString()
                            }
                            Surface(
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                shape = CircleShape,
                            ) {
                                Text(
                                    text = "余 $remText${med.inventoryUnit ?: ""}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    maxLines = 1,
                                    softWrap = false,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                                )
                            }
                        }
                    }
                    Text(
                        text = detail,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (!med.notes.isNullOrBlank()) {
                        Text(
                            text = med.notes,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ImportedInventoryScreen(
    contentPadding: PaddingValues,
    medications: List<NativeMedication>,
) {
    val withInventory = medications.filter { it.remaining != null }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = contentPadding.calculateTopPadding() + 8.dp,
            bottom = contentPadding.calculateBottomPadding() + 88.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text(
                text = "已记录库存 ${withInventory.size} / ${medications.size} 种药品",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
            )
        }
        val list = withInventory.ifEmpty { medications }
        items(list.size, key = { list[it].id }) { idx ->
            val med = list[idx]
            val isLow = med.remaining != null && med.lowThreshold != null && med.remaining <= med.lowThreshold
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(med.name, style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = med.expiryLocalDate?.let { "有效期至 $it" } ?: "未填写有效期",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    val badgeText = if (med.remaining != null) {
                        val remStr = if (med.remaining % 1.0 == 0.0) med.remaining.toInt().toString() else med.remaining.toString()
                        "$remStr ${med.inventoryUnit ?: ""}".trim()
                    } else {
                        "未设库存"
                    }
                    Surface(
                        color = if (isLow) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.primaryContainer,
                        shape = CircleShape,
                    ) {
                        Text(
                            text = badgeText,
                            style = MaterialTheme.typography.labelLarge,
                            color = if (isLow) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onPrimaryContainer,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ProfileAndSettingsScreen(
    contentPadding: PaddingValues,
    darkTheme: Boolean,
    onDarkThemeChange: (Boolean) -> Unit,
    dynamicColor: Boolean,
    onDynamicColorChange: (Boolean) -> Unit,
    careMode: Boolean,
    onCareModeChange: (Boolean) -> Unit,
    migrationState: LegacyMigrationState,
    onRetryLegacyMigration: () -> Unit,
    updateState: NativeUpdateState,
    onCheckUpdate: () -> Unit,
    onOpenUpdateSheet: () -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = contentPadding.calculateTopPadding() + 8.dp,
            bottom = contentPadding.calculateBottomPadding() + 24.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text(
                text = "外观与适老化（M3 Expressive）",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
            )
        }

        item {
            SettingsToggleRow(
                icon = Icons.Rounded.DarkMode,
                title = "深色模式",
                subtitle = "实色深炭表面色阶，夜间护眼零毛玻璃",
                checked = darkTheme,
                onCheckedChange = onDarkThemeChange,
                shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp, bottomStart = 6.dp, bottomEnd = 6.dp),
            )
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            item {
                SettingsToggleRow(
                    icon = Icons.Rounded.Palette,
                    title = "跟随系统壁纸取色（Material You）",
                    subtitle = "关闭时保持小药盒青绿主色 #236A55",
                    checked = dynamicColor,
                    onCheckedChange = onDynamicColorChange,
                    shape = RoundedCornerShape(6.dp),
                )
            }
        }

        item {
            SettingsToggleRow(
                icon = Icons.Rounded.FormatSize,
                title = "关怀大字模式",
                subtitle = "全站字阶放大 1.24 倍，热区抬高至 56dp",
                checked = careMode,
                onCheckedChange = onCareModeChange,
                shape = RoundedCornerShape(topStart = 6.dp, topEnd = 6.dp, bottomStart = 20.dp, bottomEnd = 20.dp),
            )
        }

        item {
            Spacer(Modifier.height(8.dp))
            Text(
                text = "旧版数据自动导入",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
            )
        }

        item {
            val isBusy = migrationState is LegacyMigrationState.Checking ||
                migrationState is LegacyMigrationState.Migrating
            val statusSubtitle = when (migrationState) {
                is LegacyMigrationState.Checking -> "正在检测旧版小药盒数据..."
                is LegacyMigrationState.Migrating -> migrationState.stageText
                is LegacyMigrationState.Completed -> {
                    val timeText = if (migrationState.importedAtMs > 0L) {
                        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
                            .format(Date(migrationState.importedAtMs))
                    } else {
                        ""
                    }
                    val suffix = if (timeText.isNotEmpty()) "（$timeText）" else ""
                    "已导入：${migrationState.stats.summaryText()}$suffix"
                }
                is LegacyMigrationState.NoLegacyData -> "未检测到旧版 WebView 本地数据（全新安装或已清空）"
                is LegacyMigrationState.Failed -> migrationState.message
                is LegacyMigrationState.Idle -> "覆盖安装后首次启动自动导入，原有旧版数据不会被删除"
            }

            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(
                            Icons.Rounded.History,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "旧版架构数据迁移（v1.4.x → 原生版）",
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Text(
                                text = statusSubtitle,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    if (isBusy) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }

                    FilledTonalButton(
                        onClick = onRetryLegacyMigration,
                        enabled = !isBusy,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(if (isBusy) "正在导入旧版数据..." else "重新扫描并导入旧版数据")
                    }
                }
            }
        }

        item {
            Spacer(Modifier.height(8.dp))
            Text(
                text = "纯安卓应用更新（2 线程断点续传）",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
            )
        }

        item {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(
                            Icons.Rounded.SystemUpdate,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "当前版本 v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Text(
                                text = when (updateState) {
                                    is NativeUpdateState.Available -> "发现新版本 v${updateState.release.version}"
                                    is NativeUpdateState.ReadyToInstall -> "v${updateState.release.version} 已校验完毕，点击安装"
                                    is NativeUpdateState.UpToDate -> "已是最新正式版本"
                                    is NativeUpdateState.Checking -> "正在检查更新..."
                                    is NativeUpdateState.Error -> updateState.message
                                    else -> "纯安卓 APK 云更新 · 已停用 Web 增量包"
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    ExpressiveButton(
                        onClick = {
                            if (updateState is NativeUpdateState.Available ||
                                updateState is NativeUpdateState.ReadyToInstall
                            ) {
                                onOpenUpdateSheet()
                            } else {
                                onCheckUpdate()
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = when (updateState) {
                                is NativeUpdateState.Available -> "查看新版 v${updateState.release.version}"
                                is NativeUpdateState.ReadyToInstall -> "立即安装新版"
                                else -> "检查更新"
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsToggleRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    shape: RoundedCornerShape,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = shape,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(checked = checked, onCheckedChange = onCheckedChange)
        }
    }
}

@Composable
private fun PlaceholderPhaseScreen(
    contentPadding: PaddingValues,
    title: String,
    subtitle: String,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding)
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = RoundedCornerShape(28.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(title, style = MaterialTheme.typography.titleLarge)
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
