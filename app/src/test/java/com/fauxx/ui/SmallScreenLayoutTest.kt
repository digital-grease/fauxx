package com.fauxx.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.fauxx.R
import com.fauxx.ui.screens.LOG_SUMMARY_DETAIL_TAG
import com.fauxx.ui.screens.LogEntrySummary
import com.fauxx.ui.screens.PERSONA_CARD_TAG
import com.fauxx.ui.screens.PersonaCard
import com.fauxx.ui.sync.SYNC_ENABLE_SWITCH_TAG
import com.fauxx.ui.sync.SyncEnableRow
import com.fauxx.ui.theme.FauxxTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Layouts the second v0.10.0 end-to-end test found wrong on a 320x640dp phone, with long
 * translations or the font size at 2.0. Native graphics, so the text is measured with real fonts.
 */
@RunWith(org.robolectric.RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "w320dp-h640dp")
class SmallScreenLayoutTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val languages = listOf("en", "es", "fr", "ru")

    /** [content] inside a screen's 16dp padding, with the font size at [fontScale]. */
    private fun show(language: String, fontScale: Float, content: @Composable () -> Unit) {
        RuntimeEnvironment.setQualifiers("+$language")
        composeRule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                FauxxTheme {
                    Column(Modifier.fillMaxSize().padding(16.dp)) { content() }
                }
            }
        }
    }

    private fun assertSyncSwitchWhole(language: String, fontScale: Float) {
        show(language, fontScale) { SyncEnableRow(checked = false, onCheckedChange = {}) }
        val screenRight = composeRule.onRoot().getUnclippedBoundsInRoot().right
        val switch = composeRule.onNode(hasTestTag(SYNC_ENABLE_SWITCH_TAG)).getUnclippedBoundsInRoot()
        val what = "[$language, font $fontScale] LAN sync switch $switch"
        assertTrue("$what: past the screen's margin", switch.right <= screenRight - 16.dp + 0.5.dp)
        assertTrue("$what: squeezed", switch.right - switch.left >= 48.dp)
        val label = RuntimeEnvironment.getApplication().getString(R.string.sync_enable_title)
        composeRule.onNode(hasText(label)).textLayout().assertWholeAndBrokenBetweenWords("$what label")
    }

    // Russian at 1.0 cut the label to "...по LA" and pushed the switch to the edge; Spanish at 2.0
    // pushed it mostly off the screen.
    @Test fun `sync switch en`() = assertSyncSwitchWhole("en", 1f)
    @Test fun `sync switch es`() = assertSyncSwitchWhole("es", 1f)
    @Test fun `sync switch fr`() = assertSyncSwitchWhole("fr", 1f)
    @Test fun `sync switch ru`() = assertSyncSwitchWhole("ru", 1f)
    @Test fun `sync switch en at font 2`() = assertSyncSwitchWhole("en", 2f)
    @Test fun `sync switch es at font 2`() = assertSyncSwitchWhole("es", 2f)
    @Test fun `sync switch fr at font 2`() = assertSyncSwitchWhole("fr", 2f)
    @Test fun `sync switch ru at font 2`() = assertSyncSwitchWhole("ru", 2f)

    /** A log row's summary as the Log screen draws it, inside a card's 12dp padding. */
    private fun showLogRow(language: String, fontScale: Float) {
        show(language, fontScale) {
            Column(Modifier.padding(12.dp)) {
                LogEntrySummary(
                    time = "12:34:56",
                    type = stringResource(R.string.action_type_fingerprint_rotate),
                    category = stringResource(R.string.category_sports),
                    detail = "Persona device: Pixel 8 Pro, Android 15",
                )
            }
        }
    }

    private fun assertLogRowReadable(language: String) {
        showLogRow(language, 2f)
        val app = RuntimeEnvironment.getApplication()
        val what = "[$language, font 2.0] log row"
        for (label in listOf(app.getString(R.string.action_type_fingerprint_rotate), app.getString(R.string.category_sports))) {
            composeRule.onNode(hasText(label)).textLayout().assertWholeAndBrokenBetweenWords("$what \"$label\"")
        }
        val detail = composeRule.onNode(hasTestTag(LOG_SUMMARY_DETAIL_TAG)).getUnclippedBoundsInRoot()
        assertTrue("$what: the detail has no room ($detail)", detail.right - detail.left >= 96.dp)
    }

    // At 2.0 the category read one letter per line ("S/p/o/r/t/s") and the detail had no width.
    @Test fun `log row en at font 2`() = assertLogRowReadable("en")
    @Test fun `log row es at font 2`() = assertLogRowReadable("es")
    @Test fun `log row fr at font 2`() = assertLogRowReadable("fr")
    @Test fun `log row ru at font 2`() = assertLogRowReadable("ru")

    @Test
    fun `at the normal font size a log row is still one line`() {
        showLogRow("en", 1f)
        val time = composeRule.onNode(hasText("12:34:56")).getUnclippedBoundsInRoot()
        val detail = composeRule.onNode(hasTestTag(LOG_SUMMARY_DETAIL_TAG)).getUnclippedBoundsInRoot()
        assertEquals("the detail moved to a line of its own", time.top.value, detail.top.value, 4f)
    }

    @Test
    fun `the persona card is as wide as the dashboard's other cards`() {
        show("en", 1f) { PersonaCard(name = "Ada", ageRange = "25-34", profession = "Nurse", interests = "Sports") }
        val screen = composeRule.onRoot().getUnclippedBoundsInRoot()
        val card = composeRule.onNode(hasTestTag(PERSONA_CARD_TAG)).getUnclippedBoundsInRoot()
        assertEquals("card width", (screen.right - screen.left - 32.dp).value, (card.right - card.left).value, 0.5f)
    }
}
