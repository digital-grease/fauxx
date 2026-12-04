package com.fauxx.engine.webview

import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A search session's results page navigates only where the picker chose. The v0.10.0
 * end-to-end run saw a DuckDuckGo results page load apps.apple.com by itself.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class ResultsPageGuardTest {

    private val serp = "https://duckduckgo.com/?q=hiking+boots&ia=web"
    private val appStore = Uri.parse("https://apps.apple.com/app/duckduckgo-private-browser/id663592361?ct=serp-atb-serp")

    private fun guard() = ResultsPageGuard().apply { onResultsPage(serp) }

    private fun ResultsPageGuard.refusesFromSerp(target: String, redirect: Boolean = false, mainFrame: Boolean = true) =
        refuses(serp, Uri.parse(target), isMainFrame = mainFrame, isRedirect = redirect)

    @Test
    fun `the results page cannot open the App Store by itself`() {
        assertTrue(guard().refuses(serp, appStore, isMainFrame = true, isRedirect = false))
    }

    @Test
    fun `a chosen result is followed, and so is its site's other host`() {
        val guard = guard()
        guard.allow("https://www.rei.com/c/hiking-boots")
        assertFalse(guard.refusesFromSerp("https://www.rei.com/c/hiking-boots"))
        assertFalse(guard.refusesFromSerp("https://rei.com/c/hiking-boots"))
        assertTrue(guard.refusesFromSerp("https://www.backcountry.com/"))
    }

    @Test
    fun `the engine's own pages and server redirects pass`() {
        val guard = guard()
        assertFalse(guard.refusesFromSerp("https://duckduckgo.com/?q=hiking+boots+women"))
        assertFalse(guard.refusesFromSerp("https://html.duckduckgo.com/html/?q=x"))
        assertFalse(guard.refusesFromSerp("https://apps.apple.com/x", redirect = true))
        assertFalse("subframes are not navigations of the page", guard.refusesFromSerp("https://apps.apple.com/x", mainFrame = false))
    }

    @Test
    fun `after leaving the results page the guard says nothing`() {
        val guard = guard()
        assertFalse(guard.refuses("https://www.rei.com/c/hiking-boots", appStore, isMainFrame = true, isRedirect = false))
        guard.clear()
        assertFalse(guard.refuses(serp, appStore, isMainFrame = true, isRedirect = false))
    }

    @Test
    fun `sites under a country code registry`() {
        assertEquals("google.co.uk", ResultsPageGuard.siteKey("consent.google.co.uk"))
        assertEquals("google.com.br", ResultsPageGuard.siteKey("www.google.com.br"))
        assertEquals("yandex.ru", ResultsPageGuard.siteKey("www.yandex.ru"))
        assertEquals("bing.com", ResultsPageGuard.siteKey("www.bing.com"))
        val guard = ResultsPageGuard().apply { onResultsPage("https://www.google.co.uk/search?q=x") }
        assertFalse(guard.refuses("https://www.google.co.uk/search?q=x", Uri.parse("https://consent.google.co.uk/ml"), true, false))
        assertTrue(guard.refuses("https://www.google.co.uk/search?q=x", Uri.parse("https://www.example.co.uk/"), true, false))
    }
}
