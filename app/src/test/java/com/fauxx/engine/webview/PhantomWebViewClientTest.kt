package com.fauxx.engine.webview

import android.net.Uri
import android.net.http.SslError
import android.webkit.RenderProcessGoneDetail
import android.webkit.SafeBrowsingResponse
import android.webkit.SslErrorHandler
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import com.fauxx.data.crawllist.DomainBlocklist
import java.util.concurrent.atomic.AtomicInteger
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Behavioral tests for [PhantomWebViewClient] — the WebViewClient guarding background
 * Fauxx WebViews. Verifies the request-interception (blocklist + Accept-header MIME
 * gate), navigation override, SSL/Safe-Browsing fail-closed handling, and the
 * onPageFinished callback wiring.
 *
 * onPageStarted JS-injection and the WebSettings lockdown are intentionally excluded:
 * Robolectric's ShadowWebView cannot model JS execution or load the application, so
 * those are covered by the instrumented test.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class PhantomWebViewClientTest {

    private val blocklist: DomainBlocklist = mockk()

    // The WebView is never dereferenced by any method under test; relaxed so any
    // incidental call is a no-op.
    private val view: WebView = mockk(relaxed = true)

    private fun client(onPageFinished: ((String) -> Unit)? = null) =
        PhantomWebViewClient(blocklist, onPageFinished = onPageFinished)

    @Test
    fun `shouldInterceptRequest counts only allowed resource requests`() {
        val counter = AtomicInteger(0)
        val c = PhantomWebViewClient(blocklist, resourceCounter = counter)
        every { blocklist.isBlocked("ok.example") } returns false
        assertNull(c.shouldInterceptRequest(view, request("https://ok.example/app.js")))
        assertEquals("an allowed request increments the counter", 1, counter.get())
        every { blocklist.isBlocked("evil.com") } returns true
        assertNotNull(c.shouldInterceptRequest(view, request("https://evil.com/track.js")))
        assertEquals("a blocked request must not be counted", 1, counter.get())
    }

    /** A WebResourceRequest whose url and headers are fully mocked. */
    private fun request(url: String, headers: Map<String, String> = emptyMap()): WebResourceRequest {
        val req: WebResourceRequest = mockk()
        every { req.url } returns Uri.parse(url)
        every { req.requestHeaders } returns headers
        return req
    }

    // --- shouldInterceptRequest ------------------------------------------------

    @Test
    fun `shouldInterceptRequest returns a stub for a blocklisted host`() {
        every { blocklist.isBlocked("evil.com") } returns true
        val req = request("https://evil.com/tracker.js")

        val response = client().shouldInterceptRequest(view, req)

        assertNotNull("blocklisted host must be intercepted", response)
        assertEquals("text/plain", response!!.mimeType)
        assertEquals("utf-8", response.encoding)
        assertNull("intercept stub carries no body", response.data)
    }

    @Test
    fun `shouldInterceptRequest returns null for an allowed host requesting html`() {
        every { blocklist.isBlocked(any()) } returns false
        val req = request("https://good.com/index.html", mapOf("Accept" to "text/html"))

        val response = client().shouldInterceptRequest(view, req)

        assertNull("allowed html request must pass through", response)
    }

    @Test
    fun `shouldInterceptRequest returns null when the url has no host`() {
        every { blocklist.isBlocked(any()) } returns false
        // Robolectric's Uri.parse maps some opaque/relative forms to an empty host ("")
        // rather than null, so mock the Uri's host explicitly to pin the null-host guard.
        val req: WebResourceRequest = mockk()
        val uri: Uri = mockk()
        every { uri.host } returns null
        every { req.url } returns uri
        every { req.requestHeaders } returns emptyMap()

        assertNull("precondition: hostless Uri must have null host", req.url.host)

        val response = client().shouldInterceptRequest(view, req)

        assertNull("a request with no host must not be intercepted", response)
    }

    @Test
    fun `shouldInterceptRequest blocks an application pdf accept header`() {
        every { blocklist.isBlocked(any()) } returns false
        // NOTE: this matches the REQUEST's Accept header, not a response Content-Type.
        // The MIME gate looks at what the page is asking to receive.
        val req = request("https://good.com/report", mapOf("Accept" to "application/pdf"))

        val response = client().shouldInterceptRequest(view, req)

        assertNotNull("a pdf-accepting request must be intercepted", response)
        assertEquals("text/plain", response!!.mimeType)
        assertEquals("utf-8", response.encoding)
        assertNull(response.data)
    }

    @Test
    fun `shouldInterceptRequest allows a request with no accept header`() {
        every { blocklist.isBlocked(any()) } returns false
        // Empty headers -> Accept defaults to "" -> no blocked MIME substring matches.
        val req = request("https://good.com/page")

        val response = client().shouldInterceptRequest(view, req)

        assertNull("absent Accept header must not trigger the MIME gate", response)
    }

    // --- shouldOverrideUrlLoading ----------------------------------------------

    @Test
    fun `a results page's own navigation off the picker's choice is refused`() {
        every { blocklist.isBlocked(any()) } returns false
        val guard = ResultsPageGuard().apply {
            onResultsPage("https://duckduckgo.com/?q=x")
            allow("https://www.rei.com/c/boots")
        }
        val client = PhantomWebViewClient(blocklist, resultsGuard = guard)
        val serpView: WebView = mockk(relaxed = true) { every { url } returns "https://duckduckgo.com/?q=x" }
        fun nav(url: String, redirect: Boolean = false) = request(url).also {
            every { it.isForMainFrame } returns true
            every { it.isRedirect } returns redirect
        }

        assertTrue(client.shouldOverrideUrlLoading(serpView, nav("https://apps.apple.com/app/id663592361")))
        assertFalse(client.shouldOverrideUrlLoading(serpView, nav("https://www.rei.com/c/boots")))
        assertFalse(client.shouldOverrideUrlLoading(serpView, nav("https://apps.apple.com/app/id1", redirect = true)))
    }


    @Test
    fun `shouldOverrideUrlLoading returns true for a blocklisted host`() {
        every { blocklist.isBlocked("evil.com") } returns true
        val req = request("https://evil.com/login")

        assertTrue(
            "navigation to a blocklisted host must be overridden (blocked)",
            client().shouldOverrideUrlLoading(view, req)
        )
    }

    @Test
    fun `shouldOverrideUrlLoading returns false for an allowed host`() {
        every { blocklist.isBlocked(any()) } returns false
        val req = request("https://good.com/next")

        assertFalse(
            "navigation to an allowed host must proceed",
            client().shouldOverrideUrlLoading(view, req)
        )
    }

    @Test
    fun `shouldOverrideUrlLoading returns true when the url has no host`() {
        every { blocklist.isBlocked(any()) } returns false
        // Intentional asymmetry vs shouldInterceptRequest: a hostless navigation is
        // overridden (true), whereas a hostless intercept is allowed through (null).
        val req = request("about:blank")

        assertNull("precondition: hostless Uri must have null host", req.url.host)
        assertTrue(
            "a hostless navigation must be overridden (intentional asymmetry vs intercept)",
            client().shouldOverrideUrlLoading(view, req)
        )
    }

    // --- onReceivedSslError ----------------------------------------------------

    @Test
    fun `onReceivedSslError always cancels and never proceeds`() {
        val handler: SslErrorHandler = mockk(relaxed = true)
        val error: SslError = mockk(relaxed = true)

        client().onReceivedSslError(view, handler, error)

        verify(exactly = 1) { handler.cancel() }
        verify(exactly = 0) { handler.proceed() }
    }

    // --- onSafeBrowsingHit -----------------------------------------------------

    @Test
    fun `onSafeBrowsingHit backs to safety without a report`() {
        val callback: SafeBrowsingResponse = mockk(relaxed = true)
        val req: WebResourceRequest = mockk(relaxed = true)

        client().onSafeBrowsingHit(view, req, /* threatType */ 1, callback)

        verify(exactly = 1) { callback.backToSafety(false) }
    }

    // --- onRenderProcessGone (issue #210) --------------------------------------

    @Test
    fun `onRenderProcessGone returns true so Android does not kill the app process`() {
        var notified: WebView? = null
        val client = PhantomWebViewClient(blocklist, onRenderGone = { notified = it })
        val detail: RenderProcessGoneDetail = mockk(relaxed = true)
        every { detail.didCrash() } returns true

        val handled = client.onRenderProcessGone(view, detail)

        assertTrue("must return true to prevent the app-process kill", handled)
        assertEquals("the dead WebView must be handed to the pool for replacement", view, notified)
    }

    @Test
    fun `onRenderProcessGone still returns true with no callback wired`() {
        val client = PhantomWebViewClient(blocklist)
        val detail: RenderProcessGoneDetail = mockk(relaxed = true)
        every { detail.didCrash() } returns false

        assertTrue(client.onRenderProcessGone(view, detail))
    }

    // --- onPageFinished --------------------------------------------------------

    @Test
    fun `onPageFinished invokes the supplied callback with the url`() {
        var captured: String? = null
        val client = client(onPageFinished = { captured = it })

        client.onPageFinished(view, "https://good.com/done")

        assertEquals("the callback must receive the finished url", "https://good.com/done", captured)
    }

    // --- main-frame load errors (#268) -----------------------------------------

    private fun mainFrameRequest(url: String, isMainFrame: Boolean): WebResourceRequest {
        val req: WebResourceRequest = mockk()
        every { req.url } returns Uri.parse(url)
        every { req.isForMainFrame } returns isMainFrame
        return req
    }

    private fun netError(code: Int, description: String): WebResourceError {
        val err: WebResourceError = mockk()
        every { err.errorCode } returns code
        every { err.description } returns description
        return err
    }

    /** A tracker that has seen this visit's first navigation start, as after a real loadUrl. */
    private fun startedTracker() = MainFrameLoadTracker().apply { onNavigationStart() }

    @Test
    fun `a main-frame network error is reported`() {
        // The #268 case: a DNS-blocked host (Pi-hole and friends) fails at the network layer, the
        // WebView shows an error page, and the module used to log the action as a success anyway.
        val tracker = startedTracker()
        val client = PhantomWebViewClient(blocklist, mainFrame = tracker)

        client.onReceivedError(
            view,
            mainFrameRequest("https://blocked.example/", isMainFrame = true),
            netError(-2, "net::ERR_NAME_NOT_RESOLVED"),
        )

        val reported = tracker.current()
        assertNotNull("a main-frame failure must be reported", reported)
        assertTrue(
            "the report should carry the underlying cause, got: $reported",
            reported!!.code.contains("ERR_NAME_NOT_RESOLVED"),
        )
        assertEquals(LoadFailureKind.DEAD, reported.kind)
    }

    @Test
    fun `a sub-resource network error is ignored`() {
        // Sub-resource failures are routine on real pages (a blocked tracker is in fact the
        // desired outcome) and say nothing about whether the visit itself worked.
        val tracker = startedTracker()
        val client = PhantomWebViewClient(blocklist, mainFrame = tracker)

        client.onReceivedError(
            view,
            mainFrameRequest("https://tracker.example/px.gif", isMainFrame = false),
            netError(-2, "net::ERR_NAME_NOT_RESOLVED"),
        )

        assertNull("a sub-resource failure must not fail the action", tracker.current())
    }

    @Test
    fun `a main-frame HTTP error status is reported`() {
        val tracker = startedTracker()
        val client = PhantomWebViewClient(blocklist, mainFrame = tracker)
        val response: WebResourceResponse = mockk()
        every { response.statusCode } returns 503
        every { response.responseHeaders } returns emptyMap()

        client.onReceivedHttpError(
            view,
            mainFrameRequest("https://down.example/", isMainFrame = true),
            response,
        )

        val reported = tracker.current()
        assertNotNull("a main-frame 5xx must be reported", reported)
        assertTrue("the report should name the status, got: $reported", reported!!.code.contains("503"))
        assertEquals(LoadFailureKind.TRANSIENT, reported.kind)
    }

    @Test
    fun `a sub-resource HTTP error is ignored`() {
        val tracker = startedTracker()
        val client = PhantomWebViewClient(blocklist, mainFrame = tracker)
        val response: WebResourceResponse = mockk()
        every { response.statusCode } returns 404

        client.onReceivedHttpError(
            view,
            mainFrameRequest("https://cdn.example/missing.png", isMainFrame = false),
            response,
        )

        assertNull("a sub-resource 404 must not fail the action", tracker.current())
    }

    @Test
    fun `errors are tolerated with no callback wired`() {
        val client = PhantomWebViewClient(blocklist)
        client.onReceivedError(
            view,
            mainFrameRequest("https://blocked.example/", isMainFrame = true),
            netError(-2, "net::ERR_NAME_NOT_RESOLVED"),
        )
    }

    // --- tracker requests (#341) -----------------------------------------------------------------

    private val trackerHosts = TrackerHosts { setOf("doubleclick.net") }

    private fun trackerClient(
        counter: TrackerVisitCounter,
        imagesBlocked: Boolean = true,
        mainFrame: MainFrameLoadTracker? = null,
    ) = PhantomWebViewClient(
        blocklist,
        trackerCounter = counter,
        imagesBlocked = { imagesBlocked },
        mainFrame = mainFrame,
    )

    private fun subresource(url: String, accept: String = "*/*", mainFrame: Boolean = false): WebResourceRequest {
        val req: WebResourceRequest = mockk()
        every { req.url } returns Uri.parse(url)
        every { req.requestHeaders } returns mapOf("Accept" to accept)
        every { req.isForMainFrame } returns mainFrame
        return req
    }

    @Test
    fun `an allowed request to a tracker host is an attempt, and a DNS failure counts as blocked`() {
        every { blocklist.isBlocked(any()) } returns false
        val counter = TrackerVisitCounter(trackerHosts)
        val client = trackerClient(counter)
        val req = subresource("https://securepubads.g.doubleclick.net/tag/js/gpt.js")

        assertNull(client.shouldInterceptRequest(view, req))
        client.onReceivedError(view, req, netError(WebViewClient.ERROR_HOST_LOOKUP, "net::ERR_NAME_NOT_RESOLVED"))

        assertEquals(TrackerVisitCounts(attempted = 1, dnsBlocked = 1), counter.snapshot())
    }

    @Test
    fun `a connection failure counts as a connection block`() {
        every { blocklist.isBlocked(any()) } returns false
        val counter = TrackerVisitCounter(trackerHosts)
        val client = trackerClient(counter)
        val req = subresource("https://doubleclick.net/px")

        client.shouldInterceptRequest(view, req)
        client.onReceivedError(view, req, netError(WebViewClient.ERROR_CONNECT, "net::ERR_CONNECTION_RESET"))

        assertEquals(TrackerVisitCounts(attempted = 1, connectionBlocked = 1), counter.snapshot())
    }

    @Test
    fun `requests Fauxx refuses itself are never attempts and never blocked`() {
        val counter = TrackerVisitCounter(trackerHosts)
        val client = trackerClient(counter)

        // The safety blocklist.
        every { blocklist.isBlocked("bad.doubleclick.net") } returns true
        val refused = subresource("https://bad.doubleclick.net/x.js")
        assertNotNull(client.shouldInterceptRequest(view, refused))
        client.onReceivedError(view, refused, netError(WebViewClient.ERROR_HOST_LOOKUP, "net::ERR_NAME_NOT_RESOLVED"))

        // The MIME gate.
        every { blocklist.isBlocked("doubleclick.net") } returns false
        val download = subresource("https://doubleclick.net/file", accept = "application/pdf")
        assertNotNull(client.shouldInterceptRequest(view, download))
        client.onReceivedError(view, download, netError(WebViewClient.ERROR_CONNECT, "net::ERR_CONNECTION_RESET"))

        assertEquals(TrackerVisitCounts(), counter.snapshot())
    }

    @Test
    fun `images are not attempts while images are off, and are once they are on`() {
        every { blocklist.isBlocked(any()) } returns false
        val off = TrackerVisitCounter(trackerHosts)
        val pixel = subresource("https://doubleclick.net/px.gif", accept = "image/avif,image/webp,*/*")
        trackerClient(off, imagesBlocked = true).shouldInterceptRequest(view, pixel)
        assertEquals(0, off.snapshot().attempted)

        val on = TrackerVisitCounter(trackerHosts)
        trackerClient(on, imagesBlocked = false).shouldInterceptRequest(view, pixel)
        assertEquals(1, on.snapshot().attempted)
    }

    @Test
    fun `plain http tracker requests are not attempts`() {
        // Mixed content is never allowed, so WebView refuses these itself; that is not a blocker.
        every { blocklist.isBlocked(any()) } returns false
        val counter = TrackerVisitCounter(trackerHosts)
        trackerClient(counter).shouldInterceptRequest(view, subresource("http://doubleclick.net/px.js"))
        assertEquals(0, counter.snapshot().attempted)
    }

    @Test
    fun `non-tracker requests are not attempts`() {
        every { blocklist.isBlocked(any()) } returns false
        val counter = TrackerVisitCounter(trackerHosts)
        val client = trackerClient(counter)
        val req = subresource("https://cdn.news.example/app.js")
        client.shouldInterceptRequest(view, req)
        client.onReceivedError(view, req, netError(WebViewClient.ERROR_HOST_LOOKUP, "net::ERR_NAME_NOT_RESOLVED"))
        assertEquals(TrackerVisitCounts(), counter.snapshot())
    }

    @Test
    fun `an HTTP error from a tracker is not a block`() {
        every { blocklist.isBlocked(any()) } returns false
        val counter = TrackerVisitCounter(trackerHosts)
        val client = trackerClient(counter)
        val req = subresource("https://doubleclick.net/px")
        val response: WebResourceResponse = mockk()
        every { response.statusCode } returns 403

        client.shouldInterceptRequest(view, req)
        client.onReceivedHttpError(view, req, response)

        assertEquals(TrackerVisitCounts(attempted = 1), counter.snapshot())
    }

    @Test
    fun `a main-frame failure marks the visit and is still reported`() {
        every { blocklist.isBlocked(any()) } returns false
        val counter = TrackerVisitCounter(trackerHosts)
        val tracker = startedTracker()
        val client = trackerClient(counter, mainFrame = tracker)

        client.onReceivedError(
            view,
            subresource("https://news.example/", mainFrame = true),
            netError(WebViewClient.ERROR_HOST_LOOKUP, "net::ERR_INTERNET_DISCONNECTED"),
        )

        assertTrue(counter.snapshot().mainFrameFailed)
        assertNotNull("the #268 main-frame report is unchanged", tracker.current())
        assertEquals("no connection is the device, not the page", LoadFailureKind.LOCAL, tracker.current()!!.kind)
    }

    @Test
    fun `a sub-resource failure does not mark the visit as failed`() {
        every { blocklist.isBlocked(any()) } returns false
        val counter = TrackerVisitCounter(trackerHosts)
        trackerClient(counter).onReceivedError(
            view,
            subresource("https://cdn.news.example/a.js"),
            netError(WebViewClient.ERROR_CONNECT, "net::ERR_CONNECTION_REFUSED"),
        )
        assertFalse(counter.snapshot().mainFrameFailed)
    }

    // --- #353: the latest main-frame navigation decides --------------------------------------------

    private fun navigation(url: String, mainFrame: Boolean = true): WebResourceRequest {
        val req: WebResourceRequest = mockk()
        every { req.url } returns Uri.parse(url)
        every { req.requestHeaders } returns mapOf("Accept" to "text/html")
        every { req.isForMainFrame } returns mainFrame
        every { req.isRedirect } returns false
        return req
    }

    private fun httpResponse(status: Int, headers: Map<String, String> = emptyMap()): WebResourceResponse {
        val response: WebResourceResponse = mockk()
        every { response.statusCode } returns status
        every { response.responseHeaders } returns headers
        return response
    }

    @Test
    fun `a bot challenge that passes and reloads the page is not a failed visit`() {
        // The #353 false failure. Cloudflare answers the first request with a 403 challenge page
        // (cf-mitigated: challenge); the challenge script passes in a real WebView and navigates
        // to the same URL again, which loads with a 200. #268 kept the first error, so this visit
        // was logged as failed even though the page loaded.
        every { blocklist.isBlocked(any()) } returns false
        val tracker = MainFrameLoadTracker()
        val client = PhantomWebViewClient(blocklist, mainFrame = tracker)
        val first = navigation("https://www.nolo.com/legal-encyclopedia/immigration")

        assertNull(client.shouldInterceptRequest(view, first))
        client.onReceivedHttpError(view, first, httpResponse(403, mapOf("cf-mitigated" to "challenge")))
        assertEquals("the challenge itself is a bot wall", LoadFailureKind.BOT_WALL, tracker.current()?.kind)

        val retry = navigation("https://www.nolo.com/legal-encyclopedia/immigration")
        client.shouldInterceptRequest(view, retry)

        assertNull("the page the challenge led to loaded; the visit worked", tracker.current())
    }

    @Test
    fun `a challenge that never passes stays a bot-wall failure`() {
        every { blocklist.isBlocked(any()) } returns false
        val tracker = MainFrameLoadTracker()
        val client = PhantomWebViewClient(blocklist, mainFrame = tracker)
        val req = navigation("https://www.example.com/")

        client.shouldInterceptRequest(view, req)
        client.onReceivedHttpError(view, req, httpResponse(503, mapOf("CF-Mitigated" to "challenge")))

        assertEquals(LoadFailureKind.BOT_WALL, tracker.current()?.kind)
        assertEquals("blocked by bot check, http(503)", tracker.current()?.describe())
    }

    @Test
    fun `a later failure does not hide behind an earlier success, and vice versa`() {
        every { blocklist.isBlocked(any()) } returns false
        val tracker = MainFrameLoadTracker()
        val client = PhantomWebViewClient(blocklist, mainFrame = tracker)

        client.shouldInterceptRequest(view, navigation("https://a.example/"))
        // The page then navigates itself somewhere that is gone.
        val next = navigation("https://a.example/moved")
        client.shouldInterceptRequest(view, next)
        client.onReceivedHttpError(view, next, httpResponse(404))

        assertEquals("what the WebView ends on is what counts", LoadFailureKind.DEAD, tracker.current()?.kind)
    }

    @Test
    fun `within one navigation the first failure wins`() {
        val tracker = startedTracker()
        val client = PhantomWebViewClient(blocklist, mainFrame = tracker)
        val req = navigation("https://a.example/")

        client.onReceivedHttpError(view, req, httpResponse(404))
        client.onReceivedError(view, req, netError(WebViewClient.ERROR_CONNECT, "net::ERR_CONNECTION_RESET"))

        assertEquals("http(404)", tracker.current()?.code)
    }

    @Test
    fun `a sub-resource request does not start a new navigation`() {
        every { blocklist.isBlocked(any()) } returns false
        val tracker = MainFrameLoadTracker()
        val client = PhantomWebViewClient(blocklist, mainFrame = tracker)
        val page = navigation("https://a.example/")

        client.shouldInterceptRequest(view, page)
        client.onReceivedHttpError(view, page, httpResponse(410))
        client.shouldInterceptRequest(view, navigation("https://cdn.example/app.js", mainFrame = false))

        assertEquals(LoadFailureKind.DEAD, tracker.current()?.kind)
    }

    @Test
    fun `an error left over from the previous page is not charged to the next visit`() {
        // Callbacks are posted, so one from the page the pool just released can land after the
        // next acquire reset the tracker, and before that visit's own load starts.
        every { blocklist.isBlocked(any()) } returns false
        val tracker = MainFrameLoadTracker()
        val client = PhantomWebViewClient(blocklist, mainFrame = tracker)

        tracker.reset() // acquire
        client.onReceivedError(
            view,
            navigation("https://previous.example/"),
            netError(WebViewClient.ERROR_TIMEOUT, "net::ERR_TIMED_OUT"),
        )
        client.shouldInterceptRequest(view, navigation("https://next.example/"))

        assertNull(tracker.current())
    }

    @Test
    fun `a navigation to an app scheme is refused instead of failing the page`() {
        // A page that sends a Chrome-on-Android visitor to its app (intent://, market://) used to
        // reach WebView, which failed the main frame with ERR_UNKNOWN_URL_SCHEME although the page
        // itself had loaded.
        every { blocklist.isBlocked(any()) } returns false
        val tracker = startedTracker()
        val client = PhantomWebViewClient(blocklist, mainFrame = tracker)

        assertTrue(client.shouldOverrideUrlLoading(view, navigation("intent://scan/#Intent;scheme=zxing;end")))
        assertTrue(client.shouldOverrideUrlLoading(view, navigation("market://details?id=com.example")))
        assertFalse(client.shouldOverrideUrlLoading(view, navigation("https://www.example.com/next")))
        assertNull("a refused page-initiated navigation leaves the loaded page as it was", tracker.current())
    }

    @Test
    fun `a refused main-frame server redirect is a local failure`() {
        // The page never loads, and WebView reports nothing (it never passes ERR_ABORTED on).
        every { blocklist.isBlocked("evil.example") } returns true
        val tracker = startedTracker()
        val client = PhantomWebViewClient(blocklist, mainFrame = tracker)
        val redirect = navigation("https://evil.example/landing")
        every { redirect.isRedirect } returns true

        assertTrue(client.shouldOverrideUrlLoading(view, redirect))
        assertEquals(LoadFailureKind.LOCAL, tracker.current()?.kind)
    }
}
