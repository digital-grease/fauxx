package com.fauxx.data.crawllist

import com.fauxx.data.querybank.CategoryPool
import com.fauxx.locale.LocaleManager
import com.fauxx.locale.SupportedLocale
import com.fauxx.util.Clock
import com.google.gson.JsonParser
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.URI
import kotlin.random.Random

/**
 * Which sites count as shops (#322 item 7), whatever the language browsing them: a site with
 * landing pages in one language is a shop in all four, and the lead sites that are never browsed
 * on from are shops too.
 */
class ShopHostsTest {

    private val assets = File("src/main/assets")
    private val corpusByLocale = mapOf(
        SupportedLocale.EN to File(assets, "crawl_urls.json"),
        SupportedLocale.ES to File(assets, "crawl_urls/es.json"),
        SupportedLocale.FR to File(assets, "crawl_urls/fr.json"),
        SupportedLocale.RU to File(assets, "crawl_urls/ru.json"),
    )

    private class FixedClock : Clock {
        override fun currentTimeMillis() = 1_000_000_000_000L
        override fun elapsedRealtime() = 1_000_000_000_000L
    }

    private fun entries(file: File): List<CrawlEntry> =
        JsonParser.parseString(file.readText()).asJsonArray.map { it.asJsonObject }.mapNotNull { json ->
            val url = json.get("url").asString
            val host = URI(url).host ?: return@mapNotNull null
            val category = runCatching { CategoryPool.valueOf(json.get("category").asString) }.getOrNull() ?: return@mapNotNull null
            CrawlEntry(url, host, category, intent = json.get("intent")?.asInt)
        }

    private fun manager(byLocale: Map<SupportedLocale, List<CrawlEntry>>, locale: () -> SupportedLocale): CrawlListManager {
        val localeManager: LocaleManager = mockk(relaxed = true) { every { currentLocale } answers { locale() } }
        val blocklist: DomainBlocklist = mockk { every { isUrlBlocked(any()) } returns false }
        return CrawlListManager(mockk(relaxed = true), blocklist, localeManager, FixedClock(), Random(7)).apply {
            SupportedLocale.entries.forEach { replaceUrlsForTest(it, byLocale[it].orEmpty()) }
            replacePopularityForTest(SitePopularity.EVEN)
        }
    }

    @Test
    fun `a site with landing pages in one language is a shop in every language`() {
        var locale = SupportedLocale.EN
        val manager = manager(
            mapOf(
                SupportedLocale.EN to listOf(CrawlEntry("https://www.delivery.example/", "www.delivery.example", CategoryPool.FOOD)),
                SupportedLocale.FR to listOf(
                    CrawlEntry("https://www.delivery.example/fr/paris", "www.delivery.example", CategoryPool.FOOD, intent = 1406),
                ),
            ),
        ) { locale }
        for (each in SupportedLocale.entries) {
            locale = each
            assertTrue("$each", manager.isShopHost("www.delivery.example"))
            assertTrue("$each", manager.isSensitiveShopPage("https://www.delivery.example/near-me/alcohol"))
        }
        assertFalse(manager.isShopHost("news.example"))
    }

    @Test
    fun `every shipped landing page's site is a shop in every language`() {
        val byLocale = corpusByLocale.mapValues { (_, file) -> entries(file) }
        val landingHosts = byLocale.values.flatten().filter { it.isLanding }.map { URI(it.url).host }.toSet()
        assertTrue("found the shipped landing pages", landingHosts.size > 50)
        var locale = SupportedLocale.EN
        val manager = manager(byLocale) { locale }
        for (each in SupportedLocale.entries) {
            locale = each
            val missed = landingHosts.filterNot(manager::isShopHost)
            assertTrue("$each: not shops: $missed", missed.isEmpty())
        }
    }

    @Test
    fun `the sites never browsed on from are shops, listed, and matched with their subdomains`() {
        for (domain in SensitivePurchases.NO_BROWSE_ON) {
            assertTrue("$domain is not a shop", SensitivePurchases.isShop(domain))
            assertTrue(SensitivePurchases.isNoBrowseOn("www.$domain"))
            assertTrue(SensitivePurchases.isNoBrowseOn("m.$domain"))
        }
        assertFalse(SensitivePurchases.isNoBrowseOn("notgoodrx.com"))
        assertFalse(SensitivePurchases.isNoBrowseOn("www.nerdwallet.com"))
        // Lead and comparison sites are shops, so the word guard applies to their menus.
        for (host in listOf("www.lendingtree.com", "www.nerdwallet.com", "www.bankrate.com", "www.creditkarma.com", "www.ubereats.com")) {
            assertTrue(host, SensitivePurchases.isShop(host))
        }
    }
}
