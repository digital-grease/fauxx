package com.fauxx.engine.modules

import androidx.annotation.Keep
import com.google.gson.Gson
import java.net.URI
import kotlin.random.Random

/**
 * E5 (#175): selects result links from a SERP's anchor list that fauxx is willing to
 * visit, and builds the JS that "clicks" them.
 *
 * Pure logic, separated from the WebView so the gating is unit-testable. Two gates,
 * both required:
 *  - [select]'s `isAllowed` is the PRIMARY gate: an ALLOW-list of curated-corpus hosts
 *    (CrawlListManager.isCuratedHost). Live SERPs surface arbitrary destinations, and
 *    fauxx's blocklist is a finite named denylist, not a content classifier — a visited
 *    URL is itself a profile entry, so only destinations already reviewed for page
 *    visits may be navigated to.
 *  - `isBlocked` (DomainBlocklist.isUrlBlocked) re-gates the survivors as
 *    defense-in-depth, and PhantomWebViewClient re-checks every navigation/redirect.
 *
 * Engines that wrap organic results in same-host redirectors (Bing's /ck/a, Yahoo)
 * yield no followable candidates — the wrapper host is engine-family and is excluded —
 * so sessions on those engines simply skip the click step. Candidates keep DOM order
 * and the pick is position-biased toward the top, like real click-through curves.
 */
object SerpLinkSelector {

    private val gson = Gson()

    /**
     * Search-engine and ad/infra domain FAMILIES, matched against whole host labels
     * ("blog.google" and "ads.google.com" match "google"; "googleblog.com" does not).
     */
    private val ENGINE_HOST_FAMILIES = setOf(
        "google", "gstatic", "googleadservices", "googlesyndication", "doubleclick",
        "youtube", "bing", "microsoft", "msn", "live",
        "duckduckgo", "yahoo", "yimg", "yandex",
    )

    /**
     * App stores, never a result: results pages link there to promote their own apps. The
     * v0.10.0 end-to-end run clicked DuckDuckGo's "iOS Browser" link to apps.apple.com: the
     * corpus has www.apple.com pages, curated hosts include their subdomains, so the promotion
     * passed as a curated result. (Google Play and the Microsoft Store are engine families above.)
     */
    private val APP_STORE_HOSTS = setOf(
        "apps.apple.com", "itunes.apple.com", "appgallery.huawei.com", "galaxystore.samsung.com",
        "apps.samsung.com",
    )

    /** Whether [host] is an app store ([APP_STORE_HOSTS]) or a subdomain of one. */
    fun isAppStore(host: String): Boolean {
        val normalized = host.lowercase()
        return APP_STORE_HOSTS.any { normalized == it || normalized.endsWith(".$it") }
    }

    /** Probability of advancing past each candidate: ~55% of clicks land on the first. */
    private const val POSITION_ADVANCE_P = 0.45f

    /**
     * Parse the result of evaluating the link-collection JS. `evaluateJavascript`
     * yields a JSON-encoded STRING whose content is itself a JSON array of hrefs;
     * either decode step failing yields an empty list, never a throw.
     */
    fun parseHrefs(evalResult: String?): List<String> = runCatching {
        val inner: String = gson.fromJson(evalResult, String::class.java) ?: return emptyList()
        gson.fromJson(inner, Array<String>::class.java)?.toList().orEmpty()
    }.getOrDefault(emptyList())

    /**
     * Pick up to [max] result links: http(s) only, parseable host, no engine/ad-infra
     * host families, no app store, no file ([SameSiteLinks.isFile]: the second v0.10.0 end-to-end
     * test clicked a PDF result), one link per host, [isAllowed] host allow-list, [isBlocked] URL
     * denylist, position-biased toward earlier (higher-ranked) results.
     */
    fun select(
        hrefs: List<String>,
        random: Random,
        max: Int,
        isAllowed: (host: String) -> Boolean,
        isBlocked: (url: String) -> Boolean,
    ): List<String> {
        if (max <= 0) return emptyList()
        val pool = hrefs.asSequence()
            .filter { it.startsWith("https://") || it.startsWith("http://") }
            .mapNotNull { href ->
                val host = runCatching { URI(href).host }.getOrNull() ?: return@mapNotNull null
                href to host.lowercase()
            }
            .filterNot { (_, host) -> host.split('.').any { it in ENGINE_HOST_FAMILIES } }
            .filterNot { (_, host) -> isAppStore(host) }
            // Before one-per-host, so a host's PDF does not take the place of its page.
            .filterNot { (href, _) -> SameSiteLinks.isFile(href) }
            .distinctBy { (_, host) -> host }
            .filter { (_, host) -> isAllowed(host) }
            .map { (href, _) -> href }
            .filterNot(isBlocked)
            .toMutableList()

        val picked = mutableListOf<String>()
        while (picked.size < max && pool.isNotEmpty()) {
            var index = 0
            while (index < pool.size - 1 && random.nextFloat() < POSITION_ADVANCE_P) index++
            picked += pool.removeAt(index)
        }
        return picked
    }

    /** Collects up to 60 absolute http(s) anchor hrefs from the loaded document. */
    const val COLLECT_LINKS_JS =
        "(function(){var a=[];var l=document.links;" +
            "for(var i=0;i<l.length&&a.length<60;i++){var h=l[i].href;" +
            "if(h&&h.indexOf('http')===0){a.push(h);}}return JSON.stringify(a);})()"

    /**
     * Like [COLLECT_LINKS_JS], with each link's text, label and title together, at most 200
     * characters: `[{"h": href, "t": text}, ...]`. Browsing on and search clicks read it, since a
     * shop's menu often links a department by number, and only its words say what it is; a title
     * can name it where the visible text does not ("0 a 3 meses", titled "Juguetes bebé")
     * (#322 item 7).
     */
    const val COLLECT_LINKS_WITH_TEXT_JS =
        "(function(){var a=[];var l=document.links;" +
            "for(var i=0;i<l.length&&a.length<60;i++){var h=l[i].href;" +
            "if(h&&h.indexOf('http')===0){var t=[l[i].innerText,l[i].getAttribute('aria-label')," +
            "l[i].title].filter(function(x){return x;}).join(' ');" +
            "a.push({h:h,t:t.replace(/\\s+/g,' ').trim().substring(0,200)});}}" +
            "return JSON.stringify(a);})()"

    /** A link on a page and its text. */
    data class PageLink(val href: String, val text: String)

    /** Gson's view of one entry. @Keep: R8 would otherwise rename the fields in release builds. */
    @Keep
    private class RawLink(val h: String? = null, val t: String? = null)

    /** Parse the result of [COLLECT_LINKS_WITH_TEXT_JS], as [parseHrefs] does; never throws. */
    fun parseLinks(evalResult: String?): List<PageLink> = runCatching {
        val inner: String = gson.fromJson(evalResult, String::class.java) ?: return emptyList()
        gson.fromJson(inner, Array<RawLink>::class.java)?.mapNotNull { raw ->
            raw?.h?.let { PageLink(it, raw.t.orEmpty()) }
        }.orEmpty()
    }.getOrDefault(emptyList())

    /**
     * JS that CLICKS the anchor whose resolved href equals [href], rather than
     * loading the URL programmatically: a real click fires the SERP's own click
     * instrumentation (ping attributes, beacons, redirect interstitials) and produces
     * genuine navigation/referrer semantics — a direct loadUrl of a harvested href is
     * an impression with no click, which is itself a bot tell. The resulting
     * navigation still passes PhantomWebViewClient's blocklist re-gate.
     */
    fun buildClickJs(href: String): String {
        val escaped = href.replace("\\", "\\\\").replace("'", "\\'")
        return "(function(){var l=document.links;for(var i=0;i<l.length;i++){" +
            "if(l[i].href==='$escaped'){l[i].click();return 'clicked';}}return 'missing';})()"
    }
}
