package com.medbox.app.nativeapp

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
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
import androidx.compose.material.icons.rounded.Sync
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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.graphics.graphicsLayer
import com.medbox.app.nativeapp.ui.theme.medboxSpatial
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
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
import com.medbox.app.nativeapp.ui.assistant.AssistantScreen
import com.medbox.app.nativeapp.ui.assistant.AssistantViewModel
import com.medbox.app.nativeapp.ui.history.HistoryScreen
import com.medbox.app.nativeapp.ui.history.HistoryViewModel
import com.medbox.app.nativeapp.ui.inventory.InventoryScreen
import com.medbox.app.nativeapp.ui.inventory.InventoryViewModel
import com.medbox.app.nativeapp.ui.medications.MedEditScreen
import com.medbox.app.nativeapp.ui.medications.MedEditViewModel
import com.medbox.app.nativeapp.ui.medications.MedicationsScreen
import com.medbox.app.nativeapp.ui.medications.MedicationsViewModel
import com.medbox.app.nativeapp.ui.migration.MigrationStatusScreen
import com.medbox.app.nativeapp.ui.navigation.LocalMedboxSharedTransition
import com.medbox.app.nativeapp.ui.navigation.MedboxSharedTransition
import com.medbox.app.nativeapp.ui.navigation.PrimaryDestination
import com.medbox.app.nativeapp.ui.navigation.SecondaryRoutes
import com.medbox.app.nativeapp.ui.settings.SettingsAboutSubpage
import com.medbox.app.nativeapp.ui.settings.SettingsAiSubpage
import com.medbox.app.nativeapp.ui.settings.SettingsAppearanceSubpage
import com.medbox.app.nativeapp.ui.settings.SettingsCloudSubpage
import com.medbox.app.nativeapp.ui.settings.SettingsHomeScreen
import com.medbox.app.nativeapp.ui.settings.SettingsKeepAliveSubpage
import com.medbox.app.nativeapp.ui.settings.SettingsLanSubpage
import com.medbox.app.nativeapp.ui.settings.SettingsRemindersSubpage
import com.medbox.app.nativeapp.ui.settings.SettingsStorageSubpage
import com.medbox.app.nativeapp.ui.settings.SettingsUpdateSubpage
import com.medbox.app.nativeapp.ui.settings.SettingsViewModel
import com.medbox.app.nativeapp.ui.sorting.SortingScreen
import com.medbox.app.nativeapp.ui.sorting.SortingViewModel
import com.medbox.app.nativeapp.ui.theme.MedboxElevation
import com.medbox.app.nativeapp.ui.theme.MedboxShapes
import com.medbox.app.nativeapp.ui.theme.MedboxSpacing
import com.medbox.app.nativeapp.ui.theme.MedboxThemeTokens
import com.medbox.app.nativeapp.ui.theme.MedboxMotion
import com.medbox.app.nativeapp.ui.theme.medboxContainerEnter
import com.medbox.app.nativeapp.ui.theme.medboxContainerExit
import com.medbox.app.nativeapp.ui.theme.medboxFadeThroughEnter
import com.medbox.app.nativeapp.ui.theme.medboxFadeThroughExit
import com.medbox.app.nativeapp.ui.theme.medboxSharedAxisXEnter
import com.medbox.app.nativeapp.ui.theme.medboxSharedAxisXExit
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
    val reducedMotion = MedboxThemeTokens.reducedMotion
    val primaryOrder = remember { PrimaryDestination.entries.map { it.route } }
    val axisOffsetPx = with(LocalDensity.current) { MedboxMotion.SharedAxisOffsetDp.dp.roundToPx() }
    val containerRoutes = remember { setOf(SecondaryRoutes.MED_EDIT_PATTERN) }
    val pageSlide = tween<androidx.compose.ui.unit.IntOffset>(320, easing = FastOutSlowInEasing)
    fun isSettingsPage(route: String?) = route?.startsWith("settings/") == true || route == SecondaryRoutes.HISTORY
    SharedTransitionLayout(modifier = modifier) {
        val sharedScope = this
        NavHost(
            navController = navController,
            startDestination = startDestination,
            // Settings pages slide over a slower moving parent. Pop mirrors the same distance.
            enterTransition = {
                val from = primaryOrder.indexOf(initialState.destination.route)
                val to = primaryOrder.indexOf(targetState.destination.route)
                when {
                    reducedMotion -> EnterTransition.None
                    isSettingsPage(targetState.destination.route) -> slideIntoContainer(
                        androidx.compose.animation.AnimatedContentTransitionScope.SlideDirection.Left, pageSlide
                    )
                    from >= 0 && to >= 0 -> medboxSharedAxisXEnter(to > from, axisOffsetPx)
                    targetState.destination.route in containerRoutes -> medboxContainerEnter()
                    else -> medboxFadeThroughEnter()
                }
            },
            exitTransition = {
                val from = primaryOrder.indexOf(initialState.destination.route)
                val to = primaryOrder.indexOf(targetState.destination.route)
                when {
                    reducedMotion -> ExitTransition.None
                    isSettingsPage(targetState.destination.route) -> slideOutOfContainer(
                        androidx.compose.animation.AnimatedContentTransitionScope.SlideDirection.Left, pageSlide
                    ) { it / 4 }
                    from >= 0 && to >= 0 -> medboxSharedAxisXExit(to > from, axisOffsetPx)
                    targetState.destination.route in containerRoutes -> medboxContainerExit()
                    else -> medboxFadeThroughExit()
                }
            },
            popEnterTransition = {
                when {
                    reducedMotion -> EnterTransition.None
                    isSettingsPage(initialState.destination.route) -> slideIntoContainer(
                        androidx.compose.animation.AnimatedContentTransitionScope.SlideDirection.Right, pageSlide
                    ) { it / 4 }
                    initialState.destination.route in containerRoutes -> medboxContainerEnter()
                    else -> medboxFadeThroughEnter()
                }
            },
            popExitTransition = {
                when {
                    reducedMotion -> ExitTransition.None
                    isSettingsPage(initialState.destination.route) -> slideOutOfContainer(
                        androidx.compose.animation.AnimatedContentTransitionScope.SlideDirection.Right, pageSlide
                    )
                    initialState.destination.route in containerRoutes -> medboxContainerExit()
                    else -> medboxFadeThroughExit()
                }
            }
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
                    MedboxSharedDestination(sharedScope, this) {
                        val medsVm: MedicationsViewModel = viewModel(factory = MedicationsViewModel.factory(container))
                        MedicationsScreen(
                            viewModel = medsVm,
                            snackbarHostState = snackbarHostState,
                            onAddMedication = { navController.navigate(SecondaryRoutes.MED_CREATE) },
                            onEditMedication = { medId -> navController.navigate(SecondaryRoutes.medEdit(medId)) },
                            onOpenAssistant = { navController.navigate(SecondaryRoutes.ASSISTANT) }
                        )
                    }
                }

                composable(PrimaryDestination.Sorting.route) {
                    val sortingVm: SortingViewModel = viewModel(factory = SortingViewModel.factory(container))
                    SortingScreen(
                        viewModel = sortingVm,
                        snackbarHostState = snackbarHostState,
                        onAddMedication = { navController.navigate(SecondaryRoutes.MED_CREATE) },
                        onEditMedication = { medId -> navController.navigate(SecondaryRoutes.medEdit(medId)) },
                        onOpenAssistant = { navController.navigate(SecondaryRoutes.ASSISTANT) }
                    )
                }

                composable(PrimaryDestination.Inventory.route) {
                    val inventoryVm: InventoryViewModel = viewModel(factory = InventoryViewModel.factory(container))
                    InventoryScreen(
                        viewModel = inventoryVm,
                        snackbarHostState = snackbarHostState,
                        onAddMedication = { navController.navigate(SecondaryRoutes.MED_CREATE) },
                        onOpenAssistant = { navController.navigate(SecondaryRoutes.ASSISTANT) }
                    )
                }

                composable(PrimaryDestination.Settings.route) {
                    MedboxSharedDestination(sharedScope, this) {
                        val settingsVm: SettingsViewModel = viewModel(
                            factory = SettingsViewModel.factory(
                                container = container,
                                securityService = container.securityAndStorageService,
                                isBatteryWhitelisted = container::isIgnoringBatteryOptimizations
                            )
                        )
                        SettingsHomeScreen(
                            viewModel = settingsVm,
                            snackbarHostState = snackbarHostState,
                            onNavigateRoute = { route -> navController.navigate(route) }
                        )
                    }
                }

                composable(SecondaryRoutes.SETTINGS_REMINDERS) {
                    MedboxSharedDestination(sharedScope, this) {
                    val settingsVm: SettingsViewModel = viewModel(
                        factory = SettingsViewModel.factory(container, container.securityAndStorageService, container::isIgnoringBatteryOptimizations)
                    )
                    SettingsRemindersSubpage(viewModel = settingsVm, onBack = { navController.popBackStack() })
                    }
                }

                composable(SecondaryRoutes.SETTINGS_APPEARANCE) {
                    MedboxSharedDestination(sharedScope, this) {
                    val settingsVm: SettingsViewModel = viewModel(
                        factory = SettingsViewModel.factory(container, container.securityAndStorageService, container::isIgnoringBatteryOptimizations)
                    )
                    SettingsAppearanceSubpage(viewModel = settingsVm, onBack = { navController.popBackStack() })
                    }
                }

                composable(SecondaryRoutes.SETTINGS_KEEP_ALIVE) {
                    MedboxSharedDestination(sharedScope, this) {
                    val settingsVm: SettingsViewModel = viewModel(
                        factory = SettingsViewModel.factory(container, container.securityAndStorageService, container::isIgnoringBatteryOptimizations)
                    )
                    SettingsKeepAliveSubpage(viewModel = settingsVm, onBack = { navController.popBackStack() })
                    }
                }

                composable(SecondaryRoutes.SETTINGS_AI) {
                    MedboxSharedDestination(sharedScope, this) {
                    val settingsVm: SettingsViewModel = viewModel(
                        factory = SettingsViewModel.factory(container, container.securityAndStorageService, container::isIgnoringBatteryOptimizations)
                    )
                    SettingsAiSubpage(viewModel = settingsVm, onBack = { navController.popBackStack() })
                    }
                }

                composable(SecondaryRoutes.SETTINGS_STORAGE) {
                    MedboxSharedDestination(sharedScope, this) {
                    val settingsVm: SettingsViewModel = viewModel(
                        factory = SettingsViewModel.factory(container, container.securityAndStorageService, container::isIgnoringBatteryOptimizations)
                    )
                    SettingsStorageSubpage(
                        viewModel = settingsVm,
                        snackbarHostState = snackbarHostState,
                        onOpenMigration = { navController.navigate(SecondaryRoutes.MIGRATION) },
                        onBack = { navController.popBackStack() }
                    )
                    }
                }

                composable(SecondaryRoutes.SETTINGS_SYNC) {
                    MedboxSharedDestination(sharedScope, this) {
                    val settingsVm: SettingsViewModel = viewModel(
                        factory = SettingsViewModel.factory(container, container.securityAndStorageService, container::isIgnoringBatteryOptimizations)
                    )
                    SettingsLanSubpage(
                        viewModel = settingsVm,
                        snackbarHostState = snackbarHostState,
                        onBack = { navController.popBackStack() }
                    )
                    }
                }

                composable(SecondaryRoutes.SETTINGS_CLOUD) {
                    MedboxSharedDestination(sharedScope, this) {
                    val settingsVm: SettingsViewModel = viewModel(
                        factory = SettingsViewModel.factory(container, container.securityAndStorageService, container::isIgnoringBatteryOptimizations)
                    )
                    SettingsCloudSubpage(
                        viewModel = settingsVm,
                        snackbarHostState = snackbarHostState,
                        onBack = { navController.popBackStack() }
                    )
                    }
                }

                composable(SecondaryRoutes.SETTINGS_UPDATE) {
                    MedboxSharedDestination(sharedScope, this) {
                    val settingsVm: SettingsViewModel = viewModel(
                        factory = SettingsViewModel.factory(container, container.securityAndStorageService, container::isIgnoringBatteryOptimizations)
                    )
                    SettingsUpdateSubpage(
                        viewModel = settingsVm,
                        snackbarHostState = snackbarHostState,
                        onBack = { navController.popBackStack() }
                    )
                    }
                }

                composable(SecondaryRoutes.SETTINGS_ABOUT) {
                    MedboxSharedDestination(sharedScope, this) {
                    val settingsVm: SettingsViewModel = viewModel(
                        factory = SettingsViewModel.factory(container, container.securityAndStorageService, container::isIgnoringBatteryOptimizations)
                    )
                    SettingsAboutSubpage(
                        viewModel = settingsVm,
                        snackbarHostState = snackbarHostState,
                        onBack = { navController.popBackStack() }
                    )
                    }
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
                    MedboxSharedDestination(sharedScope, this) {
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
                            },
                            sharedMedId = medId
                        )
                    }
                }

                composable(SecondaryRoutes.HISTORY) {
                    val historyVm: HistoryViewModel = viewModel(factory = HistoryViewModel.factory(container))
                    HistoryScreen(
                        viewModel = historyVm,
                        snackbarHostState = snackbarHostState,
                        onBack = { navController.popBackStack() }
                    )
                }

                composable(SecondaryRoutes.ASSISTANT) {
                    val assistantVm: AssistantViewModel = viewModel(factory = AssistantViewModel.factory(container))
                    AssistantScreen(
                        viewModel = assistantVm,
                        snackbarHostState = snackbarHostState,
                        onBack = { navController.popBackStack() },
                        onOpenAiSettings = { navController.navigate(SecondaryRoutes.SETTINGS_AI) },
                        onNavigateRoute = { route -> navController.navigate(route) }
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
}

@Composable
private fun MedboxSharedDestination(
    sharedScope: SharedTransitionScope,
    visibility: AnimatedVisibilityScope,
    content: @Composable () -> Unit
) {
    val shared = remember(sharedScope, visibility) { MedboxSharedTransition(sharedScope, visibility) }
    CompositionLocalProvider(LocalMedboxSharedTransition provides shared) { content() }
}

@Composable
private fun MedboxBottomNavigationBar(
    currentRoute: String,
    onSelect: (PrimaryDestination) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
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
                    icon = { DestinationIcon(dest, selected) },
                    label = { Text(dest.label, fontWeight = if (selected) androidx.compose.ui.text.font.FontWeight.Bold else null) },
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
                icon = { DestinationIcon(dest, selected) },
                label = { Text(dest.label, fontWeight = if (selected) androidx.compose.ui.text.font.FontWeight.Bold else null) },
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
private fun DestinationIcon(dest: PrimaryDestination, selected: Boolean) {
    val scale by animateFloatAsState(
        if (selected) 1.04f else 0.94f, medboxSpatial(), label = "navigationIcon"
    )
    Icon(dest.icon, contentDescription = dest.contentDescription, modifier = Modifier.size(if (MedboxThemeTokens.careMode) 24.dp else 21.dp).graphicsLayer {
        scaleX = scale
        scaleY = scale
    })
}
