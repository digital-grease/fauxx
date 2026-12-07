package com.fauxx.engine.webview

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.fauxx.data.DataReset
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Clear All Data and WebView's service workers. On WebView 69 (no MULTI_PROFILE) the v0.10.0 rc4
 * re-check found, after Clear All Data, `app_webview/Service Worker/` untouched: a site's worker
 * registration, its script and a CacheStorage cache with its offline page, which a site can keep
 * an identifier in. No WebView call removes them, and Chromium holds them open once WebView has
 * loaded, so the files go at the next start, before WebView loads.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ServiceWorkerWipeTest {

    private val app: Context = ApplicationProvider.getApplicationContext()
    private val dataDir get() = File(app.applicationInfo.dataDir)

    /** Both layouts: inside the data directory (WebView 69) and inside its Default profile. */
    private val oldLayout get() = File(dataDir, "app_webview/Service Worker")
    private val newLayout get() = File(dataDir, "app_webview_fauxx_phantom/Default/Service Worker")
    private val cookies get() = File(dataDir, "app_webview/Cookies")

    @Before
    fun setUp() {
        dataDir.listFiles { f -> f.name.startsWith("app_webview") }?.forEach { it.deleteRecursively() }
        app.getSharedPreferences("fauxx_webview_wipe", Context.MODE_PRIVATE).edit().clear().commit()
        for (dir in listOf(oldLayout, newLayout)) {
            File(dir, "Database").mkdirs()
            File(dir, "Database/000003.log").writeText("registration")
            File(dir, "CacheStorage/abc").mkdirs()
            File(dir, "CacheStorage/abc/index").writeText("offline page")
        }
        cookies.writeText("emptied by CookieManager, not by this")
    }

    @Test
    fun `the wipe deletes the service workers of every layout and nothing else`() {
        assertEquals(2, ServiceWorkerWipe.wipe(app))

        assertFalse(oldLayout.exists())
        assertFalse(newLayout.exists())
        assertTrue("the rest of WebView's directory stays", cookies.exists())
    }

    @Test
    fun `a wipe asked for runs at the next start, once`() {
        assertEquals("nothing asked, nothing deleted", 0, ServiceWorkerWipe.runIfRequested(app))
        assertTrue(oldLayout.exists())

        ServiceWorkerWipe.requestAtNextStart(app)
        assertEquals(2, ServiceWorkerWipe.runIfRequested(app))
        assertFalse(oldLayout.exists())
        assertFalse("the request is forgotten", ServiceWorkerWipe.isRequested(app))
    }

    private fun android(multiProfile: Boolean): DataReset.WebViewData {
        val jars = mockk<PersonaJarStore> { every { isSupported } returns multiProfile }
        return DataReset.WebViewData.Android(app, jars)
    }

    @Test
    fun `without MULTI_PROFILE - deleted at the next start, after a restart`() {
        val data = android(multiProfile = false)
        assertTrue(data.restartNeeded())

        assertTrue(data.clearServiceWorkers())

        assertTrue("not while WebView holds them", oldLayout.exists())
        assertTrue(ServiceWorkerWipe.isRequested(app))
    }

    @Test
    fun `with MULTI_PROFILE - the personas' profiles go whole, nothing more`() {
        val data = android(multiProfile = true)
        assertFalse(data.restartNeeded())

        assertFalse(data.clearServiceWorkers())

        assertFalse(ServiceWorkerWipe.isRequested(app))
    }
}
