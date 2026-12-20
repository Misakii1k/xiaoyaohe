package com.medbox.app.nativeapp

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.ViewModule
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.medbox.app.nativeapp.data.preferences.InventoryDeductionMode
import com.medbox.app.nativeapp.data.preferences.NativeUserPreferences
import com.medbox.app.nativeapp.data.preferences.ThemePreference
import com.medbox.app.nativeapp.domain.schedule.MedicationScheduleEngine
import com.medbox.app.nativeapp.migration.LegacyMigrationState
import com.medbox.app.nativeapp.ui.components.MedboxButton
import com.medbox.app.nativeapp.ui.components.MedboxButtonVariant
import com.medbox.app.nativeapp.ui.components.MedboxEmptyState
import com.medbox.app.nativeapp.ui.components.MedboxIconButton
import com.medbox.app.nativeapp.ui.components.MedboxScaffold
import com.medbox.app.nativeapp.ui.components.MedboxSegmentOption
import com.medbox.app.nativeapp.ui.components.MedboxSegmentedControl
import com.medbox.app.nativeapp.ui.components.MedboxSnackbarVisuals
import com.medbox.app.nativeapp.ui.components.MedboxStatusBadge
import com.medbox.app.nativeapp.ui.components.MedboxStatusTone
import com.medbox.app.nativeapp.ui.medications.MedEditScreen
import com.medbox.app.nativeapp.ui.medications.MedEditViewModel
import com.medbox.app.nativeapp.ui.medications.MedicationsScreen
import com.medbox.app.nativeapp.ui.medications.MedicationsViewModel
import com.medbox.app.nativeapp.ui.migration.MigrationStatusScreen
import com.medbox.app.nativeapp.ui.navigation.PrimaryDestination
import com.medbox.app.nativeapp.ui.navigation.SecondaryRoutes
import com.medbox.app.nativeapp.ui.theme.MedboxElevation
import com.medbox.app.nativeapp.ui.theme.MedboxShapes
import com.medbox.app.nativeapp.ui.theme.MedboxSpacing
import com.medbox.app.nativeapp.ui.today.TodayScreen
import com.medbox.app.nativeapp.ui.today.TodayViewModel
import kotlinx.coroutines.launch
import java.time.ZoneId

@Composable
fun MedboxApp(
    container: NativeAppContainer,
    modifier: Modifier = Modifier,
    startDestination: String = PrimaryDestination.Today.route,
    navController: NavHostController = rememberNavController()
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val primaryRoutes = remember { PrimaryDestination.entries.map { it.route }.toSet() }
    val isPrimaryRoute = currentRoute == null || currentRoute in primaryRoutes

    fun navigatePrimary(destination: PrimaryDestination) {
        navController.navigate(destination.route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    // System back on non-Today primary tabs returns cleanly to Today tab (parity with src/app/navigation.ts)
    BackHandler(enabled = isPrimaryRoute && currentRoute != null && currentRoute != PrimaryDestination.Today.route) {
        navigatePrimary(PrimaryDestination.Today)
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val useNavigationRail = maxWidth >= 768.dp && maxHeight >= 520.dp

        if (useNavigationRail) {
            Row(modifier = Modifier.fillMaxSize()) {
                if (isPrimaryRoute) {
                    MedboxNavigationRail(
                        currentRoute = currentRoute ?: PrimaryDestination.Today.route,
                        onSelect = ::navigatePrimary
                    )
                    VerticalDivider(
                        thickness = MedboxElevation.BorderWidth,
                        color = MaterialTheme.colorScheme.outlineVariant
                    )
                }
                MedboxScaffold(
                    snackbarHostState = snackbarHostState,
                    contentWindowInsets = WindowInsets.statusBars
                        .union(WindowInsets.navigationBars)
                        .union(WindowInsets.displayCutout),
                    modifier = Modifier.weight(1f)
                ) { innerPadding ->
                    MedboxNavHost(
                        container = container,
                        navController = navController,
                        snackbarHostState = snackbarHostState,
                        startDestination = startDestination,
                        onShowUndoDelete = { medId, medName ->
                            scope.launch {
                                val res = snackbarHostState.showSnackbar(
                                    MedboxSnackbarVisuals(
                                        message = "已移出 $medName",
                                        actionLabel = "撤销"
                                    )
                                )
                                if (res == SnackbarResult.ActionPerformed) {
                                    val now = System.currentTimeMillis()
                                    val today = MedicationScheduleEngine.toLocalDate(now, ZoneId.systemDefault())
                                    container.medicationRepository.restoreMedication(medId, today, now)
                                    runCatching { container.alarmScheduler.reconcileFromDatabase(now) }
                                    snackbarHostState.showSnackbar(
                                        MedboxSnackbarVisuals(message = "已恢复 $medName")
                                    )
                                }
                            }
                        },
                        onShowSavedMessage = { msg ->
                            scope.launch {
                                snackbarHostState.showSnackbar(MedboxSnackbarVisuals(message = msg))
                            }
                        },
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                    )
                }
            }
        } else {
            MedboxScaffold(
                snackbarHostState = snackbarHostState,
                bottomBar = {
                    if (isPrimaryRoute) {
                        MedboxBottomNavigationBar(
                            currentRoute = currentRoute ?: PrimaryDestination.Today.route,
                            onSelect = ::navigatePrimary
                        )
                    }
                }
            ) { innerPadding ->
                MedboxNavHost(
                    container = container,
                    navController = navController,
                    snackbarHostState = snackbarHostState,
                    startDestination = startDestination,
                    onShowUndoDelete = { medId, medName ->
                        scope.launch {
                            val res = snackbarHostState.showSnackbar(
                                MedboxSnackbarVisuals(
                                    message = "已移出 $medName",
                                    actionLabel = "撤销"
                                )
                            )
                            if (res == SnackbarResult.ActionPerformed) {
                                val now = System.currentTimeMillis()
                                val today = MedicationScheduleEngine.toLocalDate(now, ZoneId.systemDefault())
                                container.medicationRepository.restoreMedication(medId, today, now)
                                runCatching { container.alarmScheduler.reconcileFromDatabase(now) }
                                snackbarHostState.showSnackbar(
                                    MedboxSnackbarVisuals(message = "已恢复 $medName")
                                )
                            }
                        }
                    },
                    onShowSavedMessage = { msg ->
                        scope.launch {
                            snackbarHostState.showSnackbar(MedboxSnackbarVisuals(message = msg))
                        }
                    },
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                )
            }
        }
    }
}

@Composable
private fun MedboxNavHost(
    container: NativeAppContainer,
    navController: NavHostController,
    snackbarHostState: SnackbarHostState,
    startDestination: String,
    onShowUndoDelete: (medId: String, medName: String) -> Unit,
    onShowSavedMessage: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    NavHost(
        navController = navController,
        startDestination = startDestination,
        modifier = modifier
    ) {
        composable(PrimaryDestination.Today.route) {
            val todayVm: TodayViewModel = viewModel(factory = TodayViewModel.factory(container))
            TodayScreen(
                viewModel = todayVm,
                snackbarHostState = snackbarHostState,
                onAddMedication = { navController.navigate(SecondaryRoutes.MED_CREATE) },
                onOpenHistory = { navController.navigate(SecondaryRoutes.HISTORY) },
                onOpenAssistant = { navController.navigate(SecondaryRoutes.ASSISTANT) }
            )
        }

        composable(PrimaryDestination.Medications.route) {
            val medsVm: MedicationsViewModel = viewModel(factory = MedicationsViewModel.factory(container))
            MedicationsScreen(
                viewModel = medsVm,
                snackbarHostState = snackbarHostState,
                onAddMedication = { navController.navigate(SecondaryRoutes.MED_CREATE) },
                onEditMedication = { medId -> navController.navigate(SecondaryRoutes.medEdit(medId)) },
                onOpenAssistant = { navController.navigate(SecondaryRoutes.ASSISTANT) }
            )
        }

        composable(PrimaryDestination.Sorting.route) {
            StagePendingHubScreen(
                title = "分药向导",
                subtitle = "实时连接本机药箱数据",
                icon = Icons.Rounded.ViewModule,
                container = container,
                primaryActionLabel = "添加或编辑药品",
                onPrimaryAction = { navController.navigate(SecondaryRoutes.MED_CREATE) },
                testTag = "sorting_hub_screen"
            )
        }

        composable(PrimaryDestination.Inventory.route) {
            StagePendingHubScreen(
                title = "库存管理",
                subtitle = "实时连接本机药箱数据",
                icon = Icons.Rounded.Inventory2,
                container = container,
                primaryActionLabel = "前往药品库查看余量",
                onPrimaryAction = { navController.navigate(PrimaryDestination.Medications.route) },
                testTag = "inventory_hub_screen"
            )
        }

        composable(PrimaryDestination.Settings.route) {
            SettingsQuickHubScreen(
                container = container,
                onOpenMigration = { navController.navigate(SecondaryRoutes.MIGRATION) },
                onOpenHistory = { navController.navigate(SecondaryRoutes.HISTORY) }
            )
        }

        composable(SecondaryRoutes.MED_CREATE) {
            val editVm: MedEditViewModel = viewModel(factory = MedEditViewModel.factory(container, null))
            MedEditScreen(
                viewModel = editVm,
                onBack = { navController.popBackStack() },
                onSaved = { _, _, name ->
                    navController.popBackStack()
                    onShowSavedMessage("已添加 $name")
                },
                onDeleted = { medId, name ->
                    navController.popBackStack()
                    onShowUndoDelete(medId, name)
                }
            )
        }

        composable(
            route = SecondaryRoutes.MED_EDIT_PATTERN,
            arguments = listOf(navArgument("medId") { type = NavType.StringType })
        ) { entry ->
            val medId = entry.arguments?.getString("medId")
            val editVm: MedEditViewModel = viewModel(
                key = "med_edit_$medId",
                factory = MedEditViewModel.factory(container, medId)
            )
            MedEditScreen(
                viewModel = editVm,
                onBack = { navController.popBackStack() },
                onSaved = { _, _, name ->
                    navController.popBackStack()
                    onShowSavedMessage("已保存 $name")
                },
                onDeleted = { deletedId, name ->
                    navController.popBackStack()
                    onShowUndoDelete(deletedId, name)
                }
            )
        }

        composable(SecondaryRoutes.HISTORY) {
            SecondaryBackStubScreen(
                title = "用药历史",
                description = "完整本地日期日历、补卡与记录修正将在下一阶段接入本页，现有打卡数据已安全保存在本机 Room 数据库中。",
                icon = Icons.Rounded.CalendarMonth,
                onBack = { navController.popBackStack() }
            )
        }

        composable(SecondaryRoutes.ASSISTANT) {
            SecondaryBackStubScreen(
                title = "AI 助手",
                description = "原生对话流式引擎、31 项工具与原位打卡卡片将在阶段 8 完整接入本页。",
                icon = Icons.Rounded.AutoAwesome,
                onBack = { navController.popBackStack() }
            )
        }

        composable(SecondaryRoutes.MIGRATION) {
            val scope = rememberCoroutineScope()
            val migrator = remember(container) { container.createLegacyMigrator() }
            val migrationState by migrator.state.collectAsStateWithLifecycle()
            MigrationStatusScreen(
                state = migrationState,
                onStartOrRetry = {
                    scope.launch {
                        runCatching { migrator.migrateIfNeeded(forceReRun = true) }
                    }
                },
                onContinue = { navController.popBackStack() }
            )
        }
    }
}

@Composable
private fun MedboxBottomNavigationBar(
    currentRoute: String,
    onSelect: (PrimaryDestination) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        HorizontalDivider(
            thickness = MedboxElevation.BorderWidth,
            color = MaterialTheme.colorScheme.outlineVariant
        )
        NavigationBar(
            containerColor = MaterialTheme.colorScheme.surface,
            tonalElevation = MedboxElevation.None,
            modifier = Modifier.testTag("medbox_bottom_nav")
        ) {
            PrimaryDestination.entries.forEach { dest ->
                val selected = currentRoute == dest.route
                NavigationBarItem(
                    selected = selected,
                    onClick = { onSelect(dest) },
                    icon = { Icon(dest.icon, contentDescription = dest.contentDescription) },
                    label = { Text(text = dest.label, maxLines = 1, softWrap = false) },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        selectedTextColor = MaterialTheme.colorScheme.primary,
                        indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                    ),
                    modifier = Modifier.testTag("nav_tab_${dest.route}")
                )
            }
        }
    }
}

@Composable
private fun MedboxNavigationRail(
    currentRoute: String,
    onSelect: (PrimaryDestination) -> Unit
) {
    NavigationRail(
        containerColor = MaterialTheme.colorScheme.surface,
        modifier = Modifier
            .fillMaxHeight()
            .windowInsetsPadding(WindowInsets.statusBars.union(WindowInsets.navigationBars))
            .testTag("medbox_nav_rail")
    ) {
        Spacer(modifier = Modifier.height(MedboxSpacing.Space4))
        PrimaryDestination.entries.forEach { dest ->
            val selected = currentRoute == dest.route
            NavigationRailItem(
                selected = selected,
                onClick = { onSelect(dest) },
                icon = { Icon(dest.icon, contentDescription = dest.contentDescription) },
                label = { Text(text = dest.label, maxLines = 1, softWrap = false) },
                colors = NavigationRailItemDefaults.colors(
                    selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    selectedTextColor = MaterialTheme.colorScheme.primary,
                    indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                ),
                modifier = Modifier.testTag("nav_rail_${dest.route}")
            )
        }
    }
}

@Composable
private fun StagePendingHubScreen(
    title: String,
    subtitle: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    container: NativeAppContainer,
    primaryActionLabel: String,
    onPrimaryAction: () -> Unit,
    testTag: String
) {
    val meds by container.medicationRepository.observeActiveMedications()
        .collectAsStateWithLifecycle(initialValue = emptyList())
    LazyColumn(
        contentPadding = PaddingValues(MedboxSpacing.Space4),
        verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space4),
        modifier = Modifier
            .fillMaxSize()
            .testTag(testTag)
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space1)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.headlineLarge,
                    modifier = Modifier.semantics { heading() }
                )
                Text(
                    text = "$subtitle · 当前在库 ${meds.size} 款真实药品",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        item {
            MedboxEmptyState(
                title = if (meds.isEmpty()) "药箱暂无药品" else "已连接 ${meds.size} 款本机药品",
                description = if (meds.isEmpty()) {
                    "请先在药品库添加真实药品，系统不会生成样例药品。"
                } else {
                    "完整交互面板将在下一阶段（阶段 6）接入，所有药品、库存与分药草稿已就绪。"
                },
                icon = icon,
                primaryActionLabel = primaryActionLabel,
                onPrimaryAction = onPrimaryAction
            )
        }
    }
}

@Composable
private fun SettingsQuickHubScreen(
    container: NativeAppContainer,
    onOpenMigration: () -> Unit,
    onOpenHistory: () -> Unit
) {
    val prefs by container.preferencesStore.preferencesFlow
        .collectAsStateWithLifecycle(initialValue = NativeUserPreferences())
    val scope = rememberCoroutineScope()

    LazyColumn(
        contentPadding = PaddingValues(MedboxSpacing.Space4),
        verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space4),
        modifier = Modifier
            .fillMaxSize()
            .testTag("settings_hub_screen")
    ) {
        item {
            Text(
                text = "我的与设置",
                style = MaterialTheme.typography.headlineLarge,
                modifier = Modifier.semantics { heading() }
            )
        }
        item {
            Surface(
                shape = MedboxShapes.large,
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(MedboxElevation.BorderWidth, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space3),
                    modifier = Modifier.padding(MedboxSpacing.Space4)
                ) {
                    Text(text = "外观与适老无障碍", style = MaterialTheme.typography.titleMedium)
                    MedboxSegmentedControl(
                        options = listOf(
                            MedboxSegmentOption(ThemePreference.System, "跟随系统"),
                            MedboxSegmentOption(ThemePreference.Light, "浅色"),
                            MedboxSegmentOption(ThemePreference.Dark, "深色")
                        ),
                        selectedValue = prefs.themePreference,
                        onSelect = { pref -> scope.launch { container.preferencesStore.setThemePreference(pref) } },
                        itemTagPrefix = "settings_theme_seg"
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(text = "关怀大字模式", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                text = "放大字号与按钮热区至 52dp",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = prefs.careModeEnabled,
                            onCheckedChange = { enabled ->
                                scope.launch { container.preferencesStore.setCareModeEnabled(enabled) }
                            },
                            modifier = Modifier.testTag("settings_care_mode_switch")
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(text = "跟随壁纸动态取色（Android 12+）", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                text = "保持用药状态语义色独立不变",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = prefs.dynamicColorEnabled,
                            onCheckedChange = { enabled ->
                                scope.launch { container.preferencesStore.setDynamicColorEnabled(enabled) }
                            },
                            modifier = Modifier.testTag("settings_dynamic_color_switch")
                        )
                    }
                }
            }
        }
        item {
            Surface(
                shape = MedboxShapes.large,
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(MedboxElevation.BorderWidth, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space3),
                    modifier = Modifier.padding(MedboxSpacing.Space4)
                ) {
                    Text(text = "库存扣减时机", style = MaterialTheme.typography.titleMedium)
                    MedboxSegmentedControl(
                        options = listOf(
                            MedboxSegmentOption(InventoryDeductionMode.Sort, "分药后扣"),
                            MedboxSegmentOption(InventoryDeductionMode.Intake, "服药后扣")
                        ),
                        selectedValue = prefs.inventoryDeductionMode,
                        onSelect = { mode ->
                            scope.launch { container.preferencesStore.setInventoryDeductionMode(mode) }
                        },
                        itemTagPrefix = "settings_deduction_seg"
                    )
                }
            }
        }
        item {
            Surface(
                shape = MedboxShapes.large,
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(MedboxElevation.BorderWidth, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space3),
                    modifier = Modifier.padding(MedboxSpacing.Space4)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(text = "旧版数据迁移", style = MaterialTheme.typography.titleMedium)
                        MedboxStatusBadge(
                            label = if (prefs.legacyMigrationCompleted) "已迁移" else "待检查",
                            tone = if (prefs.legacyMigrationCompleted) MedboxStatusTone.Ok else MedboxStatusTone.Info
                        )
                    }
                    MedboxButton(
                        text = "检查并导入旧版药箱数据",
                        onClick = onOpenMigration,
                        variant = MedboxButtonVariant.Tonal,
                        leadingIcon = Icons.Rounded.Sync,
                        modifier = Modifier.fillMaxWidth()
                    )
                    MedboxButton(
                        text = "查看用药历史",
                        onClick = onOpenHistory,
                        variant = MedboxButtonVariant.Outlined,
                        leadingIcon = Icons.Rounded.CalendarMonth,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    }
}

@Composable
private fun SecondaryBackStubScreen(
    title: String,
    description: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onBack: () -> Unit
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space4),
        modifier = Modifier
            .fillMaxSize()
            .padding(MedboxSpacing.Space4)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            MedboxIconButton(
                icon = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescriptionText = "返回",
                onClick = onBack
            )
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics { heading() }
            )
        }
        Box(modifier = Modifier.fillMaxWidth()) {
            MedboxEmptyState(
                title = title,
                description = description,
                icon = icon,
                primaryActionLabel = "返回上一页",
                onPrimaryAction = onBack
            )
        }
    }
}
