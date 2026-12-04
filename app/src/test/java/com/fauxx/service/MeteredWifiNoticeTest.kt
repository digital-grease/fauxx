package com.fauxx.service

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.fauxx.locale.AppLocale
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The metered-Wi-Fi pause (issue #288) resumes on an `UNMETERED` constraint, which on a
 * permanently metered home network may never fire. This notice is the only thing that tells
 * the user why the app went quiet without them opening it, so its content is worth pinning.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MeteredWifiNoticeTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        AppLocale.resetForTest()
    }

    @Test
    fun `the notice names the cause and the way out`() {
        val text = meteredWifiNoticeText(context)
        assertTrue("should name the cause: $text", text.contains("metered", ignoreCase = true))
        assertTrue("should point at the fix: $text", text.contains("mobile-data", ignoreCase = true))
    }

    @Test
    fun `the notice fits a notification without being truncated to uselessness`() {
        // Collapsed notification text is clipped around ~60 chars; the first clause has to
        // carry the meaning on its own.
        val text = meteredWifiNoticeText(context)
        assertTrue("first clause too long to survive collapsing: $text", text.take(60).contains("metered"))
    }
}
