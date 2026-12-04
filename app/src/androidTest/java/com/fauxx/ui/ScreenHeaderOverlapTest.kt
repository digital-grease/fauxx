package com.fauxx.ui

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.content.res.Resources
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.fauxx.R
import com.fauxx.ui.components.ScreenHeaderTags
import com.fauxx.ui.navigation.FauxxNavGraph
import com.fauxx.ui.sync.SYNC_ENABLE_SWITCH_TAG
import com.fauxx.ui.theme.FauxxTheme
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

/**
 * The whole app shell on a 320x640dp phone, in every shipped language: on each screen, nothing
 * lies under the language and help icons, and the LAN sync switch takes a click at its centre.
 *
 * The end-to-end test found the icons floating over every screen in one opaque row. They hid
 * the "Enable LAN sync" switch (a click on it opened the help menu instead), the end of long
 * titles, and a corner of the pairing QR code. Each screen now draws them in its own header.
 */
@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class ScreenHeaderOverlapTest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<HiltTestActivity>()

    private lateinit var resources: Resources

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @Test
    fun english() = checkEveryScreen("en")

    @Test
    fun spanish() = checkEveryScreen("es")

    @Test
    fun french() = checkEveryScreen("fr")

    @Test
    fun russian() = checkEveryScreen("ru")

    private fun checkEveryScreen(language: String) {
        val activity = composeRule.activity
        val configuration = Configuration(activity.resources.configuration).apply {
            setLocale(Locale.forLanguageTag(language))
        }
        resources = activity.createConfigurationContext(configuration).resources
        // Wraps the activity, so hiltViewModel() still finds it, with the language's resources.
        val localized: Context = object : ContextWrapper(activity) {
            override fun getResources(): Resources = this@ScreenHeaderOverlapTest.resources
        }
        composeRule.setContent {
            CompositionLocalProvider(
                LocalContext provides localized,
                LocalConfiguration provides configuration
            ) {
                FauxxTheme {
                    Box(Modifier.requiredSize(320.dp, 640.dp)) {
                        FauxxNavGraph(showOnboarding = false)
                    }
                }
            }
        }

        assertNothingUnderIcons("$language Dashboard")
        clickTab(R.string.nav_targeting)
        assertNothingUnderIcons("$language Targeting")
        clickTab(R.string.nav_modules)
        assertNothingUnderIcons("$language Modules")
        clickTab(R.string.nav_log)
        assertNothingUnderIcons("$language Log")
        clickTab(R.string.nav_settings)
        assertNothingUnderIcons("$language Settings")

        openFromSettings(R.string.custom_pool_settings_button)
        assertNothingUnderIcons("$language Your searches and sites")
        back()

        openFromSettings(R.string.settings_about_privacy_button)
        assertNothingUnderIcons("$language About")
        back()

        openFromSettings(R.string.settings_lan_sync_button)
        assertNothingUnderIcons("$language LAN sync")
        // A click at the switch's centre must reach the switch: it changes, and changes back.
        val switch = composeRule.onNode(hasTestTag(SYNC_ENABLE_SWITCH_TAG))
        val wasOn = switch.fetchSemanticsNode().config[SemanticsProperties.ToggleableState] == ToggleableState.On
        switch.performTouchInput { click(center) }
        if (wasOn) switch.assertIsOff() else switch.assertIsOn()
        switch.performTouchInput { click(center) }
        if (wasOn) switch.assertIsOn() else switch.assertIsOff()
        back()

        // Settings kept its scroll position, so its header has scrolled away with the content.
        composeRule.onNode(hasTestTag(ScreenHeaderTags.HELP)).performScrollTo().performClick()
        // The menu is a popup, which composes with the activity's own context, not the localized
        // one this test provides, so its label is in the device's language. (In the app the
        // activity itself has the chosen language.)
        val faqItem = composeRule.activity.getString(R.string.help_menu_faq)
        composeRule.onNode(hasText(faqItem) and hasClickAction()).performClick()
        assertNothingUnderIcons("$language FAQ")
    }

    private fun string(@StringRes id: Int) = resources.getString(id)

    private fun clickTab(@StringRes label: Int) {
        composeRule.onNode(
            hasText(string(label)) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        ).performClick()
        composeRule.waitForIdle()
    }

    private fun openFromSettings(@StringRes button: Int) {
        composeRule.onNode(hasText(string(button)) and hasClickAction()).performScrollTo().performClick()
        composeRule.waitForIdle()
    }

    private fun back() {
        composeRule.onNode(hasContentDescription(string(R.string.nav_back_content_desc)) and hasClickAction())
            .performClick()
        composeRule.waitForIdle()
    }

    /**
     * There is one language icon and one help icon on screen, and no text or control other
     * than the icons themselves (and what contains them) overlaps either.
     */
    private fun assertNothingUnderIcons(screen: String) {
        composeRule.waitForIdle()
        val icons = composeRule.onAllNodes(
            hasTestTag(ScreenHeaderTags.LANGUAGE) or hasTestTag(ScreenHeaderTags.HELP),
            useUnmergedTree = true
        ).fetchSemanticsNodes()
        assertEquals("$screen: one language icon and one help icon", 2, icons.size)

        val iconIds = icons.map { it.id }.toSet()
        val ancestorIds = icons.flatMap { generateSequence(it.parent) { node -> node.parent }.map { node -> node.id } }
            .toSet()
        val root = composeRule.onRoot(useUnmergedTree = true).fetchSemanticsNode()

        fun visit(node: SemanticsNode) {
            val insideIcon = generateSequence(node) { it.parent }.any { it.id in iconIds }
            if (!insideIcon && node.id !in ancestorIds && node.isTextOrControl()) {
                for (icon in icons) {
                    if (node.boundsInRoot.overlapsArea(icon.boundsInRoot)) {
                        fail("$screen: ${node.describe()} lies under the ${icon.config.getOrNull(SemanticsProperties.TestTag)}")
                    }
                }
            }
            node.children.forEach(::visit)
        }
        visit(root)
    }

    private fun SemanticsNode.isTextOrControl(): Boolean =
        config.getOrNull(SemanticsProperties.Text) != null ||
            config.getOrNull(SemanticsProperties.ContentDescription) != null ||
            config.getOrNull(SemanticsProperties.ToggleableState) != null ||
            config.contains(androidx.compose.ui.semantics.SemanticsActions.OnClick)

    private fun SemanticsNode.describe(): String {
        val text = config.getOrNull(SemanticsProperties.Text)?.joinToString()
        val description = config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString()
        val tag = config.getOrNull(SemanticsProperties.TestTag)
        return listOfNotNull(text, description, tag).joinToString(" / ").ifEmpty { "a control" } +
            " at $boundsInRoot"
    }

    /** True when the two rectangles share some area, not only an edge. */
    private fun Rect.overlapsArea(other: Rect): Boolean =
        !isEmpty && !other.isEmpty && left < other.right && other.left < right && top < other.bottom && other.top < bottom
}
