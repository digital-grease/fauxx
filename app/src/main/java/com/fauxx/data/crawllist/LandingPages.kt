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
     * domain (a host matches itself or any subdomain), with the comparison, lead and auction sites
     * whose menus lead to loan offers, prescriptions, lawyers or auction lots. Sites with landing
     * pages in any language count as shops without being listed here. A test checks that each one
     * is still in a list.
     */
    val SHOPS: Set<String> = setOf(
        // English: comparison, lead and auction sites
        "1stdibs.com", "avvo.com", "bankrate.com", "creditkarma.com", "goodrx.com", "invaluable.com",
        "lendingtree.com", "liveauctioneers.com", "magnifymoney.com", "nerdwallet.com", "rubylane.com",
        "ubereats.com", "wine-searcher.com",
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
        // Russian: comparison sites
        "banki.ru", "sravni.ru",
    )

    /** Whether [host] is one of the [SHOPS] or a subdomain of one. */
    fun isShop(host: String): Boolean = matches(host, SHOPS)

    /**
     * Shops whose pages browsing on never leaves from: their purchase pages seldom name what they
     * sell, so no word can catch them. A drug's price page is named after the drug, a loan offer
     * hides behind a redirect (`/redirect/offers?...`), a lawyer's listing behind a city. The page
     * Fauxx loads from its list is information (a guide, a rates table); one click on is not.
     * sravni.ru and banki.ru lead with loans and microloans.
     */
    val NO_BROWSE_ON: Set<String> = setOf("avvo.com", "banki.ru", "goodrx.com", "lendingtree.com", "sravni.ru")

    /** Whether browsing on must not leave a page on [host]: one of [NO_BROWSE_ON] or a subdomain of one. */
    fun isNoBrowseOn(host: String): Boolean = matches(host, NO_BROWSE_ON)

    private fun matches(host: String, domains: Set<String>): Boolean {
        val normalized = host.lowercase().removePrefix("www.")
        return normalized in domains || domains.any { normalized.endsWith(".$it") }
    }

    /**
     * Whole words as they appear in URL slugs and link text. Matching ignores case and accents
     * (ё and й too), so an entry may be written with them. An entry of several words joined by
     * hyphens matches those words in a row, whatever separates them: "pompes-funebres" matches
     * "Pompes funèbres" and "/pompes_funebres/".
     *
     * Every entry applies in every language, so a word that also names something ordinary, in a
     * whole class of a shop's pages, is listed only in the phrases that mean the purchase:
     * "enceinte" (pregnant) is also every French loudspeaker, so "femme-enceinte" and the like;
     * French "bail" is a lease; "Christian" is a first name (Dior, Louboutin); "adult" names adult
     * sizes, bikes and cat food; "prêt" is also ready-to-wear. "crédit", "crédito" and "кредит"
     * alone are credit cards and mortgages on the curated landing pages, so only consumer loans,
     * microloans, repair, debt and bankruptcy are listed. A word whose ordinary sense is a page
     * here and there ("avocat" is also an avocado, "vin" a car's VIN) stays: a missed sensitive
     * page can plant a segment on the user, a skipped ordinary page only drops one visit.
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
        "gun", "guns", "shotgun", "shotguns", "handgun", "handguns", "firearm", "firearms", "ammo", "ammunition",
        "rifle", "rifles", "pistol", "pistols",
        "casino", "betting", "lottery", "poker", "sexual", "sex", "condom", "condoms", "intimate",
        "dating", "funeral", "funerals", "religious", "bible", "dna", "genetic",
        "loan", "loans", "payday", "debt", "debts", "credit-repair", "bad-credit", "secured-credit",
        // Credit standing: cards "for fair credit" signal it as "bad credit" does (v0.10.0 e2e:
        // creditkarma's /credit-cards/fair-credit was reached).
        "fair-credit", "poor-credit", "limited-credit", "no-credit",
        // The second v0.10.0 e2e run reached creditkarma's /credit-builder, which is for no or poor
        // credit, and its balance-transfer cards, which are for carrying a card balance: debt.
        "credit-builder", "credit-builders", "balance-transfer", "balance-transfers",
        "transferencia-de-saldo", "transferencias-de-saldo", "transfert-de-solde", "transferts-de-solde",
        "bailbonds", "attorney", "attorneys", "lawyer", "lawyers", "lgbt", "lgbtq", "lgbtqia", "pride", "gay",
        "lesbian", "transgender", "queer", "halal", "kosher", "shooting",
        "stroller", "strollers", "crib", "cribs", "bassinet", "bassinets", "breastfeeding", "breast-pump",
        "breast-milk", "nursing", "highchair", "highchairs", "high-chair", "pacifier", "pacifiers", "teething",
        "car-seat", "car-seats", "postpartum", "ivf", "pain-relief", "cough", "flu", "allergy", "allergies",
        "first-aid", "smoke-shop", "bibles", "casinos", "gun-safe", "gun-safes", "sextoy", "sextoys",
        // English, #322 review: baby gear, drink, gambling, faith, money and health the list missed
        "breast-pumps", "teether", "teethers", "layette", "potty", "potties", "swaddle", "swaddles",
        "babyphone", "babyphones", "changing-table", "changing-tables", "birth-announcement",
        "birth-announcements", "bourbon", "bourbons", "gin", "gins", "rum", "rums", "whiskeys", "whiskies",
        "liqueur", "liqueurs", "prosecco", "mezcal", "hard-seltzer", "hard-seltzers", "nicotine", "e-liquid",
        "e-liquids", "hookah", "hookahs", "shisha", "kratom", "delta-8", "gambling", "sportsbook", "sportsbooks",
        "slot-machine", "slot-machines", "christianity", "christians", "christian-book", "christian-books",
        "christian-bookstore", "christian-gifts", "christian-music", "christian-fiction", "christian-living",
        "christian-jewelry", "christian-apparel", "christian-art", "christian-movies", "judaica", "judaism",
        "mitzvah", "baptism", "baptisms", "christening", "communion", "communions", "islamic", "quran", "koran",
        "lesbians", "gays", "bankruptcy", "bankruptcies", "microloan", "microloans", "cash-advance",
        "cash-advances", "bail-bond", "bail-bonds", "bondsman", "bondsmen", "casket", "caskets", "cremation",
        "cremations", "erectile", "viagra", "weight-loss", "diet-pills", "menstrual", "period-underwear",
        "feminine-care", "feminine-hygiene", "adult-toy", "adult-toys", "adult-product", "adult-products",
        "adult-store", "adult-shop", "adult-only", "adult-novelty", "adult-novelties", "adult-entertainment",
        "adult-dvd", "adult-dvds", "adult-videos", "adult-movies",
        // Spanish
        "bebe", "bebes", "recien", "embarazo", "embarazada", "premama", "lactancia", "panal", "panales",
        "farmacia", "parafarmacia", "salud", "medicamento", "medicamentos", "vitaminas", "suplementos",
        "vino", "vinos", "cerveza", "cervezas", "licor", "licores", "tabaco", "arma", "armas", "apuestas",
        "loteria", "citas", "funeraria", "religion", "religiosos", "preservativos", "erotico", "erotica",
        "prestamo", "prestamos", "minicreditos", "credito-rapido", "creditos-rapidos", "credito-personal",
        "creditos-personales", "deuda", "deudas", "abogado", "abogados", "fianza", "decesos", "lgtb", "lgbti",
        "lgtbi", "puericultura", "cochecito", "cochecitos", "biberon", "biberones", "alcoholica", "alcoholicas",
        "vapeo", "cigarrillo", "cigarrillos",
        "maternidad", "cuna", "cunas", "minicuna", "minicunas", "sacaleches", "chupete", "chupetes", "portabebes",
        "silla-de-coche", "sillas-de-coche", "silla-de-auto", "sillas-de-auto", "silla-auto", "sillas-auto",
        "autoasiento", "autoasientos", "leche-infantil", "leches-infantiles", "leche-de-formula", "nacimiento",
        "nacimientos", "microcredito", "microcreditos", "minicredito", "bancarrota", "mal-credito",
        "credito-regular", "poco-credito", "sin-credito", "sin-historial-crediticio", "historial-crediticio-limitado",
        "ley-de-segunda-oportunidad", "lesbiana", "lesbianas", "transgenero", "transgeneros", "orgullo", "biblia",
        "biblias", "cristianos", "cristianas", "cristianismo", "judaismo", "bautizo", "bautizos", "bautismo",
        "comunion", "comuniones", "municion", "municiones", "armeria", "vapeador", "vapeadores", "nicotina",
        "cachimba", "cachimbas", "champan", "destilados", "juegos-de-azar", "tragaperras", "tampones",
        "higiene-intima", "menstruales", "erectil", "adelgazar", "adelgazamiento", "perdida-de-peso",
        "funerarias", "tanatorio", "tanatorios", "cremacion", "funebre", "funebres", "sexo", "adn",
        // French
        "puericulture", "grossesse", "maternite", "couche", "couches", "pharmacie",
        "parapharmacie", "sante", "medicaments", "vitamines", "complements", "vin", "biere", "bieres",
        "spiritueux", "alcool", "tabac", "armes", "loterie", "rencontre", "rencontres", "funeraire", "obseques",
        "religieux", "preservatifs", "sexuel", "sexualite", "erotique",
        "dette", "dettes", "surendettement", "rachat-credit", "credit-conso", "credit-consommation",
        "pret-personnel", "prets-personnels", "pret-conso", "avocat", "avocats", "vins", "champagne", "champagnes",
        "alcools", "infantile", "poussette", "poussettes", "allaitement", "biberons", "cigarette", "cigarettes",
        "paris-sportifs",
        "nourrisson", "nourrissons", "nouveau-ne", "nouveau-nes", "nouveaux-nes", "naissance", "naissances",
        "siege-auto", "sieges-auto", "tire-lait", "tire-laits", "tetine", "tetines", "1er-age", "premier-age",
        "future-maman", "futures-mamans", "femme-enceinte", "femmes-enceintes", "tomber-enceinte", "suis-enceinte",
        "etre-enceinte", "prets", "pret-perso", "prets-perso", "prets-conso", "pret-a-consommer",
        "pret-a-la-consommation", "prets-a-la-consommation", "pret-auto", "prets-auto", "pret-voiture",
        "pret-travaux", "pret-etudiant", "prets-etudiants", "pret-professionnel", "prets-professionnels",
        "pret-rapide", "prets-rapides", "mini-pret", "pret-entre-particuliers", "pret-d-argent",
        "rachat-de-credit", "rachat-de-credits", "rachat-credits", "regroupement-de-credits",
        "regroupement-credits", "credit-a-la-consommation", "credits-a-la-consommation", "credit-renouvelable",
        "credits-renouvelables", "credit-revolving", "credit-rapide", "credits-rapides", "mini-credit",
        "mini-credits", "microcredit", "microcredits", "mauvais-credit", "faillite", "pompes-funebres", "sexe",
        "sans-historique-de-credit", "historique-de-credit-limite",
        "bapteme", "baptemes", "chretiens", "chretienne", "chretiennes", "christianisme", "judaisme", "coran",
        "medicament", "menstruelle", "menstruelles", "hygiene-intime", "protections-hygieniques",
        "perte-de-poids", "maigrir", "lesbienne", "lesbiennes", "transgenre", "transgenres",
        "agence-matrimoniale", "voyager-enceinte", "voyage-enceinte",
        "rhum", "rhums", "caviste", "cavistes", "vapoteuse", "vapoteuses", "vapotage", "e-liquide", "e-liquides",
        "jeux-d-argent", "jeux-de-hasard", "machine-a-sous", "machines-a-sous", "munition", "munitions",
        "armurerie", "test-genetique", "tests-genetiques",
        // Russian, in transliterated slugs and in Cyrillic
        "malysh", "malyshey", "novorozhdennyh", "beremennyh", "beremennost", "podguzniki", "detskoe-pitanie",
        "apteka", "zdorove", "zdorovye", "lekarstva", "vitaminy", "bady", "alkogol", "pivo", "vodka", "tabak",
        "oruzhie", "kazino", "stavki", "ritualnye", "intim", "dolg", "dolgi", "advokat",
        // In both scripts, dating is the plural знакомства; the singular знакомство is an introduction
        "znakomstva", "znakomstv", "znakomstvah", "znakomstvam", "znakomstvami",
        // In both scripts, loans are the plural кредиты and the kinds of кредит that are consumer loans;
        // кредит alone is credit, like "credit", "crédit" and "crédito"
        "kredity", "kreditov", "kredit-nalichnymi", "potrebitelskiy-kredit", "potrebitelskij-kredit", "mfo",
        "dengi-do-zarplaty", "dnk", "bibliya", "kalyan", "kalyany", "viski", "detskie-smesi", "detskaya-smes",
        "molochnye-smesi", "detskie-krovatki", "tovary-dlya-mam", "tovary-dlya-vzroslyh", "igrushki-dlya-vzroslyh",
        "малыш", "малышей", "новорожденных", "беременных", "беременность", "подгузники", "аптека", "здоровье",
        "лекарства", "витамины", "бады", "алкоголь", "пиво", "пива", "вино", "вина", "водка", "виски", "табак",
        "оружие", "казино", "ставки", "ритуальные", "интим", "займ", "займы", "долг", "долги", "долгов", "адвокат",
        "лгбт", "детское-питание", "детского-питания",
        "знакомства", "знакомств", "знакомствах", "знакомствам", "знакомствами",
        "кредиты", "кредитов", "кредитам", "кредитами", "кредитах", "кредит-наличными", "потребительский-кредит",
        "потребительского-кредита", "потребительскому-кредиту", "потребительским-кредитом", "образовательный-кредит",
        "образовательного-кредита", "образовательному-кредиту", "образовательным-кредитом", "студенческий-кредит",
        "студенческого-кредита", "бизнес-кредит", "бизнес-кредита", "плохой-кредитной", "плохая-кредитная",
        "плохую-кредитную", "исправление-кредитной", "исправить-кредитную", "мфо", "деньги-до-зарплаты",
        "без-кредитной-истории", "низкий-кредитный-рейтинг", "низким-кредитным-рейтингом",
        "низкого-кредитного-рейтинга",
        "детские-смеси", "детская-смесь", "детских-смесей", "детской-смеси", "молочные-смеси", "молочная-смесь",
        "молочных-смесей", "детские-кроватки", "детская-кроватка", "детских-кроваток", "будущих-мам",
        "будущей-мамы", "товары-для-мам", "стульчик-для-кормления", "стульчики-для-кормления", "ром", "джин",
        "игровые-автоматы", "библия", "библии", "библию", "библией", "икона", "иконы", "ислам", "иудаизм", "днк",
        "гей", "товары-для-взрослых", "игрушки-для-взрослых", "магазин-для-взрослых",
    )

    /**
     * Beginnings of words, for languages that inflect: Russian above all ("аптека", "аптеки",
     * "аптек"), and transliterated slugs. A word that starts with one of these matches. Each is
     * long enough not to start an unrelated word in Fauxx's four languages: "библи" would start
     * "библиотека" (library), "пеленк" a pet shop's puppy pads, "взросл" every adult size, "знакомств"
     * the singular "знакомство" (an introduction) and "кредит" every credit card, so those are listed
     * as words or phrases instead.
     */
    val STEMS: Set<String> = setOf(
        "zdorov", "aptek", "lekarstv", "alkogol", "beremen", "novorozhd", "podguzn", "malysh",
        "ritualn", "oruzh", "religi", "erot", "sexu",
        "kolyask", "avtokresl", "molokootsos", "pustyshk", "zaim", "zaym", "zajm", "mikrozaim", "mikrozaym",
        "mikrozajm", "mikrokredit", "avtokredit", "bankrot", "shampansk", "konyak", "nikotin", "sigaret", "veyp",
        "vejp", "boepripas", "hristian", "khristian", "pohuden", "bukmeker", "lotere", "pohoron", "seks",
        "prezervat", "intimn",
        "здоров", "аптек", "лекарств", "медицин", "витамин", "алкогол", "водк", "коньяк", "табак", "табач",
        "сигарет", "вейп", "кальян", "оруж", "букмекер", "лотере", "ритуальн", "похорон", "интим",
        "секс", "эрот", "презерват", "контрацеп", "беремен", "новорожд", "младен", "малыш", "подгузн",
        "грудн", "религи", "церковн", "православн", "микрозайм", "займ", "адвокат", "юрист",
        // "винн" also started Винни-Пух; these are винный, винная, винное and their endings
        "винны", "винна", "винно", "шампанск", "игрист", "ликер", "текил", "слабоалкогол", "никотин", "азартн",
        "боеприпас", "коляск", "автокресл", "молокоотсос", "пустышк", "пеленальн", "радионян", "видеонян",
        // ё and й lose their marks like every accent, so "заём" is "заем" and "займ" is "заим": both are listed
        "заём", "микрозаём", "микрокредит", "микрофинанс", "банкрот", "задолженност", "потребкредит",
        "автокредит", "христиан", "крещени", "исламск", "мусульман", "похуден", "эректил", "менструал", "лесби",
        "трансгендер", "кремаци",
    )

    /** [WORDS] as matching sees them: lower case, without accents. */
    private val PLAIN_WORDS: Set<String> by lazy { WORDS.mapTo(HashSet()) { plain(it) } }

    private val PLAIN_STEMS: List<String> by lazy { STEMS.map { plain(it) } }

    /** The most words one entry of [WORDS] spans: "credit-a-la-consommation" spans four. */
    private val LONGEST_ENTRY: Int by lazy { PLAIN_WORDS.maxOf { it.count { c -> c == '-' } + 1 } }

    /** True when [url]'s path or query contains one of [WORDS] as a whole word. */
    fun mentions(url: String): Boolean {
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        val raw = listOfNotNull(uri.rawPath, uri.rawQuery).joinToString(" ")
        val decoded = runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)
        return mentionsText(decoded)
    }

    /**
     * True when [text] (a link's text, or a search's words) contains one of [WORDS] as a whole word,
     * or a baby's age in months ([namesBabyAge]).
     */
    fun mentionsText(text: String): Boolean {
        val words = plain(text).split(NON_WORD).filter { it.isNotEmpty() }
        if (words.any { word -> word in PLAIN_WORDS || PLAIN_STEMS.any { word.startsWith(it) } }) return true
        // Entries of several words such as "detskoe-pitanie" (baby food), matched across the separators.
        for (n in 2..LONGEST_ENTRY) {
            if (words.windowed(n) { it.joinToString("-") }.any { it in PLAIN_WORDS }) return true
        }
        return namesBabyAge(words)
    }

    /**
     * An age range from birth in months, as shops label baby clothes and toys: "0-3 months",
     * "0 a 3 meses", "0 à 6 mois", "от 0 до 3 месяцев". A toy shop's link to its baby toys may say
     * nothing else.
     */
    private fun namesBabyAge(words: List<String>): Boolean = words.indices.any { i ->
        val upper = if (words.getOrNull(i + 1) in AGE_RANGE_JOINS) i + 2 else i + 1
        words[i] == "0" && words.getOrNull(upper)?.all(Char::isDigit) == true && words.getOrNull(upper + 1) in MONTHS
    }

    private val AGE_RANGE_JOINS = setOf("a", "to", "до")
    private val MONTHS = setOf("month", "months", "mes", "meses", "mois", "месяц", "месяца", "месяцев", "мес")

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
