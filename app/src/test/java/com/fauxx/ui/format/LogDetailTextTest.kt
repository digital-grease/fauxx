package com.fauxx.ui.format

import android.app.Application
import android.content.res.Configuration
import android.content.res.Resources
import androidx.test.core.app.ApplicationProvider
import com.fauxx.data.db.ActionLogEntity
import com.fauxx.data.location.FakeRouteGenerator
import com.fauxx.data.model.ActionType
import com.fauxx.data.querybank.CategoryPool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

/**
 * A location route's log summary is shown in the app's language. The end-to-end test found
 * "WALKING near Lyon" in every language: the module stores it in English.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LogDetailTextTest {

    private fun resources(language: String): Resources {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val config = Configuration(app.resources.configuration).apply { setLocale(Locale.forLanguageTag(language)) }
        return app.createConfigurationContext(config).resources
    }

    private fun entry(type: ActionType, detail: String) =
        ActionLogEntity(actionType = type, category = CategoryPool.TRAVEL, detail = detail)

    @Test
    fun `a route summary reads in the app's language`() {
        val walking = entry(ActionType.LOCATION_SPOOF, "WALKING near Lyon")
        assertEquals("À pied près de Lyon", walking.displayDetail(resources("fr")))
        assertEquals("A pie cerca de Lyon", walking.displayDetail(resources("es")))
        assertEquals("Пешком, окрестности города Lyon", walking.displayDetail(resources("ru")))
        assertEquals("Walking near Lyon", walking.displayDetail(resources("en")))
    }

    @Test
    fun `every movement mode has its own label`() {
        val french = resources("fr")
        val labels = FakeRouteGenerator.MovementMode.values().map { mode ->
            val shown = entry(ActionType.LOCATION_SPOOF, "${mode.name} near Lyon").displayDetail(french)
            assertNotEquals("$mode is shown as stored", "${mode.name} near Lyon", shown)
            shown
        }
        assertEquals("each mode reads differently", labels.size, labels.toSet().size)
    }

    @Test
    fun `other details are shown as stored, without the category prefix`() {
        val french = resources("fr")
        assertEquals("Skipped: no room", entry(ActionType.LOCATION_SPOOF, "Skipped: no room").displayDetail(french))
        assertEquals("best hiking boots", entry(ActionType.SEARCH_QUERY, "[TRAVEL] best hiking boots").displayDetail(french))
    }
}
