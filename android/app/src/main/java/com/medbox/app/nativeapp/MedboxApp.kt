package com.medbox.app.nativeapp

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import com.medbox.app.nativeapp.ui.theme.MedboxAccents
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
                snackbarHostState = snackbarHostState
            ) { innerPadding ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                ) {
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
                        modifier = Modifier.fillMaxSize()
                    )

                    AnimatedVisibility(
                        visible = isPrimaryRoute,
                        enter = slideInVertically(
                            animationSpec = spring(dampingRatio = 0.72f, stiffness = 420f),
                            initialOffsetY = { it }
                        ) + fadeIn(),
                        exit = slideOutVertically(
                            animationSpec = spring(dampingRatio = 0.85f, stiffness = 500f),
                            targetOffsetY = { it }
                        ) + fadeOut(),
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(horizontal = 16.dp, vertical = 12.dp)
                    ) {
                        MedboxBottomNavigationBar(
                            currentRoute = currentRoute ?: PrimaryDestination.Today.route,
                            onSelect = ::navigatePrimary
                        )
                    }
                }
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
    // Physics-driven spring curves for layered depth (elevated foreground over receding background)
    val pageSlideSpring = spring<androidx.compose.ui.unit.IntOffset>(
        dampingRatio = 0.88f,
        stiffness = 400f
    )
    val sheetSlideSpring = spring<androidx.compose.ui.unit.IntOffset>(
        dampingRatio = 0.86f,
        stiffness = 380f
    )
    val depthScaleSpring = spring<Float>(
        dampingRatio = 0.90f,
        stiffness = 380f
    )
    val depthAlphaSpring = spring<Float>(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = 500f
    )
    fun isBottomSheetPage(route: String?) = route == SecondaryRoutes.ASSISTANT
    fun isPushSecondaryPage(route: String?) =
        route?.startsWith("settings/") == true ||
            route == SecondaryRoutes.HISTORY ||
            route == SecondaryRoutes.MED_CREATE ||
            route == SecondaryRoutes.MIGRATION
    val opaquePageModifier = Modifier
        .fillMaxSize()
        .background(MaterialTheme.colorScheme.background)
    val elevatedSecondaryModifier = Modifier
        .fillMaxSize()
        .shadow(elevation = 16.dp)
        .background(MaterialTheme.colorScheme.background)
    val elevatedSheetModifier = Modifier
        .fillMaxSize()
        .shadow(elevation = 24.dp, shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
        .clip(RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
        .background(MaterialTheme.colorScheme.background)

    val assistantIntroduced = androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    CompositionLocalProvider(com.medbox.app.nativeapp.ui.components.LocalAssistantIntroduced provides assistantIntroduced) {
    SharedTransitionLayout(modifier = modifier) {
        val sharedScope = this
        NavHost(
            navController = navController,
            startDestination = startDestination,
            // Layered depth transitions with physics springs & opaque elevated cards:
            // - AI Assistant springs up from the bottom as a full-screen elevated sheet while the parent recedes.
            // - Push pages slide in on an elevated plane while the parent scales down slightly and shifts back.
            // - Predictive back smoothly tracks the pop gesture with zero transparent ghosting.
            enterTransition = {
                val from = primaryOrder.indexOf(initialState.destination.route)
                val to = primaryOrder.indexOf(targetState.destination.route)
                when {
                    reducedMotion -> EnterTransition.None
                    isBottomSheetPage(targetState.destination.route) -> slideIntoContainer(
                        AnimatedContentTransitionScope.SlideDirection.Up, sheetSlideSpring
                    )
                    isPushSecondaryPage(targetState.destination.route) -> slideIntoContainer(
                        AnimatedContentTransitionScope.SlideDirection.Left, pageSlideSpring
                    )
                    from >= 0 && to >= 0 -> medboxSharedAxisXEnter(to > from, axisOffsetPx)
                    targetState.destination.route in containerRoutes -> medboxContainerEnter()
                    else -> slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Left, pageSlideSpring)
                }
            },
            exitTransition = {
                val from = primaryOrder.indexOf(initialState.destination.route)
                val to = primaryOrder.indexOf(targetState.destination.route)
                when {
                    reducedMotion -> ExitTransition.None
                    isBottomSheetPage(targetState.destination.route) -> scaleOut(
                        targetScale = 0.91f, animationSpec = depthScaleSpring
                    ) + fadeOut(targetAlpha = 0.82f, animationSpec = depthAlphaSpring)
                    isPushSecondaryPage(targetState.destination.route) -> slideOutOfContainer(
                        AnimatedContentTransitionScope.SlideDirection.Left, pageSlideSpring
                    ) { it / 6 } + scaleOut(
                        targetScale = 0.93f, animationSpec = depthScaleSpring
                    ) + fadeOut(targetAlpha = 0.86f, animationSpec = depthAlphaSpring)
                    from >= 0 && to >= 0 -> medboxSharedAxisXExit(to > from, axisOffsetPx)
                    targetState.destination.route in containerRoutes -> medboxContainerExit()
                    else -> scaleOut(targetScale = 0.93f, animationSpec = depthScaleSpring) +
                        fadeOut(targetAlpha = 0.86f, animationSpec = depthAlphaSpring)
                }
            },
            popEnterTransition = {
                val from = primaryOrder.indexOf(initialState.destination.route)
                val to = primaryOrder.indexOf(targetState.destination.route)
                when {
                    reducedMotion -> EnterTransition.None
                    from >= 0 && to >= 0 -> medboxSharedAxisXEnter(to > from, axisOffsetPx)
                    isBottomSheetPage(initialState.destination.route) -> scaleIn(
                        initialScale = 0.91f, animationSpec = depthScaleSpring
                    ) + fadeIn(initialAlpha = 0.82f, animationSpec = depthAlphaSpring)
                    isPushSecondaryPage(initialState.destination.route) -> slideIntoContainer(
                        AnimatedContentTransitionScope.SlideDirection.Right, pageSlideSpring
                    ) { it / 6 } + scaleIn(
                        initialScale = 0.93f, animationSpec = depthScaleSpring
                    ) + fadeIn(initialAlpha = 0.86f, animationSpec = depthAlphaSpring)
                    initialState.destination.route in containerRoutes -> medboxContainerEnter()
                    else -> scaleIn(initialScale = 0.93f, animationSpec = depthScaleSpring) +
                        fadeIn(initialAlpha = 0.86f, animationSpec = depthAlphaSpring)
                }
            },
            popExitTransition = {
                val from = primaryOrder.indexOf(initialState.destination.route)
                val to = primaryOrder.indexOf(targetState.destination.route)
                when {
                    reducedMotion -> ExitTransition.None
                    from >= 0 && to >= 0 -> medboxSharedAxisXExit(to > from, axisOffsetPx)
                    isBottomSheetPage(initialState.destination.route) -> slideOutOfContainer(
                        AnimatedContentTransitionScope.SlideDirection.Down, sheetSlideSpring
                    )
                    isPushSecondaryPage(initialState.destination.route) -> slideOutOfContainer(
                        AnimatedContentTransitionScope.SlideDirection.Right, pageSlideSpring
                    ) + scaleOut(targetScale = 0.96f, animationSpec = depthScaleSpring)
                    initialState.destination.route in containerRoutes -> medboxContainerExit()
                    else -> slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.Right, pageSlideSpring)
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
                        onReviewTimes = { navController.navigate(SecondaryRoutes.SETTINGS_REMINDERS) },
                        onOpenAssistant = { navController.navigate(SecondaryRoutes.ASSISTANT) },
                        modifier = opaquePageModifier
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
                            onOpenAssistant = { navController.navigate(SecondaryRoutes.ASSISTANT) },
                            modifier = opaquePageModifier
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
                        onOpenAssistant = { navController.navigate(SecondaryRoutes.ASSISTANT) },
                        modifier = opaquePageModifier
                    )
                }

                composable(PrimaryDestination.Inventory.route) {
                    val inventoryVm: InventoryViewModel = viewModel(factory = InventoryViewModel.factory(container))
                    InventoryScreen(
                        viewModel = inventoryVm,
                        snackbarHostState = snackbarHostState,
                        onAddMedication = { navController.navigate(SecondaryRoutes.MED_CREATE) },
                        onOpenAssistant = { navController.navigate(SecondaryRoutes.ASSISTANT) },
                        modifier = opaquePageModifier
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
                            onNavigateRoute = { route -> navController.navigate(route) },
                            modifier = opaquePageModifier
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
                        onBack = { navController.popBackStack() },
                        modifier = elevatedSecondaryModifier
                    )
                }

                composable(SecondaryRoutes.ASSISTANT) {
                    val assistantVm: AssistantViewModel = viewModel(factory = AssistantViewModel.factory(container))
                    AssistantScreen(
                        viewModel = assistantVm,
                        snackbarHostState = snackbarHostState,
                        onBack = { navController.popBackStack() },
                        onOpenAiSettings = { navController.navigate(SecondaryRoutes.SETTINGS_AI) },
                        onNavigateRoute = { route -> navController.navigate(route) },
                        modifier = elevatedSheetModifier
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
                        onContinue = { navController.popBackStack() },
                        modifier = elevatedSecondaryModifier
                    )
                }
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
    val reducedMotion = MedboxThemeTokens.reducedMotion
    val dockHeight = if (MedboxThemeTokens.careMode) 64.dp else 60.dp

    // Pure 5-tab Material 3 Expressive Floating Pill Dock (no border, tonal elevation, full 5 tabs visible)
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surface,
        shadowElevation = 3.dp,
        modifier = Modifier
            .fillMaxWidth()
            .height(dockHeight)
            .testTag("medbox_bottom_nav")
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 6.dp, vertical = 5.dp)
        ) {
            PrimaryDestination.entries.forEach { dest ->
                val selected = currentRoute == dest.route
                val interactionSource = remember { MutableInteractionSource() }
                val pressed by interactionSource.collectIsPressedAsState()
                val pressScale by animateFloatAsState(
                    targetValue = if (pressed) 0.92f else 1f,
                    animationSpec = if (reducedMotion) androidx.compose.animation.core.snap()
                    else spring(dampingRatio = 0.52f, stiffness = 560f),
                    label = "dockItemPress"
                )
                val itemWeight by animateFloatAsState(
                    targetValue = if (selected) 1.55f else 1f,
                    animationSpec = if (reducedMotion) androidx.compose.animation.core.snap()
                    else spring(dampingRatio = 0.62f, stiffness = 440f),
                    label = "dockItemWeight"
                )
                val bgColor by animateColorAsState(
                    targetValue = if (selected) MaterialTheme.colorScheme.primary else Color.Transparent,
                    label = "dockItemBg"
                )
                val contentColor by animateColorAsState(
                    targetValue = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                    label = "dockItemFg"
                )

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                    modifier = Modifier
                        .weight(itemWeight)
                        .graphicsLayer {
                            scaleX = pressScale
                            scaleY = pressScale
                        }
                        .fillMaxHeight()
                        .clip(CircleShape)
                        .background(bgColor)
                        .clickable(
                            interactionSource = interactionSource,
                            indication = null,
                            onClick = { onSelect(dest) }
                        )
                        .padding(horizontal = 6.dp)
                        .testTag("nav_tab_${dest.route}")
                ) {
                    androidx.compose.runtime.CompositionLocalProvider(
                        androidx.compose.material3.LocalContentColor provides contentColor
                    ) {
                        DestinationIcon(dest, selected)
                        AnimatedVisibility(
                            visible = selected,
                            enter = if (reducedMotion) fadeIn(androidx.compose.animation.core.snap()) else expandHorizontally(
                                animationSpec = spring(dampingRatio = 0.62f, stiffness = 460f)
                            ) + fadeIn(),
                            exit = if (reducedMotion) fadeOut(androidx.compose.animation.core.snap()) else shrinkHorizontally(
                                animationSpec = spring(dampingRatio = 0.85f, stiffness = 520f)
                            ) + fadeOut()
                        ) {
                            Text(
                                text = dest.label,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                                color = contentColor,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.padding(start = 5.dp)
                            )
                        }
                    }
                }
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
        targetValue = if (selected) 1.14f else 0.94f,
        animationSpec = if (MedboxThemeTokens.reducedMotion) {
            androidx.compose.animation.core.snap()
        } else {
            spring(dampingRatio = 0.52f, stiffness = 480f)
        },
        label = "navigationIcon"
    )
    Icon(dest.icon, contentDescription = dest.contentDescription, modifier = Modifier.size(if (MedboxThemeTokens.careMode) 24.dp else 21.dp).graphicsLayer {
        scaleX = scale
        scaleY = scale
    })
}
