package com.localmind.app.ui

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfo
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteItem
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffold
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteType
import androidx.compose.material3.adaptive.navigationsuite.rememberNavigationSuiteScaffoldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.window.core.layout.WindowSizeClass.Companion.WIDTH_DP_MEDIUM_LOWER_BOUND
import com.localmind.app.Incoming
import com.localmind.app.R
import com.localmind.app.ui.agents.AgentsScreen
import com.localmind.app.ui.catalog.CatalogScreen
import com.localmind.app.ui.chat.ChatScreen
import com.localmind.app.ui.components.DockItem
import com.localmind.app.ui.components.DockMargin
import com.localmind.app.ui.components.DockSpace
import com.localmind.app.ui.components.FloatingDock
import com.localmind.app.ui.components.LocalDockSpace
import com.localmind.app.ui.lab.BenchmarkScreen
import com.localmind.app.ui.lab.PromptLabScreen
import com.localmind.app.ui.models.ModelsScreen
import com.localmind.app.ui.problems.ProblemsScreen
import com.localmind.app.ui.settings.LicensesScreen
import com.localmind.app.ui.settings.ModelSettingsScreen
import com.localmind.app.ui.settings.SettingsScreen
import kotlinx.serialization.Serializable

@Serializable private data object ChatRoute
@Serializable private data object ModelsRoute
@Serializable private data object CatalogRoute
@Serializable private data object AgentsRoute
@Serializable private data object SettingsRoute

@Serializable private data object PromptLabRoute
@Serializable private data object BenchmarkRoute
@Serializable private data object ProblemsRoute
@Serializable private data object LicensesRoute

/** The settings of one model, those of one chat, or without both those for all models. */
@Serializable data class ModelSettingsRoute(val modelId: Long?, val chatId: Long? = null)

private enum class Tab(
    val route: Any,
    @StringRes val label: Int,
    @DrawableRes val icon: Int,
    @DrawableRes val selectedIcon: Int,
) {
    CHAT(ChatRoute, R.string.tab_chat, R.drawable.ic_chat_bubble, R.drawable.ic_chat_bubble_filled),
    MODELS(ModelsRoute, R.string.tab_models, R.drawable.ic_deployed_code, R.drawable.ic_deployed_code_filled),
    AGENTS(AgentsRoute, R.string.tab_agents, R.drawable.ic_smart_toy, R.drawable.ic_smart_toy_filled),
    SETTINGS(SettingsRoute, R.string.tab_settings, R.drawable.ic_settings, R.drawable.ic_settings_filled),
}

private fun NavController.switchTo(tab: Tab) = navigate(tab.route) {
    popUpTo(graph.findStartDestination().id) { saveState = true }
    launchSingleTop = true
    restoreState = true
}

@Composable
fun LocalMindApp(incoming: Incoming) {
    val navController = rememberNavController()
    val shared by incoming.shared.collectAsStateWithLifecycle()
    val destination = navController.currentBackStackEntryAsState().value?.destination

    // Narrow windows have a floating dock, wide ones a rail at the side.
    val dock = !currentWindowAdaptiveInfo().windowSizeClass.isWidthAtLeastBreakpoint(WIDTH_DP_MEDIUM_LOWER_BOUND)
    // On a phone an open conversation takes the whole screen.
    var conversationFillsScreen by remember { mutableStateOf(false) }
    val hideNavigation = conversationFillsScreen && destination?.hasRoute(ChatRoute::class) == true
    val suiteState = rememberNavigationSuiteScaffoldState()
    LaunchedEffect(hideNavigation) {
        if (hideNavigation) suiteState.hide() else suiteState.show()
    }

    val showGoals by incoming.showGoals.collectAsStateWithLifecycle()
    LaunchedEffect(showGoals, destination == null) {
        if (showGoals && destination != null) {
            incoming.showGoals.value = false
            navController.switchTo(Tab.AGENTS)
        }
    }

    val openChat by incoming.openChat.collectAsStateWithLifecycle()
    LaunchedEffect(openChat, destination == null) {
        if (openChat != null && destination != null && !destination.hasRoute(ChatRoute::class)) navController.switchTo(Tab.CHAT)
    }

    // The chat takes it from there.
    LaunchedEffect(shared, destination == null) {
        if (shared != null && destination != null && !destination.hasRoute(ChatRoute::class)) navController.switchTo(Tab.CHAT)
    }

    NavigationSuiteScaffold(
        state = suiteState,
        navigationSuiteType = if (dock) NavigationSuiteType.None else NavigationSuiteType.WideNavigationRailCollapsed,
        navigationItems = {
            Tab.entries.forEach { tab ->
                val selected = destination?.hasRoute(tab.route::class) == true
                NavigationSuiteItem(
                    selected = selected,
                    onClick = { navController.switchTo(tab) },
                    icon = { Icon(painterResource(if (selected) tab.selectedIcon else tab.icon), null) },
                    label = { Text(stringResource(tab.label)) },
                )
            }
        },
    ) {
        Box(Modifier.fillMaxSize()) {
            CompositionLocalProvider(LocalDockSpace provides if (dock) DockSpace else 0.dp) {
                NavHost(navController, startDestination = ChatRoute) {
                    composable<ChatRoute> {
                        ChatScreen(
                            onFillScreen = { conversationFillsScreen = it },
                            onManageModels = { navController.switchTo(Tab.MODELS) },
                            onModelSettings = { navController.navigate(ModelSettingsRoute(it)) },
                            onChatSettings = { navController.navigate(ModelSettingsRoute(null, chatId = it)) },
                        )
                    }
                    composable<ModelsRoute> { 
                        ModelsScreen(
                            onSettings = { navController.navigate(ModelSettingsRoute(it)) },
                            onFind = { navController.navigate(CatalogRoute) },
                        )
                    }
                    composable<CatalogRoute> { CatalogScreen(onBack = navController::popBackStack) }
                    composable<AgentsRoute> { AgentsScreen() }
                    composable<SettingsRoute> { 
                        SettingsScreen(
                            onModelSettings = { navController.navigate(ModelSettingsRoute(null)) },
                            onPromptLab = { navController.navigate(PromptLabRoute) },
                            onBenchmark = { navController.navigate(BenchmarkRoute) },
                            onLicenses = { navController.navigate(LicensesRoute) },
                            onProblems = { navController.navigate(ProblemsRoute) },
                        )
                    }
                    composable<PromptLabRoute> {
                        PromptLabScreen(
                            onBack = navController::popBackStack,
                            onManageModels = { navController.switchTo(Tab.MODELS) },
                            onModelSettings = { navController.navigate(ModelSettingsRoute(it)) },
                        )
                    }
                    composable<LicensesRoute> { LicensesScreen(navController::popBackStack) }
                    composable<ProblemsRoute> { ProblemsScreen(onBack = navController::popBackStack) }
                    composable<BenchmarkRoute> { BenchmarkScreen(onBack = navController::popBackStack) }
                    composable<ModelSettingsRoute> { ModelSettingsScreen(onBack = navController::popBackStack) }
                }
            }
            // Pages with a way back use the whole height.
            val onTab = destination == null || Tab.entries.any { destination.hasRoute(it.route::class) }
            AnimatedVisibility(
                visible = dock && onTab && !hideNavigation,
                modifier = Modifier.align(Alignment.BottomCenter),
                enter = slideInVertically { it } + fadeIn(),
                exit = slideOutVertically { it } + fadeOut(),
            ) {
                Box(Modifier.fillMaxWidth(), Alignment.BottomCenter) {
                    val page = MaterialTheme.colorScheme.surface
                    Spacer(Modifier.matchParentSize().background(Brush.verticalGradient(0f to page.copy(alpha = 0f), 0.6f to page.copy(alpha = 0.9f), 1f to page)))
                    FloatingDock(Modifier.navigationBarsPadding().padding(start = 16.dp, end = 16.dp, bottom = DockMargin)) {
                        Tab.entries.forEach { tab ->
                            val selected = destination?.hasRoute(tab.route::class) == true
                            DockItem(
                                selected = selected,
                                onClick = { navController.switchTo(tab) },
                                icon = if (selected) tab.selectedIcon else tab.icon,
                                label = stringResource(tab.label),
                            )
                        }
                    }
                }
            }
        }
    }
}
