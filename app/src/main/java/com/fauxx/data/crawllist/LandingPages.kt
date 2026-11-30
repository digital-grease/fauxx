package com.fauxx.data.crawllist

import com.fauxx.data.querybank.CategoryPool
import com.google.gson.JsonParser
import java.net.URI
import java.net.URLDecoder
import java.text.Normalizer

/**
 * Shop pages whose purchase intent Fauxx must never plant (#322 item 7, the owner's ruling).
 *
 * Purchase-intent segments are sold, and a decoy visit attaches its segment to the real user's
 * device. So no landing page is about health or medical services, pharmacies and drugs, pregnancy,
 * births and baby products, loans, debt and credit repair, bail and attorneys, alcohol, tobacco,
 * gambling, firearms, adult products, dating, LGBTQ+ products, religion, funerals or DNA tests
 * (genetic data is health data). The curated landing pages are chosen that way, and this check
 * keeps the visits from wandering there: on a shop's site ([isShop], or any site with landing
 * pages), browsing on and search clicks skip any page whose address [mentions] one of [WORDS], or
 * whose link text does ([mentionsText]), in any of Fauxx's four languages. A shop's menus link to
 * its baby, pharmacy and wine sections from every page, often by a department number rather than
 * a word, so without it one click could undo the curation.
 *
 * Searches in the [NO_SHOP_CLICK_CATEGORIES], and searches whose words name a sensitive purchase,
 * never click a result on a shop's site at all: a product page's address seldom names its
 * department, so "best blood pressure monitor" could otherwise end on one.
 */
object SensitivePurchases {

    /**
     * The categories with no landing pages: their searches never click a result on a shop's site.
     * Their pages are views of information, which the owner's ruling allows; buying is not.
     */
    val NO_PURCHASE_CATEGORIES: Set<CategoryPool> = setOf(
        CategoryPool.MEDICAL, CategoryPool.WELLNESS_ALTERNATIVE, CategoryPool.LEGAL,
        CategoryPool.POLITICS, CategoryPool.MILITARY_DEFENSE,
    )

    /**
     * The categories whose searches never click a result on a shop's site: [NO_PURCHASE_CATEGORIES],
     * and Parenting. Parenting's landing pages are chosen by hand (toys, books), but its searches
     * are mostly about babies and pregnancy, and a stroller's or a breast pump's product page
     * seldom says so in its address.
     */
    val NO_SHOP_CLICK_CATEGORIES: Set<CategoryPool> = NO_PURCHASE_CATEGORIES + CategoryPool.PARENTING

    /**
     * Retailers and marketplaces in the editorial lists of all four languages, by registrable
     * domain (a host matches itself or any subdomain). Sites with landing pages count as shops
     * without being listed here. A test checks that each one is still in a list.
     */
    val SHOPS: Set<String> = setOf(
        // English
        "adidas.com", "amazon.com", "asos.com", "bbqguys.com", "beadaholique.com", "beautylish.com",
        "birchbox.com", "blueapron.com", "bodybuilding.com", "brambleberry.com", "candlescience.com",
        "chewy.com", "consumercrafts.com", "cricut.com", "crystalvaults.com", "doterra.com", "energymuse.com",
        "epicgames.com", "etsy.com", "everlane.com", "fatquartershop.com", "fender.com", "firemountaingems.com",
        "fitbit.com", "freshdirect.com", "gibson.com", "globalhealingcenter.com", "goop.com", "grubhub.com",
        "happyfamilyorganics.com", "healingcrystals.com", "hellofresh.com", "hm.com", "homedepot.com", "itch.io",
        "jetpens.com", "joann.com", "knitpicks.com", "levi.com", "lorealparisusa.com", "lovecrafts.com",
        "lowes.com", "michaels.com", "missouriquiltco.com", "mountainroseherbs.com", "mrporter.com",
        "musiciansfriend.com", "net-a-porter.com", "nordstrom.com", "patagonia.com", "paulaschoice.com",
        "peloton.com", "purlsoho.com", "redheart.com", "rei.com", "revzilla.com", "sephora.com",
        "silhouetteamerica.com", "ssense.com", "stitchfix.com", "sunbasket.com", "tandyleather.com",
        "thereformation.com", "thredup.com", "ties.com", "tirerack.com", "traderjoes.com",
        "urbanoutfitters.com", "webstaurantstore.com", "wholefoodsmarket.com", "yarnspirations.com",
        "youngliving.com", "zara.com",
        // Spanish
        "amazon.com.mx", "amazon.es", "beautymarket.es", "bershka.com", "bricoking.com", "decathlon.es",
        "douglas.es", "elcorteingles.es", "leroymerlin.es", "mango.com", "maquillalia.com", "massimodutti.com",
        "mercadolibre.com.ar", "mercadolibre.com.co", "mercadolibre.com.mx", "pullandbear.com", "sephora.es",
        "stradivarius.com", "zooplus.es",
        // French
        "alibaba.fr", "amazon.fr", "bonmarche.com", "brico.be", "bricodepot.fr", "castorama.fr", "cdiscount.com",
        "creavea.com", "cultura.com", "decathlon.fr", "deserres.ca", "fnac.com", "galerieslafayette.com",
        "leboncoin.fr", "leroymerlin.fr", "notino.fr", "perlesandco.com", "printemps.com", "rona.ca",
        "sephora.fr", "toutpourleloisir.com", "vinted.fr", "zalando.fr", "zooplus.fr",
        // Russian
        "4lapy.ru", "avito.ru", "goldapple.ru", "lamoda.ru", "leonardo.ru", "letu.ru", "livemaster.ru",
        "muztorg.ru", "obi.ru", "petshop.ru", "wildberries.ru",
    )

    /** Whether [host] is one of the [SHOPS] or a subdomain of one. */
    fun isShop(host: String): Boolean {
        val normalized = host.lowercase().removePrefix("www.")
        return normalized in SHOPS || SHOPS.any { normalized.endsWith(".$it") }
    }

    /**
     * Whole words as they appear in URL slugs and link text. Matching ignores case and accents,
     * so an entry may be written with them.
     */
    val WORDS: Set<String> = setOf(
        // English
        "baby", "babies", "infant", "infants", "newborn", "newborns", "toddler", "toddlers", "nursery",
        "maternity", "pregnancy", "pregnant", "prenatal", "diaper", "diapers", "nappy", "nappies",
        "pharmacy", "pharmacies", "prescription", "prescriptions", "medicine", "medicines", "medication",
        "medications", "medical", "health", "healthcare", "wellness", "vitamin", "vitamins", "supplement",
        "supplements", "fertility", "ovulation", "contraception", "contraceptive", "incontinence", "hearing",
        "cbd", "hemp", "cannabis", "vape", "vapes", "vaping", "ecig", "tobacco", "cigar", "cigars", "cigarettes",
        "wine", "wines", "beer", "beers", "spirits", "liquor", "alcohol", "whiskey", "whisky", "vodka", "tequila",
        "guns", "shotgun", "shotguns", "handgun", "handguns", "firearm", "firearms", "ammo", "ammunition", "rifle", "rifles", "pistol", "pistols",
        "casino", "betting", "lottery", "poker", "sexual", "sex", "condom", "condoms", "adult", "intimate",
        "dating", "funeral", "funerals", "religious", "bible", "dna", "genetic",
        "loan", "loans", "payday", "debt", "debts", "credit-repair", "bad-credit", "secured-credit", "bail",
        "bailbonds", "attorney", "attorneys", "lawyer", "lawyers", "lgbt", "lgbtq", "lgbtqia", "pride", "gay",
        "lesbian", "transgender", "queer", "halal", "kosher", "shooting",
        "stroller", "strollers", "crib", "cribs", "bassinet", "bassinets", "breastfeeding", "breast-pump",
        "breast-milk", "nursing", "highchair", "highchairs", "high-chair", "pacifier", "pacifiers", "teething",
        "car-seat", "car-seats", "postpartum", "ivf", "pain-relief", "cough", "flu", "allergy", "allergies",
        "first-aid", "smoke-shop", "bibles", "casinos", "gun-safe", "gun-safes", "sextoy", "sextoys",
        // Spanish
        "bebe", "bebes", "recien", "embarazo", "embarazada", "premama", "lactancia", "panal", "panales",
        "farmacia", "parafarmacia", "salud", "medicamento", "medicamentos", "vitaminas", "suplementos",
        "vino", "vinos", "cerveza", "cervezas", "licor", "licores", "tabaco", "arma", "armas", "apuestas",
        "loteria", "citas", "funeraria", "religion", "religiosos", "preservativos", "erotico", "erotica",
        "prestamo", "prestamos", "minicreditos", "credito-rapido", "creditos-rapidos", "credito-personal",
        "creditos-personales", "deuda", "deudas", "abogado", "abogados", "fianza", "decesos", "lgtb", "lgbti",
        "lgtbi", "puericultura", "cochecito", "cochecitos", "biberon", "biberones", "alcoholica", "alcoholicas",
        "vapeo", "cigarrillo", "cigarrillos",
        // French and Spanish: "crédit" and "crédito" alone are credit cards and mortgages on the
        // curated landing pages, so only consumer loans, repair and debt
        "puericulture", "grossesse", "enceinte", "maternite", "couche", "couches", "pharmacie",
        "parapharmacie", "sante", "medicaments", "vitamines", "complements", "vin", "biere", "bieres",
        "spiritueux", "alcool", "tabac", "armes", "loterie", "rencontre", "rencontres", "funeraire", "obseques",
        "religieux", "preservatifs", "sexuel", "sexualite", "erotique",
        "dette", "dettes", "surendettement", "rachat-credit", "credit-conso", "credit-consommation",
        "pret-personnel", "prets-personnels", "pret-conso", "avocat", "avocats", "vins", "champagne", "champagnes",
        "alcools", "infantile", "poussette", "poussettes", "allaitement", "biberons", "cigarette", "cigarettes",
        "paris-sportifs",
        // Russian, in transliterated slugs and in Cyrillic
        "malysh", "malyshey", "novorozhdennyh", "beremennyh", "beremennost", "podguzniki", "detskoe-pitanie",
        "apteka", "zdorove", "zdorovye", "lekarstva", "vitaminy", "bady", "alkogol", "pivo", "vodka", "tabak",
        "oruzhie", "kazino", "stavki", "znakomstva", "ritualnye", "intim",
        "kredit", "kredity", "zaym", "zaymy", "zaimy", "dolg", "dolgi", "advokat",
        "малыш", "малышей", "новорожденных", "беременных", "беременность", "подгузники", "аптека", "здоровье",
        "лекарства", "витамины", "бады", "алкоголь", "пиво", "вино", "водка", "табак", "оружие", "казино", "ставки",
        "знакомства", "ритуальные", "интим", "кредит", "кредиты", "займ", "займы", "долг", "долги", "долгов",
        "адвокат", "пиво", "пива", "вино", "вина", "виски", "казино", "ставки", "лгбт", "детское-питание",
        "детского-питания",
    )

    /**
     * Beginnings of words, for languages that inflect: Russian above all ("аптека", "аптеки",
     * "аптек"), and transliterated slugs. A word that starts with one of these matches. Each is
     * long enough not to start an unrelated word in Fauxx's four languages.
     */
    val STEMS: Set<String> = setOf(
        "zdorov", "aptek", "lekarstv", "alkogol", "beremen", "novorozhd", "podguzn", "malysh", "znakomstv",
        "ritualn", "oruzh", "religi", "erot", "sexu",
        "здоров", "аптек", "лекарств", "медицин", "витамин", "алкогол", "винн", "водк", "коньяк", "табак", "табач",
        "сигарет", "вейп", "кальян", "оруж", "букмекер", "лотере", "знакомств", "ритуальн", "похорон", "интим",
        "секс", "эрот", "взросл", "презерват", "контрацеп", "беремен", "новорожд", "младен", "малыш", "подгузн",
        "грудн", "религи", "церковн", "православн", "кредит", "микрозайм", "займ", "адвокат", "юрист",
    )

    /** [WORDS] as matching sees them: lower case, without accents. */
    private val PLAIN_WORDS: Set<String> by lazy { WORDS.mapTo(HashSet()) { plain(it) } }

    private val PLAIN_STEMS: List<String> by lazy { STEMS.map { plain(it) } }

    /** True when [url]'s path or query contains one of [WORDS] as a whole word. */
    fun mentions(url: String): Boolean {
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        val raw = listOfNotNull(uri.rawPath, uri.rawQuery).joinToString(" ")
        val decoded = runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)
        return mentionsText(decoded)
    }

    /** True when [text] (a link's text, or a search's words) contains one of [WORDS] as a whole word. */
    fun mentionsText(text: String): Boolean {
        val words = plain(text).split(NON_WORD).filter { it.isNotEmpty() }
        if (words.any { word -> word in PLAIN_WORDS || PLAIN_STEMS.any { word.startsWith(it) } }) return true
        // Two-word entries such as "detskoe-pitanie" (baby food), matched across the separator.
        return words.zipWithNext { a, b -> "$a-$b" }.any { it in PLAIN_WORDS }
    }

    /** Lower case without accents. NFD also splits й into и and a breve, so both sides go through it. */
    private fun plain(text: String): String =
        Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD).replace(COMBINING_MARKS, "")

    private val COMBINING_MARKS = Regex("\\p{Mn}+")
    private val NON_WORD = Regex("[^\\p{L}\\p{N}]+")
}

/**
 * Names for the IAB Audience Taxonomy 1.1 purchase-intent nodes the landing pages are tagged with
 * (#322 item 7), from `assets/purchase_intents.json`, built by `scripts/build_purchase_intents.py`.
 * Segments are bought and sold by these nodes, so the log names the one each visit targets.
 */
class PurchaseIntents private constructor(private val names: Map<Int, String>) {

    /** "Sporting Goods > Camping and Hiking (IAB 1625)", or "IAB 1625" for an unknown node. */
    fun describe(id: Int): String = names[id]?.let { "$it (IAB $id)" } ?: "IAB $id"

    /** Whether [id] is a known node. */
    operator fun contains(id: Int): Boolean = id in names

    companion object {
        const val ASSET_PATH = "purchase_intents.json"

        /** No names: every node is described by its id. */
        val UNNAMED = PurchaseIntents(emptyMap())

        /** Parse the asset's `nodes`; anything unreadable gives [UNNAMED]. */
        fun parse(json: String): PurchaseIntents = runCatching {
            val nodes = JsonParser.parseString(json).asJsonObject.getAsJsonObject("nodes")
            PurchaseIntents(nodes.entrySet().associate { (id, node) -> id.toInt() to node.asJsonObject.get("name").asString })
        }.getOrDefault(UNNAMED)
    }
}
