package com.fauxx.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import com.fauxx.data.model.IntensityLevel
import com.fauxx.data.model.PoisonProfile
import com.fauxx.di.WebViewModule
import com.fauxx.engine.EngineState
import com.fauxx.engine.MobileDataMeter
import com.fauxx.engine.PoisonProfileRepository
import com.fauxx.ui.theme.FauxxTheme
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What the screens say about mobile data (#432), and when pages load images there. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class MobileDataScreensTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun show(content: @Composable () -> Unit) = composeRule.setContent {
        FauxxTheme {
            Column(Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState())) { content() }
        }
    }

    private fun assertShown(text: String) {
        composeRule.onNodeWithText(text, substring = true).assertExists("\"$text\" is not shown")
    }

    private fun section(
        limitMb: Int? = 100,
        images: Boolean = false,
        supported: Boolean = true,
        onLimitChange: (Int?) -> Unit = {},
    ) = show {
        MobileDataLimitSection(
            level = IntensityLevel.LOW, images = images, limitMb = limitMb, usedToday = 42_000_000L,
            activeHours = 16, supported = supported, onLimitChange = onLimitChange,
        )
    }

    @Test
    fun `settings say what the level costs, what the limit comes to and what is used`() {
        section()
        assertShown("About 24 MB of mobile data an hour")
        assertShown("At most about 3.0 GB a month")
        assertShown("Used today: 42 MB")
        composeRule.onNodeWithText("100 MB").assertIsSelected()
    }

    @Test
    fun `images raise the estimate`() {
        section(images = true)
        assertShown("About 36 MB of mobile data an hour")
    }

    @Test
    fun `no limit says what a day could cost`() {
        section(limitMb = null)
        assertShown("could use about 384 MB")
        composeRule.onNodeWithText("No limit").assertIsSelected()
    }

    @Test
    fun `choosing a limit reports it, and no limit as null`() {
        val chosen = mutableListOf<Int?>()
        section(onLimitChange = { chosen += it })
        composeRule.onNodeWithText("25 MB").performScrollTo().performClick()
        composeRule.onNodeWithText("No limit").performScrollTo().performClick()
        assertEquals(listOf(25, null), chosen)
    }

    @Test
    fun `a phone that cannot count offers no limit`() {
        section(supported = false)
        assertShown("a limit cannot work here")
        composeRule.onNodeWithText("100 MB").assertDoesNotExist()
    }

    private fun card(state: EngineState, line: MobileDataLine, offer: Boolean = false) = show {
        ProtectionCard(
            enabled = true, engineState = state, pendingResume = null, onToggle = {}, onUseMobileData = {},
            showUseMobileData = offer, mobileData = line,
        )
    }

    @Test
    fun `the dashboard shows the day's mobile data against the limit`() {
        card(EngineState.ACTIVE, MobileDataLine(usedToday = 42_000_000L, limitMb = 100, levelOn = true))
        assertShown("Mobile data today: 42 MB of 100 MB")
    }

    @Test
    fun `the dashboard says nothing about mobile data that is off and unused`() {
        card(EngineState.ACTIVE, MobileDataLine(limitMb = 100))
        composeRule.onNodeWithText("Mobile data today", substring = true).assertDoesNotExist()
    }

    @Test
    fun `the limit's pause says what ends it`() {
        card(EngineState.PAUSED_MOBILE_DATA_LIMIT, MobileDataLine(100_500_000L, 100, levelOn = true))
        assertShown("Today's mobile data limit reached")
        assertShown("Fauxx carries on as soon as you are on Wi-Fi, or tomorrow")
        composeRule.onNodeWithText("Use mobile data").assertDoesNotExist()
    }

    @Test
    fun `the use mobile data button says what it costs`() {
        card(EngineState.PAUSED_WIFI, MobileDataLine(limitMb = 100), offer = true)
        assertShown("Uses about 24 MB an hour and stops at 100 MB a day")
    }

    @Test
    fun `images load on mobile data only when both switches are on`() {
        fun loads(images: Boolean, onMobileToo: Boolean, onMobileData: Boolean) =
            WebViewModule.providePhantomBrowsingPrefs(
                mockk<PoisonProfileRepository> {
                    every { getProfile() } returns
                        PoisonProfile(loadImages = images, loadImagesOnMobile = onMobileToo)
                },
                mockk<MobileDataMeter> { every { this@mockk.onMobileData } returns onMobileData },
            ).loadImages()
        assertEquals("Wi-Fi", true, loads(images = true, onMobileToo = false, onMobileData = false))
        assertEquals("mobile, not chosen", false, loads(images = true, onMobileToo = false, onMobileData = true))
        assertEquals("mobile, chosen", true, loads(images = true, onMobileToo = true, onMobileData = true))
        assertEquals("images off", false, loads(images = false, onMobileToo = true, onMobileData = false))
    }
}
