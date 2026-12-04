package com.fauxx.ui.components

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import com.fauxx.R
import com.fauxx.ui.assertWholeAndBrokenBetweenWords
import com.fauxx.ui.textLayout
import com.fauxx.ui.theme.FauxxTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Every screen's header on a 320x640dp phone, in every shipped language: the title is whole,
 * wraps only between words, and never reaches the language and help icons, and the icons stay
 * on screen.
 *
 * The end-to-end test found titles in es, fr and ru running under the icons, which then floated
 * over every screen, and the fr About title clipped through its second line. Native graphics,
 * so the text is measured with real fonts.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "w320dp-h640dp")
class ScreenHeaderLayoutTest {

    @get:Rule
    val composeRule = createComposeRule()

    private data class Header(@StringRes val title: Int, val back: Boolean = false, val large: Boolean = false)

    /** Each screen's header as the screen draws it. */
    private val headers = listOf(
        Header(R.string.dashboard_title, large = true),
        Header(R.string.targeting_title),
        Header(R.string.modules_title),
        Header(R.string.log_screen_title),
        Header(R.string.settings_title),
        Header(R.string.about_title, back = true),
        Header(R.string.faq_title, back = true),
        Header(R.string.custom_pool_title, back = true),
        Header(R.string.settings_lan_sync_button, back = true),
    )

    @Test
    fun english() = assertHeadersFit("en")

    @Test
    fun spanish() = assertHeadersFit("es")

    @Test
    fun french() = assertHeadersFit("fr")

    @Test
    fun russian() = assertHeadersFit("ru")

    private fun assertHeadersFit(language: String) {
        RuntimeEnvironment.setQualifiers("+$language")
        composeRule.setContent {
            FauxxTheme {
                // The screens' own 16dp padding, as every screen draws its header inside it.
                Column(
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp)
                ) {
                    headers.forEachIndexed { index, header ->
                        ScreenHeader(
                            title = stringResource(header.title),
                            modifier = Modifier.testTag("header_$index"),
                            onBack = if (header.back) ({}) else null,
                            large = header.large
                        )
                    }
                }
            }
        }

        val screenRight = composeRule.onRoot().getUnclippedBoundsInRoot().right
        headers.forEachIndexed { index, header ->
            val inHeader = hasAnyAncestor(hasTestTag("header_$index"))
            val titleNode = composeRule.onNode(hasTestTag(ScreenHeaderTags.TITLE) and inHeader)
            val title = titleNode.getUnclippedBoundsInRoot()
            val languageIcon = composeRule.onNode(hasTestTag(ScreenHeaderTags.LANGUAGE) and inHeader)
                .getUnclippedBoundsInRoot()
            val helpIcon = composeRule.onNode(hasTestTag(ScreenHeaderTags.HELP) and inHeader)
                .getUnclippedBoundsInRoot()
            val what = "[$language] header ${header.title.let { RuntimeEnvironment.getApplication().getString(it) }}"

            assertTrue("$what: the title reaches under the language icon", title.right <= languageIcon.left)
            assertTrue("$what: the icons overlap", languageIcon.right <= helpIcon.left)
            assertTrue("$what: the help icon is off screen", helpIcon.right <= screenRight)
            assertTrue("$what: the language icon is squeezed", languageIcon.right - languageIcon.left >= 48.dp)
            assertTrue("$what: the help icon is squeezed", helpIcon.right - helpIcon.left >= 48.dp)
            titleNode.textLayout().assertWholeAndBrokenBetweenWords(what)
        }
    }
}
