package com.fauxx.engine.webview

import android.content.Context
import android.util.Log
import android.webkit.ServiceWorkerClient
import android.webkit.ServiceWorkerController
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.fauxx.data.crawllist.DomainBlocklist
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * No page in the pool can install a service worker (#422), on a real WebView: in a persona's profile,
 * in the next persona's, and in the default one. [withoutTheRefusalAWorkerInstalls] is the control:
 * the same page does install its worker in a plain WebView, and the page's client never sees what the
 * worker asks for, which is why the blocklist could not stop it.
 *
 * Each test's server has its own port, so its own origin: no worker carries over between tests.
 */
@RunWith(AndroidJUnit4::class)
class ServiceWorkerRefusalInstrumentedTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val site = WorkerSite().apply { start() }

    @After
    fun tearDown() {
        site.stop()
    }

    @Test
    fun withoutTheRefusalAWorkerInstalls() {
        val seenByThePage = CopyOnWriteArrayList<String>()
        val report = plainWebView(seenByThePage) { load(it) }

        assertTrue("the worker installs: $report", report.getBoolean("installed"))
        assertTrue("its own request went out: ${site.paths}", "/from-worker" in site.paths)
        assertTrue("the page's client saw the page: $seenByThePage", "/page" in seenByThePage)
        assertFalse("but not the worker's request: $seenByThePage", "/from-worker" in seenByThePage)
    }

    @Test
    fun noWorkerInstallsForAnyPersona() = runBlocking {
        withPool { pool ->
            for (persona in listOf("first persona", "next persona")) {
                site.paths.clear()
                pool.setPersonaJar(persona)
                assertRefused(persona, pool)
            }
        }
    }

    @Test
    fun noWorkerInstallsInTheDefaultProfile() = runBlocking {
        withPool { pool -> assertRefused("default profile", pool) }
    }

    /** The page loads and works, its worker does not install, and nothing asks for the worker. */
    private suspend fun assertRefused(what: String, pool: PhantomWebViewPool) {
        val webView = pool.acquire()
        val report = load(webView)
        assertTrue("[$what] the API stays: $report", report.getBoolean("has"))
        assertFalse("[$what] the worker installed: $report", report.getBoolean("installed"))
        assertEquals("[$what] the page's own requests work: $report", "ok", report.getString("data"))
        assertEquals("[$what] the worker's requests", emptyList<String>(), site.paths.filter { it in WORKER_PATHS })
        assertNull("[$what] the visit counts as loaded", pool.lastLoadFailure(webView))
        pool.release(webView)
    }

    private suspend fun withPool(block: suspend (PhantomWebViewPool) -> Unit) {
        // The test APK's own blocklist.json: the app's blocks this phone's own address, where the site is.
        // Not a mock, which Android 8 cannot make of a final class.
        val blocklist = DomainBlocklist(instrumentation.context)
        allowWorkersInTheDefaultProfile()
        val pool = PhantomWebViewPool(context, blocklist, PersonaJarStore())
        try {
            pool.initialize()
            block(pool)
        } finally {
            pool.destroy()
            // The pool ends its renderer as it goes. A WebView made before that is over can land in
            // the same one and be taken down with it.
            delay(1_000)
        }
    }

    /**
     * Undo any refusal in the default profile, which lasts as long as the process: otherwise an
     * earlier test's would stand in for the pool's own.
     */
    private fun allowWorkersInTheDefaultProfile() = instrumentation.runOnMainSync {
        ServiceWorkerController.getInstance().apply {
            // Lets everything through, as no client does; WebView 69 crashes on a null one.
            setServiceWorkerClient(object : ServiceWorkerClient() {
                override fun shouldInterceptRequest(request: WebResourceRequest): WebResourceResponse? = null
            })
            serviceWorkerWebSettings.blockNetworkLoads = false
        }
    }

    /** A WebView as Fauxx had it before: nothing set for service workers. */
    private fun <T> plainWebView(seen: MutableList<String>, block: (WebView) -> T): T {
        lateinit var webView: WebView
        allowWorkersInTheDefaultProfile()
        instrumentation.runOnMainSync {
            webView = WebView(context)
            webView.settings.javaScriptEnabled = true
            webView.settings.domStorageEnabled = true
            webView.webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                    seen += request.url.path.orEmpty()
                    return null
                }
            }
        }
        try {
            return block(webView)
        } finally {
            instrumentation.runOnMainSync { webView.destroy() }
        }
    }

    private fun load(webView: WebView): JSONObject {
        site.reports.clear()
        instrumentation.runOnMainSync { webView.loadUrl("http://127.0.0.1:${site.port}/page") }
        val body = site.reports.poll(30, TimeUnit.SECONDS)
        assertTrue("the page never reported; requests: ${site.paths}", body != null)
        return JSONObject(body!!).also { Log.i(TAG, it.toString()) }
    }

    /** A page that registers a worker, and the worker. Keeps the paths asked for. */
    private class WorkerSite {
        private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val port: Int get() = socket.localPort
        val paths = CopyOnWriteArrayList<String>()
        val reports = LinkedBlockingQueue<String>()

        fun start() {
            thread(isDaemon = true, name = "worker-site") {
                while (!socket.isClosed) {
                    val client = runCatching { socket.accept() }.getOrNull() ?: break
                    thread(isDaemon = true) { runCatching { handle(client) } }
                }
            }
        }

        fun stop() = runCatching { socket.close() }

        private fun handle(client: Socket) {
            client.use { answer(it) }
        }

        private fun answer(s: Socket) {
            val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.ISO_8859_1))
            val path = reader.readLine()?.split(' ')?.getOrNull(1) ?: return
            val headers = generateSequence { reader.readLine()?.takeIf { it.isNotEmpty() } }.toList()
            paths += path
            when (path) {
                "/page" -> respond(s, "text/html", PAGE)
                "/sw.js" -> respond(s, "text/javascript", WORKER)
                "/report" -> {
                    val length = headers.first { it.startsWith("Content-Length:", ignoreCase = true) }
                        .substringAfter(':').trim().toInt()
                    val body = CharArray(length)
                    var read = 0
                    while (read < length) read += reader.read(body, read, length - read).also { if (it < 0) return }
                    respond(s, "text/plain", "ok")
                    reports.add(String(body))
                }
                else -> respond(s, "text/plain", "ok")
            }
        }

        private fun respond(s: Socket, type: String, body: String) {
            val bytes = body.toByteArray()
            val head = "HTTP/1.1 200 OK\r\nContent-Type: $type\r\nContent-Length: ${bytes.size}\r\n" +
                "Cache-Control: no-store\r\nConnection: close\r\n\r\n"
            s.getOutputStream().apply { write(head.toByteArray()); write(bytes); flush() }
        }
    }

    private companion object {
        const val TAG = "FauxxWorkerProbe"
        val WORKER_PATHS = setOf("/sw.js", "/from-worker")

        val WORKER = """
            self.addEventListener('install', function(e) {
              self.skipWaiting();
              e.waitUntil(fetch('/from-worker'));
            });
            self.addEventListener('activate', function(e) { e.waitUntil(self.clients.claim()); });
            self.addEventListener('fetch', function(e) { e.respondWith(fetch(e.request)); });
        """.trimIndent()

        /** Registers the worker, then makes a request of its own, and reports how both went. */
        val PAGE = """
            <!doctype html><html><head><title>worker</title></head><body><script>
            var r = { has: 'serviceWorker' in navigator, installed: false, error: '', data: '' };
            function done() {
              fetch('/data').then(function(x) { return x.text(); })
                .then(function(t) { r.data = t; }, function(e) { r.data = String(e); })
                .then(function() { return fetch('/report', { method: 'POST', body: JSON.stringify(r) }); });
            }
            if (!r.has) done();
            else navigator.serviceWorker.register('/sw.js')
              .then(function() { return navigator.serviceWorker.ready; })
              .then(function() { r.installed = true; }, function(e) { r.error = String(e); })
              .then(done);
            </script></body></html>
        """.trimIndent()
    }
}
