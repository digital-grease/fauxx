package com.fauxx.ui.navigation

import androidx.compose.material3.Text
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The bottom bar's tabs in the first session after onboarding, when the graph's start destination
 * is Onboarding and finishing it has removed it. Found by the second v0.10.0 end-to-end test on
 * Android 16; the same code was in v0.9.3.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class BottomTabsTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var nav: NavHostController

    /** Whether onboarding is still to do, which decides the start destination as MainActivity does. */
    private var showOnboarding = true

    private val tabs = listOf(Screen.Dashboard, Screen.Targeting, Screen.Modules, Screen.Log, Screen.Settings)

    private fun graph(restoration: StateRestorationTester? = null) {
        val content = @androidx.compose.runtime.Composable {
            nav = rememberNavController()
            NavHost(nav, startDestination = if (showOnboarding) Screen.Onboarding.route else Screen.Dashboard.route) {
                (tabs + Screen.Onboarding).forEach { screen -> composable(screen.route) { Text(screen.route) } }
            }
        }
        if (restoration != null) restoration.setContent(content) else composeRule.setContent(content)
    }

    /** Skip All, as OnboardingScreen's onFinish does on the first launch. */
    private fun finishOnboarding() = composeRule.runOnIdle {
        assertFalse(nav.popBackStack())
        nav.navigate(Screen.Dashboard.route) { popUpTo(Screen.Onboarding.route) { inclusive = true } }
    }

    private fun tap(screen: Screen) = composeRule.runOnIdle { nav.openTab(screen.route) }

    private fun current() = composeRule.runOnIdle { nav.currentDestination?.route }

    @Test
    fun `after onboarding each tab replaces the last, and Back goes to the Dashboard and then out`() {
        graph()
        finishOnboarding()
        for (tab in listOf(Screen.Modules, Screen.Log, Screen.Dashboard, Screen.Targeting, Screen.Dashboard, Screen.Settings)) {
            tap(tab)
        }
        composeRule.runOnIdle {
            assertEquals(Screen.Settings.route, nav.currentDestination?.route)
            assertTrue(nav.popBackStack())
            assertEquals("Back from a tab goes to the Dashboard", Screen.Dashboard.route, nav.currentDestination?.route)
            assertFalse("and then leaves the app", nav.popBackStack())
        }
    }

    @Test
    fun `after a recreation in that session every tab still opens its own screen`() {
        // A language change from the header, or a rotation: the activity is recreated, now with
        // onboarding done, so the graph starts at the Dashboard.
        val restoration = StateRestorationTester(composeRule)
        graph(restoration)
        finishOnboarding()
        for (tab in listOf(Screen.Targeting, Screen.Log, Screen.Dashboard, Screen.Modules)) tap(tab)
        showOnboarding = false
        restoration.emulateSavedInstanceStateRestore()

        for (tab in tabs + tabs.reversed()) {
            tap(tab)
            assertEquals("the ${tab.route} tab", tab.route, current())
        }
    }
}
