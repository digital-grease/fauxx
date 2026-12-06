package com.fauxx.ui.navigation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Widgets
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.navigation.NavController
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.fauxx.R
import com.fauxx.ui.components.HeaderControls
import com.fauxx.ui.components.LocalHeaderControls
import com.fauxx.ui.screens.AboutScreen
import com.fauxx.ui.screens.CustomPoolScreen
import com.fauxx.ui.screens.DashboardScreen
import com.fauxx.ui.screens.FaqScreen
import com.fauxx.ui.screens.LogScreen
import com.fauxx.ui.screens.ModulesScreen
import com.fauxx.ui.screens.SettingsScreen
import com.fauxx.ui.screens.TargetingScreen
import com.fauxx.ui.sync.SyncScreen
import com.fauxx.ui.viewmodels.LanguagePickerViewModel

/** Navigation destinations. */
sealed class Screen(val route: String, @androidx.annotation.StringRes val labelRes: Int) {
    object Dashboard : Screen("dashboard", R.string.nav_dashboard)
    object Targeting : Screen("targeting", R.string.nav_targeting)
    object Modules : Screen("modules", R.string.nav_modules)
    object Log : Screen("log", R.string.nav_log)
    object Settings : Screen("settings", R.string.nav_settings)
    object Onboarding : Screen("onboarding", R.string.nav_onboarding)
    object About : Screen("about", R.string.about_title)
    object Faq : Screen("faq", R.string.faq_title)
    object Sync : Screen("sync", R.string.settings_lan_sync_button)
    object CustomPool : Screen("custom_pool", R.string.custom_pool_title)
}

private val bottomNavItems = listOf(
    Screen.Dashboard to Icons.Default.Dashboard,
    Screen.Targeting to Icons.Default.FilterList,
    Screen.Modules to Icons.Default.Widgets,
    Screen.Log to Icons.Default.History,
    Screen.Settings to Icons.Default.Settings
)

@Composable
fun FauxxNavGraph(showOnboarding: Boolean) {
    val navController = rememberNavController()
    // Every screen's ScreenHeader draws the language picker and the help menu; they get their
    // state and actions from here. Scoped to the activity, as the picker was before.
    val languagePicker: LanguagePickerViewModel = hiltViewModel()
    val languageState by languagePicker.state.collectAsState()
    val headerControls = remember(languageState, navController, languagePicker) {
        HeaderControls(
            language = languageState,
            onSelectLanguage = languagePicker::setLanguage,
            // launchSingleTop prevents stacking duplicates if the user opens the FAQ
            // repeatedly from different screens.
            onOpenFaq = { navController.navigate(Screen.Faq.route) { launchSingleTop = true } },
        )
    }

    CompositionLocalProvider(LocalHeaderControls provides headerControls) {
        Scaffold(
            bottomBar = {
                val navBackStackEntry by navController.currentBackStackEntryAsState()
                val currentDest = navBackStackEntry?.destination
                val showNav = currentDest?.route != Screen.Onboarding.route

                if (showNav) {
                    NavigationBar {
                        bottomNavItems.forEach { (screen, icon) ->
                            NavigationBarItem(
                                icon = { Icon(icon, contentDescription = stringResource(screen.labelRes)) },
                                label = { BottomNavLabel(stringResource(screen.labelRes)) },
                                selected = currentDest?.hierarchy?.any { it.route == screen.route } == true,
                                onClick = { navController.openTab(screen.route) }
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Box(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
                NavHost(
                    navController = navController,
                    startDestination = if (showOnboarding) Screen.Onboarding.route else Screen.Dashboard.route
                ) {
                    composable(Screen.Onboarding.route) {
                        com.fauxx.ui.screens.OnboardingScreen(
                            onFinish = {
                                // popBackStack() returns true if there was a screen below (edit
                                // mode came from Targeting). Returns false on first-launch
                                // onboarding when this is the only entry — fall through to
                                // Dashboard in that case.
                                if (!navController.popBackStack()) {
                                    navController.navigate(Screen.Dashboard.route) {
                                        popUpTo(Screen.Onboarding.route) { inclusive = true }
                                    }
                                }
                            }
                        )
                    }
                    composable(Screen.Dashboard.route) {
                        DashboardScreen(
                            onOpenFaq = { navController.navigate(Screen.Faq.route) { launchSingleTop = true } },
                        )
                    }
                    composable(Screen.Targeting.route) {
                        TargetingScreen(
                            onEditProfile = { navController.navigate(Screen.Onboarding.route) }
                        )
                    }
                    composable(Screen.Modules.route) { ModulesScreen() }
                    composable(Screen.Log.route) { LogScreen() }
                    composable(Screen.Settings.route) {
                        SettingsScreen(
                            onNavigateToAbout = { navController.navigate(Screen.About.route) },
                            onNavigateToSync = { navController.navigate(Screen.Sync.route) },
                            onNavigateToCustomPool = { navController.navigate(Screen.CustomPool.route) }
                        )
                    }
                    composable(Screen.About.route) {
                        AboutScreen(onBack = { navController.popBackStack() })
                    }
                    composable(Screen.Sync.route) {
                        SyncScreen(onBack = { navController.popBackStack() })
                    }
                    composable(Screen.CustomPool.route) {
                        CustomPoolScreen(onBack = { navController.popBackStack() })
                    }
                    composable(Screen.Faq.route) {
                        FaqScreen(onBack = { navController.popBackStack() })
                    }
                }
            }
        }
    }
}

/**
 * Open a bottom-bar tab: back to the Dashboard, saving the state of the tab being left, then the
 * tab, restoring its state.
 *
 * Pops to the Dashboard by its route, not to the graph's start destination. On the first launch
 * the start is Onboarding, which finishing it removes, so popping to it did nothing for the rest of
 * that session: every tab tap added a screen for Back to walk through, and after a rotation or a
 * language change the Dashboard tab opened another tab's screen. The Dashboard is always at the
 * bottom of the back stack once onboarding is done.
 */
internal fun NavController.openTab(route: String) {
    navigate(route) {
        popUpTo(Screen.Dashboard.route) {
            saveState = true
        }
        launchSingleTop = true
        restoreState = true
    }
}

/** Smallest size a bottom-nav label may shrink to before it is ellipsized instead. */
private val BottomNavLabelMinFontSize = 9.sp

/**
 * Bottom-navigation label that always stays on a single line (#347).
 *
 * At 320dp each of the five items gets under 60dp, which is too narrow for "Dashboard" (and
 * for the longer translations such as "Segmentación") at the default label size, so the
 * label used to wrap onto a second line. The label now shrinks in small steps from the
 * style [NavigationBarItem] provides down to [BottomNavLabelMinFontSize], and only if it
 * still does not fit (French "Tableau de bord" at 320dp) is it ellipsized. On normal-width
 * screens nothing changes, and the icon's content description always carries the full label.
 */
@Composable
internal fun BottomNavLabel(text: String, modifier: Modifier = Modifier) {
    val styleSize = LocalTextStyle.current.fontSize
    val maxSize = if (styleSize.isSpecified && styleSize > BottomNavLabelMinFontSize) styleSize else 12.sp
    Text(
        text = text,
        modifier = modifier,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        autoSize = TextAutoSize.StepBased(
            minFontSize = BottomNavLabelMinFontSize,
            maxFontSize = maxSize,
            stepSize = 0.5.sp
        )
    )
}
