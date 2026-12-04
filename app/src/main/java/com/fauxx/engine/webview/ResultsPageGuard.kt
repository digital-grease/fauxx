package com.fauxx.engine.webview

import android.net.Uri
import java.util.concurrent.ConcurrentHashMap

/**
 * Keeps a search session's results page from navigating anywhere the result picker did not
 * choose.
 *
 * The end-to-end test saw a DuckDuckGo results page load `apps.apple.com` four seconds after a
 * search: DuckDuckGo's own "iOS Browser" promotion. That one was the picker's doing (an app
 * store passed as curated; [com.fauxx.engine.modules.SerpLinkSelector] now refuses app stores),
 * but a results page's scripts can navigate it too, and then the persona's history gains a visit
 * nobody decided on. This is the backstop for that.
 *
 * While the WebView's current page is on the results page's site, a main-frame navigation may
 * go only to that site (another results page, a consent page on the engine's domain) or to a
 * site the picker chose ([allow]). A server redirect passes: it continues a navigation that was
 * already allowed. Once the WebView has left the results site, for a chosen result, the guard
 * has nothing to say: browsing on has its own rules.
 *
 * One per pooled WebView; [clear] on every acquire and release.
 */
class ResultsPageGuard {

    @Volatile
    private var resultsSite: String? = null
    private val allowed: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** The session's results pages are on [resultsUrl]'s site. */
    fun onResultsPage(resultsUrl: String) {
        val site = Uri.parse(resultsUrl).host?.let(::siteKey) ?: return
        if (site != resultsSite) allowed.clear()
        resultsSite = site
    }

    /** The picker chose [url]: a navigation from the results page to its site is allowed. */
    fun allow(url: String) {
        Uri.parse(url).host?.let(::siteKey)?.let(allowed::add)
    }

    fun clear() {
        resultsSite = null
        allowed.clear()
    }

    /**
     * Whether a navigation to [target], from a WebView whose current page is [currentUrl], must
     * be refused.
     */
    fun refuses(currentUrl: String?, target: Uri, isMainFrame: Boolean, isRedirect: Boolean): Boolean {
        val site = resultsSite ?: return false
        if (!isMainFrame || isRedirect) return false
        val current = currentUrl?.let { Uri.parse(it).host }?.let(::siteKey) ?: return false
        if (current != site) return false
        val to = target.host?.let(::siteKey) ?: return true
        return to != site && to !in allowed
    }

    companion object {
        /** Second-level labels under a country code that name a registry, not a site. */
        private val REGISTRY_LABELS = setOf("co", "com", "org", "net", "ac", "gov", "edu", "ne", "or", "go", "gob")

        /**
         * The site a host belongs to, near enough for search engines and their results:
         * the last two labels, or three under a country code's registry label
         * (www.google.co.uk and consent.google.co.uk are both google.co.uk).
         */
        fun siteKey(host: String): String {
            val labels = host.lowercase().trimEnd('.').split('.')
            if (labels.size < 2) return labels.joinToString(".")
            val three = labels.size >= 3 && labels.last().length == 2 && labels[labels.size - 2] in REGISTRY_LABELS
            return labels.takeLast(if (three) 3 else 2).joinToString(".")
        }
    }
}
