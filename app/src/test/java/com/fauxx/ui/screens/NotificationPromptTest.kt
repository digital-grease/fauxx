package com.fauxx.ui.screens

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.fauxx.ui.screens.NotificationPrompt.ASK
import com.fauxx.ui.screens.NotificationPrompt.NONE
import com.fauxx.ui.screens.NotificationPrompt.NOTICE_ASK
import com.fauxx.ui.screens.NotificationPrompt.NOTICE_SETTINGS
import com.fauxx.ui.theme.FauxxTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Someone who switched the engine on in a version that never asked for the notification
 * permission is asked once, then sees a notice for as long as notifications stay off. The
 * end-to-end test found such an upgrade never asked, so the resume prompts did nothing and
 * nothing said so.
 */
class NotificationPromptTest {

    private fun prompt(
        engine: Boolean = true,
        enabled: Boolean = false,
        granted: Boolean = false,
        asked: Boolean? = false,
        canAsk: Boolean = false,
        sdk: Int = 34,
        asking: Boolean = false,
    ) = notificationPrompt(engine, enabled, granted, asked, canAsk, sdk, asking)

    @Test
    fun `an upgrader with the engine on and no permission is asked once`() {
        assertEquals(ASK, prompt(asked = false))
    }

    @Test
    fun `after asking, the notice asks again while Android still shows the dialog`() {
        assertEquals(NOTICE_ASK, prompt(asked = true, canAsk = true))
    }

    @Test
    fun `after asking, a blocked request sends the user to the settings`() {
        assertEquals(NOTICE_SETTINGS, prompt(asked = true, canAsk = false))
    }

    @Test
    fun `nothing behind the first ask's dialog until the user answers`() {
        // Marked as asked before the dialog opens, and Android only reports it can ask again
        // after a denial: without this the notice showed its settings button behind the dialog.
        assertEquals(NONE, prompt(asked = true, canAsk = false, asking = true))
        assertEquals(NOTICE_ASK, prompt(asked = true, canAsk = true, asking = false))
    }

    @Test
    fun `granted but turned off for the app goes to the settings, without asking`() {
        assertEquals(NOTICE_SETTINGS, prompt(granted = true, asked = false))
    }

    @Test
    fun `before Android 13 there is no permission to ask for`() {
        assertEquals(NOTICE_SETTINGS, prompt(granted = true, asked = false, sdk = 32))
    }

    @Test
    fun `nothing when notifications are on, the engine is off, or the state is not read yet`() {
        assertEquals(NONE, prompt(enabled = true, granted = true))
        assertEquals(NONE, prompt(engine = false))
        assertEquals(NONE, prompt(asked = null))
    }
}

/** The notice's button does what it says. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class NotificationsOffCardTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `turn on asks again`() {
        var asked = 0
        var settings = 0
        composeRule.setContent {
            FauxxTheme { NotificationsOffCard(canAsk = true, onAsk = { asked++ }, onOpenSettings = { settings++ }) }
        }
        composeRule.onNodeWithTag(NOTIFICATIONS_OFF_TAG).assertIsDisplayed()
        composeRule.onNode(hasText("Turn on") and hasClickAction()).performClick()
        assertEquals(1, asked)
        assertEquals(0, settings)
    }

    @Test
    fun `a blocked request opens the settings`() {
        var asked = 0
        var settings = 0
        composeRule.setContent {
            FauxxTheme { NotificationsOffCard(canAsk = false, onAsk = { asked++ }, onOpenSettings = { settings++ }) }
        }
        composeRule.onNode(hasText("Open settings") and hasClickAction()).performClick()
        assertEquals(0, asked)
        assertEquals(1, settings)
    }
}
