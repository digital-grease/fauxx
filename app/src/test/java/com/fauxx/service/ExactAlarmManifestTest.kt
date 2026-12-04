package com.fauxx.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Exact alarms work on every Android version Fauxx supports, so the engine resumes at the start
 * of the active hours without a tap. The end-to-end test found Android 12 and 12L asking for a
 * tap every morning: only USE_EXACT_ALARM was declared, and it exists from Android 13.
 */
class ExactAlarmManifestTest {

    private fun permissions(): Map<String, Element> {
        val file = File("src/full/AndroidManifest.xml")
        val document = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(file)
        val nodes = document.getElementsByTagName("uses-permission")
        return (0 until nodes.length).map { nodes.item(it) as Element }
            .associateBy { it.getAttributeNS(ANDROID, "name") }
    }

    @Test
    fun `Android 13 and later use USE_EXACT_ALARM`() {
        val use = permissions()["android.permission.USE_EXACT_ALARM"]
        assertNotNull("USE_EXACT_ALARM is declared", use)
        assertEquals("no cap on USE_EXACT_ALARM", "", use!!.getAttributeNS(ANDROID, "maxSdkVersion"))
    }

    @Test
    fun `Android 12 and 12L use SCHEDULE_EXACT_ALARM, and only they do`() {
        val schedule = permissions()["android.permission.SCHEDULE_EXACT_ALARM"]
        assertNotNull("SCHEDULE_EXACT_ALARM is declared", schedule)
        assertEquals("32", schedule!!.getAttributeNS(ANDROID, "maxSdkVersion"))
    }

    @Test
    fun `the main manifest does not declare them without the cap`() {
        val file = File("src/main/AndroidManifest.xml")
        val text = file.readText()
        assertNull(
            "SCHEDULE_EXACT_ALARM in the main manifest would apply to Android 13+ too",
            Regex("""SCHEDULE_EXACT_ALARM""").find(text)
        )
    }

    private companion object {
        const val ANDROID = "http://schemas.android.com/apk/res/android"
    }
}
