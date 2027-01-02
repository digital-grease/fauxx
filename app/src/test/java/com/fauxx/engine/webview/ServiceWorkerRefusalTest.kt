package com.fauxx.engine.webview

import android.net.Uri
import android.webkit.ServiceWorkerClient
import android.webkit.ServiceWorkerController
import android.webkit.ServiceWorkerWebSettings
import android.webkit.WebResourceRequest
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Turning service workers away (#422). What a real WebView does with it is ServiceWorkerRefusalInstrumentedTest. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class ServiceWorkerRefusalTest {

    @Test
    fun `a profile's workers are refused everything, on the blocklist or not`() {
        val settings = mockk<ServiceWorkerWebSettings>(relaxed = true)
        val client = slot<ServiceWorkerClient>()
        val controller = mockk<ServiceWorkerController> {
            every { setServiceWorkerClient(capture(client)) } returns Unit
            every { serviceWorkerWebSettings } returns settings
        }

        ServiceWorkerRefusal.applyTo(controller)

        for (url in listOf("https://www.example.com/sw.js", "https://www.example.com/data.json")) {
            val request = mockk<WebResourceRequest> { every { this@mockk.url } returns Uri.parse(url) }
            val response = client.captured.shouldInterceptRequest(request)!!
            assertEquals(url, 403, response.statusCode)
            assertEquals("no body", -1, response.data.read())
        }
        verify { settings.blockNetworkLoads = true }
    }
}
