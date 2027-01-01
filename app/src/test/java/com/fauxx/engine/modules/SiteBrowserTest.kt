package com.fauxx.engine.modules

import android.webkit.ValueCallback
import android.webkit.WebView
import com.fauxx.data.crawllist.CrawlListManager
import com.fauxx.data.crawllist.DomainBlocklist
import com.fauxx.data.crawllist.SitePopularity
import com.fauxx.data.model.PoisonProfile
import com.fauxx.data.querybank.QueryBlocklist
import com.fauxx.engine.MobileDataMeter
import com.fauxx.engine.PoisonProfileRepository
import com.fauxx.engine.scheduling.SessionHabits
import com.fauxx.engine.scheduling.SessionHabitsSource
import com.fauxx.engine.webview.PhantomWebViewPool
import com.fauxx.locale.LocaleManager
import com.fauxx.locale.SupportedLocale
import com.fauxx.support.FakeMobileDataMeter
import com.fauxx.util.Clock
import com.google.gson.Gson
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.random.Random

/**
 * Where browsing on may go (#322 items 2 and 7): never from a site whose purchase pages no word can
 * catch, never on past a redirect to another site, and never into a link whose text buys
 * something. Drives the real [SiteBrowser] over a WebView that serves a small site.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class SiteBrowserTest {

    private val dispatcher = StandardTestDispatcher()
    private val scope = TestScope(dispatcher)

    /** Each page's links, as (address, text); a click lands on the address, or where it redirects. */
    private val site = mutableMapOf<String, List<Pair<String, String>>>()
    private val redirects = mutableMapOf<String, String>()
    private val clicked = mutableListOf<String>()
    private var current: String? = null

    private val webView: WebView by lazy {
        object : WebView(RuntimeEnvironment.getApplication()) {
            override fun getUrl(): String? = current

            override fun evaluateJavascript(script: String, resultCallback: ValueCallback<String>?) {
                if (script == SerpLinkSelector.COLLECT_LINKS_WITH_TEXT_JS) {
                    val links = site[current].orEmpty().map { (h, t) -> mapOf("h" to h, "t" to t) }
                    resultCallback?.onReceiveValue(Gson().toJson(Gson().toJson(links)))
                    return
                }
                val target = site[current].orEmpty().map { it.first }
                    .firstOrNull { SerpLinkSelector.buildClickJs(it) == script }
                if (target == null) {
                    resultCallback?.onReceiveValue("\"missing\"")
                    return
                }
                clicked += target
                current = redirects[target] ?: target
                resultCallback?.onReceiveValue("\"clicked\"")
            }
        }
    }

    private val pool: PhantomWebViewPool = mockk(relaxed = true) {
        every { lastLoadFailure(any()) } returns null
    }
    private val blocklist: DomainBlocklist = mockk(relaxed = true) {
        every { isUrlBlocked(any()) } returns false
    }
    private val queryBlocklist: QueryBlocklist = mockk(relaxed = true) {
        every { isBlockedInAnyLocale(any()) } returns false
    }
    private val profileRepo: PoisonProfileRepository = mockk {
        every { getProfile() } returns PoisonProfile()
    }
    private val clock = object : Clock {
        override fun currentTimeMillis(): Long = dispatcher.scheduler.currentTime
        override fun elapsedRealtime(): Long = dispatcher.scheduler.currentTime
    }

    /** A real crawl list with no pages: none of the test sites is a shop. */
    private val crawlListManager: CrawlListManager by lazy {
        val localeManager: LocaleManager = mockk(relaxed = true) { every { currentLocale } returns SupportedLocale.EN }
        CrawlListManager(mockk(relaxed = true), blocklist, localeManager, clock, Random(3)).apply {
            SupportedLocale.entries.forEach { replaceUrlsForTest(it, emptyList()) }
            replacePopularityForTest(SitePopularity.EVEN)
        }
    }

    /** A persona that always browses on, as far as the tier allows. */
    private val habits = SessionHabitsSource { SessionHabits.DEFAULT.copy(browseChance = 1.0, browseMean = 50.0) }

    private fun browser(mobileData: MobileDataMeter = MobileDataMeter.NONE) = SiteBrowser(
        pool, crawlListManager, blocklist, queryBlocklist, profileRepo, habits, clock, Random(7), mobileData,
    )

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `a site whose purchase pages no word can catch is never browsed on from`() = scope.runTest {
        current = "https://www.goodrx.com/conditions"
        site[current!!] = listOf("https://www.goodrx.com/sildenafil" to "Sildenafil")

        assertEquals(0, browser().browseOn(webView, sinceLoadMs = 10_000))
        assertTrue(clicked.isEmpty())
    }

    @Test
    fun `browsing on stops when a click is redirected to another site`() = scope.runTest {
        val start = "https://news.example.com/"
        current = start
        site[start] = listOf("https://news.example.com/offers" to "Offers")
        redirects["https://news.example.com/offers"] = "https://lender.example.net/apply"
        site["https://lender.example.net/apply"] = listOf("https://lender.example.net/apply/step-2" to "Continue")

        val followed = browser().browseOn(webView, sinceLoadMs = 10_000)

        assertEquals(1, followed)
        assertEquals(listOf("https://news.example.com/offers"), clicked)
    }

    @Test
    fun `a link whose text puts something in the cart is never followed`() = scope.runTest {
        val start = "https://shop.example.com/products/kettle"
        current = start
        site[start] = listOf(
            "https://shop.example.com/products/kettle?variant=2" to "Add to Cart",
            "https://shop.example.com/products/kettle?variant=3" to "Ajouter au panier",
            "https://shop.example.com/p/123" to "В корзину",
        )

        assertEquals(0, browser().browseOn(webView, sinceLoadMs = 10_000))
        assertTrue(clicked.isEmpty())
    }

    @Test
    fun `browsing on stops at the page that uses up the day's mobile data`() = scope.runTest {
        // One visit can be several pages of a few megabytes, so a small limit cannot wait for the
        // engine's check after the whole visit (#432).
        val pages = (0..4).map { "https://news.example.com/world/story-$it" }
        current = pages[0]
        pages.zipWithNext().forEach { (page, next) -> site[page] = listOf(next to "Next story") }
        val meter = FakeMobileDataMeter(used = 99 * MobileDataMeter.BYTES_PER_MB)
        every { pool.clearLoadError(any()) } answers { meter.used += 2 * MobileDataMeter.BYTES_PER_MB }

        assertEquals("the default limit is 100 MB", 1, browser(meter).browseOn(webView, sinceLoadMs = 10_000))

        clicked.clear()
        current = pages[0]
        meter.onMobileData = false
        assertTrue("not on Wi-Fi", browser(meter).browseOn(webView, sinceLoadMs = 10_000) > 1)
    }

    @Test
    fun `an ordinary site is still browsed on`() = scope.runTest {
        val start = "https://news.example.com/"
        current = start
        site[start] = listOf("https://news.example.com/world/story-1" to "A story")
        site["https://news.example.com/world/story-1"] = listOf("https://news.example.com/world/story-2" to "Another")

        assertTrue(browser().browseOn(webView, sinceLoadMs = 10_000) >= 1)
        assertEquals("https://news.example.com/world/story-1", clicked.first())
    }
}
