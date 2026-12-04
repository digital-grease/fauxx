package com.fauxx.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.fauxx.data.querybank.CategoryPool
import com.fauxx.ui.assertWholeAndBrokenBetweenWords
import com.fauxx.ui.format.displayNameRes
import com.fauxx.ui.textLayout
import com.fauxx.ui.theme.FauxxTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The Dashboard's category legend names every category in full, in every shipped language, on
 * a 320dp phone (legend under the donut) and on a 411dp phone (legend beside it).
 *
 * The end-to-end test found names cut short on the 320dp phone ("Entertainme", "Inmobiliari",
 * "Divertissem"): each entry was one line in about 100dp beside the donut.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = android.app.Application::class)
class CategoryLegendLayoutTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun englishSmallPhone() = assertLegendWhole("en", "w320dp-h640dp")

    @Test
    fun spanishSmallPhone() = assertLegendWhole("es", "w320dp-h640dp")

    @Test
    fun frenchSmallPhone() = assertLegendWhole("fr", "w320dp-h640dp")

    @Test
    fun russianSmallPhone() = assertLegendWhole("ru", "w320dp-h640dp")

    @Test
    fun englishCommonPhone() = assertLegendWhole("en", "w411dp-h891dp")

    @Test
    fun frenchCommonPhone() = assertLegendWhole("fr", "w411dp-h891dp")

    @Test
    fun russianCommonPhone() = assertLegendWhole("ru", "w411dp-h891dp")

    private fun assertLegendWhole(language: String, size: String) {
        RuntimeEnvironment.setQualifiers("+$language-$size")
        val context = RuntimeEnvironment.getApplication()
        // The legend shows the eight heaviest categories and "Other": give the eight longest
        // names in this language the most weight.
        val longestFirst = CategoryPool.entries.sortedByDescending { context.getString(it.displayNameRes()).length }
        val distribution = longestFirst.withIndex().associate { (rank, category) ->
            category to (CategoryPool.entries.size - rank).toFloat()
        }

        composeRule.setContent {
            FauxxTheme {
                // The Dashboard's 16dp screen padding.
                Box(Modifier.fillMaxSize().padding(16.dp)) {
                    CategoryDonutCard(distribution = distribution)
                }
            }
        }

        val entries = composeRule.onAllNodes(hasTestTag(CHART_LEGEND_ENTRY_TAG)).fetchSemanticsNodes()
        assertEquals("eight categories and Other", 9, entries.size)
        for (index in entries.indices) {
            composeRule.onAllNodes(hasTestTag(CHART_LEGEND_ENTRY_TAG))[index]
                .textLayout()
                .assertWholeAndBrokenBetweenWords("[$language $size] legend entry")
        }
    }
}
