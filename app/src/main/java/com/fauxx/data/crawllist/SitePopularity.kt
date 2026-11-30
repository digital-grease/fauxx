package com.fauxx.data.crawllist

import com.google.gson.JsonParser
import kotlin.math.pow

/**
 * How popular each crawl site is on the real web (#322 item 8), from the Tranco ranks bundled in
 * `assets/site_popularity.json` (built by `scripts/build_site_popularity.py`).
 *
 * People visit a few big sites often and many small ones rarely; a stream that draws sites evenly
 * is easy to tell from a real one, since real interests follow a skewed popularity distribution
 * (Beugin and McDaniel, PETS 2024, told uniformly drawn noise topics apart 93.9% of the time). A
 * site's weight falls with its rank as a power law, `rank^-ALPHA`, with ranks above
 * [RANK_CAP] counted as [RANK_CAP] so the corpus's very biggest sites cannot swallow their
 * category, and sites not on the list counted as [UNRANKED]. A draw then holds each site to
 * [MAX_SITE_SHARE] of it ([drawWeights]): the Spanish, French and Russian lists have few sites a
 * category, and the weights alone gave one site up to 95% of a category's visits, so the same
 * few pages were loaded straight from the list many times a day. With the shipped corpus a
 * category's most popular site gets about 15% of its visits in English (median over categories)
 * and the 30% cap in the other languages, or a third where a category has only three sites.
 *
 * A site is the Tranco domain a host matched (the longest suffix on the list), so
 * `www.bbc.co.uk` and `bbc.co.uk` are one site, or the host without `www.` when none matched.
 */
class SitePopularity private constructor(private val ranks: Map<String, Int>) {

    private val siteCache = HashMap<String, String>()

    /** The site [host] belongs to; see the class KDoc. */
    @Synchronized
    fun siteOf(host: String): String = siteCache.getOrPut(host.lowercase()) {
        val labels = host.lowercase().split('.')
        (0 until labels.size - 1).map { labels.drop(it).joinToString(".") }.firstOrNull { it in ranks }
            ?: host.lowercase().removePrefix("www.")
    }

    /** The Tranco rank of [site], or null when it is not on the list. */
    fun rankOf(site: String): Int? = ranks[site]

    /** The relative weight of [site]; only ratios between sites matter. */
    fun weightOf(site: String): Double = (rankOf(site) ?: UNRANKED).coerceAtLeast(RANK_CAP).toDouble().pow(-ALPHA)

    /**
     * The share of a draw among [sites] each one gets: by [weightOf], with no site above
     * [MAX_SITE_SHARE], or above an even share when there are too few sites for that. What a
     * capped site loses goes to the others in proportion to their weights.
     */
    fun drawWeights(sites: List<String>): List<Double> = capShares(sites.map(::weightOf), MAX_SITE_SHARE)

    companion object {
        /** Power-law exponent: real traffic by rank is close to Zipf (1.0); softened for a small curated corpus. */
        const val ALPHA = 0.7

        /** Ranks above this count as this, so the biggest sites cannot dominate a category. */
        const val RANK_CAP = 100

        /** The rank given to a site not on the list: below anything on it. */
        const val UNRANKED = 2_000_000

        /** Most of a draw one site may get; see the class KDoc. */
        const val MAX_SITE_SHARE = 0.3

        /**
         * [weights] as shares summing to 1, none above [maxShare] (or `1 / size`, if larger): the
         * sites that would exceed it are fixed at it, and the rest share what is left by weight.
         */
        internal fun capShares(weights: List<Double>, maxShare: Double): List<Double> {
            if (weights.isEmpty()) return weights
            val w = weights.map { it.coerceAtLeast(0.0) }
            val cap = maxOf(maxShare, 1.0 / w.size)
            val fixed = BooleanArray(w.size)
            var scale = 0.0
            while (true) {
                val freeWeight = w.indices.filterNot { fixed[it] }.sumOf { w[it] }
                if (freeWeight <= 0.0) break
                scale = (1.0 - fixed.count { it } * cap) / freeWeight
                val over = w.indices.filter { !fixed[it] && w[it] * scale > cap }
                if (over.isEmpty()) break
                for (i in over) fixed[i] = true
            }
            return w.indices.map { if (fixed[it]) cap else w[it] * scale }
        }

        /** No ranks: every site weighs the same, the even draw from before. */
        val EVEN = SitePopularity(emptyMap())

        /** Parse the bundled asset; anything unreadable gives [EVEN]. */
        fun parse(json: String): SitePopularity = runCatching {
            val ranks = JsonParser.parseString(json).asJsonObject.getAsJsonObject("ranks")
            SitePopularity(ranks.entrySet().associate { (site, rank) -> site.lowercase() to rank.asInt })
        }.getOrDefault(EVEN)
    }
}
