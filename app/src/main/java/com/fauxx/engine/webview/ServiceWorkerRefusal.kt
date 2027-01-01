package com.fauxx.engine.webview

import android.webkit.ServiceWorkerClient
import android.webkit.ServiceWorkerController
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream

/**
 * Refuses every request a service worker makes, its own script included, so no worker installs (#422).
 *
 * Android never shows these requests to the pages' [PhantomWebViewClient]. Allowed, they skip the
 * domain blocklist, whose rule is that no URL may bypass it, and the download filter; a worker's
 * console lines reach logcat with the site's address in them; and a worker can run on after its page
 * has closed. Fauxx needs nothing workers are for: offline pages and faster repeat visits.
 *
 * Pages keep `navigator.serviceWorker`, as nothing is injected into them. `register()` fails the way
 * it does when a site's own server turns the script request down.
 */
internal object ServiceWorkerRefusal : ServiceWorkerClient() {

    override fun shouldInterceptRequest(request: WebResourceRequest): WebResourceResponse =
        WebResourceResponse("text/plain", "utf-8", 403, "Forbidden", emptyMap(), ByteArrayInputStream(ByteArray(0)))

    /** Refuse for the profile [controller] belongs to. Each profile has its own. */
    fun applyTo(controller: ServiceWorkerController) {
        controller.setServiceWorkerClient(this)
        // Behind the client, should a WebView ever not ask it.
        controller.serviceWorkerWebSettings.apply {
            blockNetworkLoads = true
            allowContentAccess = false
            allowFileAccess = false
        }
    }
}
