package com.fauxx.ui

import com.fauxx.targeting.layer2.importers.ImportResult
import com.fauxx.targeting.layer2.importers.ImportSource
import com.fauxx.ui.viewmodels.importResultClearsItself
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Texts the second v0.10.0 end-to-end test found wrong, in every language. */
class E2eRun2StringsTest {

    private val dirs = listOf("values", "values-es", "values-fr", "values-ru")

    private fun string(dir: String, key: String): String {
        val xml = File("src/main/res/$dir/strings.xml").readText()
        return Regex("""<string name="$key">(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
            .find(xml)?.groupValues?.get(1) ?: error("$dir has no $key")
    }

    @Test
    fun `the sync steps name the switch and the button by their own labels`() {
        // The es, fr and ru steps quoted the switch by another name than it has.
        for (dir in dirs) {
            val steps = string(dir, "sync_onboarding_steps")
            assertTrue("$dir: $steps", steps.contains("\\\"%1\$s\\\"") && steps.contains("\\\"%2\$s\\\""))
        }
        val screen = File("src/main/java/com/fauxx/ui/sync/SyncScreen.kt").readText()
        assertTrue(screen.contains("R.string.sync_onboarding_steps,\n"))
    }

    @Test
    fun `the About screen's build label is translated`() {
        for (dir in dirs) assertTrue(dir, string(dir, "about_version").contains("%2\$d"))
        assertTrue(string("values-es", "about_version").contains("compilación"))
        assertTrue(string("values-ru", "about_version").contains("сборка"))
        val about = File("src/main/java/com/fauxx/ui/screens/AboutScreen.kt").readText()
        assertFalse("About hard-codes the word build", about.contains("(build "))
    }

    @Test
    fun `resume after reboot no longer says a tap is always needed`() {
        // Since v0.10.0 a reboot outside the active hours resumes by itself at the opening.
        val english = string("values", "settings_resume_on_boot_description")
        assertFalse(english, english.contains("so a tap is required"))
        assertTrue(english, english.contains("resumes by itself"))
        for (dir in dirs) assertTrue(dir, string(dir, "settings_resume_on_boot_description").contains("Fauxx"))
    }

    @Test
    fun `an import error stays until closed, a success clears itself`() {
        assertTrue(importResultClearsItself(ImportResult.Success(ImportSource.GOOGLE_TAKEOUT, 12)))
        assertFalse(importResultClearsItself(ImportResult.IoError(ImportSource.GOOGLE_TAKEOUT, RuntimeException("x"))))
    }

    @Test
    fun `Clear All Data says the app's language is kept`() {
        // DataReset keeps it, as a language picked for reading the app is not data about the user.
        for (dir in dirs) {
            val body = string(dir, "settings_clear_dialog_body")
            assertTrue("$dir: $body", listOf("language", "idioma", "langue", "языка").any { body.contains(it) })
        }
    }

    @Test
    fun `the log export sheet opens fully`() {
        // Half open, its last option sat below the screen's edge, under Android 8's navigation bar.
        val sheet = File("src/main/java/com/fauxx/ui/screens/LogExportSheet.kt").readText()
        assertTrue(sheet.contains("rememberModalBottomSheetState(skipPartiallyExpanded = true)"))
    }

    @Test
    fun `the chart legend's remainder is capitalised like the categories`() {
        for (dir in dirs) {
            val other = string(dir, "dashboard_category_other")
            assertTrue("$dir: $other", other.first().isUpperCase())
        }
    }
}
