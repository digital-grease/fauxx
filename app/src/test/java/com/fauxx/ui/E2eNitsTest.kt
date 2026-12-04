package com.fauxx.ui

import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.fauxx.targeting.layer2.SnapshotSeries
import com.fauxx.targeting.layer2.importers.ImportResult
import com.fauxx.targeting.layer2.importers.ImportSource
import com.fauxx.ui.screens.activeHoursLabel
import com.fauxx.ui.screens.adversarialNeedsALayer
import com.fauxx.ui.screens.writeToDocument
import com.fauxx.ui.viewmodels.importAsControlAfter
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import java.io.File

/** The small things the v0.10.0 end-to-end test found (fix plan, finding 12). */
class E2eNitsTest {

    private val success = ImportResult.Success(ImportSource.GOOGLE_TAKEOUT, 12)

    @Test
    fun `the control-import switch turns off after a control import succeeds`() {
        assertFalse(importAsControlAfter(true, SnapshotSeries.CONTROL, success))
    }

    @Test
    fun `the control-import switch stays for a retry when the import fails`() {
        assertTrue(importAsControlAfter(true, SnapshotSeries.CONTROL, mockk<ImportResult>()))
        assertFalse(importAsControlAfter(false, SnapshotSeries.POISONED, success))
    }

    @Test
    fun `the adversarial note shows only when neither layer is on`() {
        assertTrue(adversarialNeedsALayer(layer1Enabled = false, layer2Enabled = false))
        assertFalse(adversarialNeedsALayer(layer1Enabled = true, layer2Enabled = false))
        assertFalse(adversarialNeedsALayer(layer1Enabled = false, layer2Enabled = true))
        assertFalse(adversarialNeedsALayer(layer1Enabled = true, layer2Enabled = true))
    }

    @Test
    fun `an all-day window reads All day, not 23 00 to 23 00`() {
        assertEquals("All day", activeHoursLabel(23, 23, "All day"))
        assertEquals("All day", activeHoursLabel(0, 24, "All day"))
        assertEquals("7:00 – 23:00", activeHoursLabel(7, 23, "All day"))
        assertEquals("22:00 – 6:00", activeHoursLabel(22, 6, "All day"))
    }

    @Test
    fun `the push result does not claim delivery, in any language`() {
        for (dir in listOf("values", "values-es", "values-fr", "values-ru")) {
            val xml = File("src/main/res/$dir/strings.xml").readText()
            for (key in listOf("sync_status_push_result", "sync_status_push_result_failures")) {
                val text = Regex("""<string name="$key">(.*?)</string>""").find(xml)!!.groupValues[1]
                assertFalse("$dir $key says Pushed: $text", text.contains("Pushed"))
                assertTrue("$dir $key must say delivery is not confirmed: $text", text.count { it == '.' } >= 1)
            }
        }
        val english = File("src/main/res/values/strings.xml").readText()
        assertTrue(english.contains("Delivery isn\\'t confirmed"))
    }

    @Test
    fun `the shipped crawl list has no page that redirects to plain http`() {
        // expansion.com/economia/ answered 301 to http://, which the cleartext policy blocks.
        val spanish = File("src/main/assets/crawl_urls/es.json").readText()
        assertFalse(spanish.contains("https://www.expansion.com/economia/\""))
    }
}

/** Export Debug Logs > Save to device below Android 10 writes to the document the picker returns. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32], application = Application::class)
class SaveToDocumentTest {

    @Test
    fun `the log is written to the picked document`() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val file = File(context.cacheDir, "fauxx_debug_logs.txt")
        writeToDocument(context, Uri.fromFile(file), "scrubbed log", "fauxx_debug_logs.txt")

        assertEquals("scrubbed log", file.readText())
        assertEquals("Saved fauxx_debug_logs.txt", ShadowToast.getTextOfLatestToast())
    }
}
