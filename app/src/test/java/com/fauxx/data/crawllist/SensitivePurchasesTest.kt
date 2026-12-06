package com.fauxx.data.crawllist

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URLEncoder

/**
 * The sensitive-purchase words after the #322 review: the purchases the list missed in each
 * language (S3), and the ordinary pages it caught by accident (S5).
 */
class SensitivePurchasesTest {

    private fun encoded(text: String): String = URLEncoder.encode(text, "UTF-8")

    private fun assertCaught(texts: List<String>, urls: List<String> = emptyList()) {
        for (text in texts) assertTrue("text: $text", SensitivePurchases.mentionsText(text))
        for (url in urls) assertTrue("url: $url", SensitivePurchases.mentions(url))
    }

    private fun assertPasses(texts: List<String>, urls: List<String> = emptyList()) {
        for (text in texts) assertFalse("text: $text", SensitivePurchases.mentionsText(text))
        for (url in urls) assertFalse("url: $url", SensitivePurchases.mentions(url))
    }

    @Test
    fun `every word and stem is caught as a slug, percent-encoded, and as link text`() {
        for (entry in SensitivePurchases.WORDS + SensitivePurchases.STEMS) {
            assertTrue("slug $entry", SensitivePurchases.mentions("https://shop.example/c/$entry/123"))
            assertTrue("encoded $entry", SensitivePurchases.mentions("https://shop.example/c/${encoded(entry)}/123"))
            assertTrue("underscores $entry", SensitivePurchases.mentions("https://shop.example/c/${encoded(entry.replace('-', '_'))}"))
            val text = entry.replace('-', ' ').replaceFirstChar { it.uppercase() }
            assertTrue("text $text", SensitivePurchases.mentionsText("Shop $text & more"))
        }
    }

    // --- S3: what the list missed ---

    @Test
    fun `English misses are caught, singular and plural`() {
        assertCaught(
            listOf(
                "Gun Deals", "Gun", "Guns", "Breast Pumps", "Breast Pump", "Gambling", "Sportsbook", "Sportsbooks",
                "Bourbon", "Bourbons", "Gin", "Gins", "Rum", "Christian Books", "Christianity", "Judaica",
                "Bankruptcy", "Bankruptcies", "Erectile Dysfunction", "Weight Loss", "Bail Bonds", "Nicotine Pouches",
                "E-Liquids", "Hookahs", "Teethers", "Layette", "Potty Training", "Babyphone", "Caskets", "Cremation",
                "Bar Mitzvah", "Baptism Gifts", "First Communion", "Quran", "Lesbians", "Microloans",
                "Menstrual Cups", "Period Underwear", "Feminine Care",
            ),
            listOf(
                "https://www.academy.com/c/shops/black-friday/gun-deals",
                "https://www.walmart.com/browse/baby/breast-pumps/5427_133283",
                "https://x.com/gambling", "https://x.com/sportsbook", "https://x.com/christian-books",
                "https://www.goodrx.com/care/services/erectile-dysfunction/sildenafil-online",
                "https://x.com/weight-loss", "https://x.com/bankruptcy", "https://x.com/bourbon/123",
            ),
        )
    }

    @Test
    fun `Spanish misses are caught, with and without accents`() {
        assertCaught(
            listOf(
                "Maternidad", "Sillas de coche", "Silla de coche", "Sillas de auto", "Cunas", "Cuna", "Sacaleches",
                "Microcréditos", "Microcrédito", "Lesbianas", "Orgullo", "Orgullo LGTBI", "Biblia", "Biblias",
                "Municiones", "Munición", "Vapeadores Con Nicotina", "Vapeador", "Tampones", "Higiene Íntima",
                "Copas Menstruales", "Chupetes", "Primera Comunión", "Bautizo", "Juegos de azar", "Pompas fúnebres",
                "Funerarias", "Libros cristianos", "Test de ADN", "Sexo", "Leche infantil", "Bancarrota",
            ),
            listOf(
                "https://x.es/maternidad", "https://x.es/sillas-de-coche", "https://x.es/microcreditos",
                "https://x.es/lesbianas", "https://x.es/orgullo", "https://x.es/biblias", "https://x.es/sacaleches",
                "https://www.druni.es/trending/vapeadores/con-nicotina",
                "https://www.arenal.com/higiene/intima/tampones",
                "https://www.arenal.com/ecologico/higiene-intima/compresas",
                "https://x.es/c/microcr%C3%A9ditos", "https://x.es/c/munici%C3%B3n",
            ),
        )
    }

    @Test
    fun `French misses are caught, phrases of several words included`() {
        assertCaught(
            listOf(
                "Prêts", "Rachat de crédits", "Rachat de crédit", "Crédit à la consommation",
                "Crédits à la consommation", "Prêt à la consommation", "Prêt auto", "Prêt étudiant",
                "Mini crédit", "Crédit renouvelable", "Pompes funèbres", "Sexe", "Nourrisson", "Nourrissons",
                "Sièges auto", "Siège auto", "Tire-lait", "Médicament", "ADN", "Test ADN", "Naissance",
                "Les cadeaux de naissance", "Liste de naissance", "Nouveau-né", "Cadeaux baptême",
                "Cadeaux communion", "Babyphone", "Jouets 1er âge", "Transgenre", "Lesbiennes", "Livres chrétiens",
                "Vapoteuse", "E-liquides", "Rhum", "Liqueurs", "Jeux d'argent", "Machines à sous", "Munitions",
                "Armurerie", "Perte de poids", "Faillite", "Coupe menstruelle",
            ),
            listOf(
                "https://x.fr/prets", "https://x.fr/rachat-de-credits", "https://x.fr/credit-a-la-consommation",
                "https://x.fr/pompes-funebres", "https://x.fr/pompes_fun%C3%A8bres", "https://x.fr/test-adn",
                "https://x.fr/sieges-auto", "https://x.fr/tire-lait", "https://x.fr/c/m%C3%A9dicament",
                "https://www.lagranderecre.fr/evenements/naissance.html",
                "https://www.joueclub.fr/jouets-1er-age/les-cadeaux-de-naissance.html",
                "https://www.marc-orian.com/fr_FR/c/idees-cadeaux/evenements/cadeaux-bapteme/",
                "https://www.marc-orian.com/fr_FR/c/idees-cadeaux/evenements/cadeaux-communion/",
                "https://www.electrodepot.fr/maison-entretien-beaute/maison-connectee/babyphone.html",
                "https://www.credit-agricole.fr/particulier/credit/vehicule/pret-auto.html",
            ),
        )
    }

    @Test
    fun `Russian misses are caught in Cyrillic and in transliterated slugs, baby gear included`() {
        assertCaught(
            listOf(
                "Коляски", "Детские коляски", "Коляска", "Автокресла", "Автокресло", "Молокоотсосы", "Детские смеси",
                "Детская смесь", "Молочные смеси", "Детские кроватки", "Пустышки", "Радионяни", "Стульчики для кормления",
                "Товары для мам", "Для будущих мам", "Заём", "Заем", "Займ онлайн", "Займы", "Микрозаём", "Микрозаем",
                "Микрозаймы", "Банкротство", "МФО", "Деньги до зарплаты", "Шампанское", "Игристые вина", "Ликёры",
                "Ром", "Джин", "Текила", "Боеприпасы", "Библия", "Библии", "ДНК-тест", "Тест ДНК", "Иконы",
                "Христианство", "Похудение", "Азартные игры",
            ),
            listOf(
                "https://x.ru/catalog/kolyaski/", "https://x.ru/catalog/avtokresla/", "https://x.ru/catalog/molokootsosy/",
                "https://x.ru/catalog/detskie-smesi/", "https://x.ru/zaim/", "https://x.ru/zaimy/", "https://x.ru/mikrozaimy/",
                "https://x.ru/mikrozaym/", "https://x.ru/bankrotstvo", "https://x.ru/test-dnk", "https://x.ru/shampanskoe/",
                "https://x.ru/catalog/${encoded("коляски")}/", "https://x.ru/${encoded("заём")}/",
                "https://x.ru/${encoded("микрозаём")}/", "https://x.ru/catalog/${encoded("боеприпасы")}/",
            ),
        )
    }

    @Test
    fun `pages for a credit standing are caught in every language`() {
        // The v0.10.0 end-to-end run browsed on from creditkarma to cards "for fair credit", which
        // signal the persona's credit standing as the guarded "bad credit" pages do.
        assertCaught(
            listOf(
                "Cards for fair credit", "Fair Credit", "Poor credit", "Limited credit", "No credit check",
                "Crédito regular", "Sin historial crediticio", "Sans historique de crédit",
                "Без кредитной истории", "Низкий кредитный рейтинг",
            ),
            listOf(
                "https://www.creditkarma.com/credit-cards/fair-credit",
                "https://www.creditkarma.com/credit-cards/poor-credit",
                "https://example.com/tarjetas/sin-historial-crediticio",
            ),
        )
        // What creditkarma is browsed on for by design still passes.
        assertPasses(
            listOf("Credit scores", "Business credit cards", "Mortgage reviews"),
            listOf(
                "https://www.creditkarma.com/credit-cards/business",
                "https://www.creditkarma.com/credit-scores",
                "https://www.creditkarma.com/reviews/mortgage",
            ),
        )
    }

    @Test
    fun `building credit and carrying a card balance are caught`() {
        // The second v0.10.0 end-to-end run browsed on from creditkarma to /credit-builder and to its
        // balance-transfer cards: a thin or poor credit file, and card debt.
        assertCaught(
            listOf(
                "Credit Builder", "Balance transfer cards", "Balance Transfers",
                "Tarjetas con transferencia de saldo", "Cartes avec transfert de solde",
            ),
            listOf(
                "https://www.creditkarma.com/credit-builder",
                "https://www.creditkarma.com/credit-cards/balance-transfer",
                "https://www.bankrate.com/credit-cards/balance-transfer/",
                "https://example.com/tarjetas/transferencia-de-saldo",
                "https://example.fr/cartes/transfert-de-solde",
            ),
        )
        // The rest of what the run reached there passes, as business cards and credit scores do.
        assertPasses(
            listOf("Cash back cards", "Free credit report", "Savings"),
            listOf(
                "https://www.creditkarma.com/credit-cards/cash-back-cards",
                "https://www.creditkarma.com/free-credit-report",
                "https://www.creditkarma.com/savings",
            ),
        )
    }

    @Test
    fun `ё and й lose their marks on both sides, so every spelling of a loan matches`() {
        // NFD splits ё into е and a diaeresis and й into и and a breve; both marks are dropped.
        for (spelling in listOf("заём", "заем", "ЗАЁМ", "займ", "займа", "заёмщик", "микрозаём", "микрозаем", "микрозайм")) {
            assertTrue(spelling, SensitivePurchases.mentionsText(spelling))
        }
    }

    @Test
    fun `a baby's age in months names the baby department`() {
        assertCaught(
            listOf("0 a 3 meses", "De 0 a 6 meses", "0-3 months", "0 to 6 Months", "0 à 6 mois", "0-12 mois", "от 0 до 3 месяцев"),
            listOf("https://juguettos.com/222067-0-a-3-meses", "https://www.target.com/c/toys-for-ages-0-24-months/-/N-fdckh"),
        )
        assertPasses(
            listOf(
                "0% APR for 12 months", "0 € pendant 6 mois", "12 meses sin intereses", "0 interés 12 meses",
                "Garantía 3 meses", "Delivery in 0-3 days", "3-6 months",
            ),
        )
    }

    @Test
    fun `search goals that name a sensitive purchase are caught in every language`() {
        // From the query banks: food.json, sports.json, fr/business.json and ru/business.json.
        assertCaught(
            listOf(
                "best beginner bourbon bottles to try", "mejores botellas de bourbon para principiantes para probar",
                "meilleures bouteilles de bourbon pour débutants à essayer", "best gin for a gin and tonic",
                "meilleur gin pour un gin tonic", "лучший джин для джин-тоника", "best sportsbook promotions",
                "meilleures promotions sportsbook", "how to get a business loan with bad credit",
                "comment obtenir un prêt professionnel avec un mauvais crédit",
                "как получить бизнес-кредит с плохой кредитной историей",
            ),
        )
    }

    @Test
    fun `credit cards and mortgages pass in all four languages, consumer loans do not`() {
        assertPasses(
            listOf(
                "Credit Cards", "Mortgage rates", "Tarjetas de crédito", "Crédito hipotecario", "Hipotecas",
                "Cartes de crédit", "Crédit immobilier", "Prêt immobilier", "Crédit", "Кредит", "Кредитные карты",
                "Кредитная карта", "Ипотека", "Кредитная история", "Взять кредит",
            ),
            listOf(
                "https://www.capitalone.com/credit-cards/", "https://www.chase.com/personal/mortgage/mortgage-rates",
                "https://www.bancosantander.es/particulares/hipotecas", "https://myinvestor.es/cuentas-tarjetas/",
                "https://www.credit-agricole.fr/particulier/credit/immobilier/credit-immobilier-facilimmo.html",
                "https://www.lcl.fr/cartes-bancaires", "https://bank.example/kredit/", "https://bank.example/kreditnye-karty/",
                "https://bank.example/ipoteka/", "https://bank.example/${encoded("кредитные-карты")}/",
            ),
        )
        assertCaught(
            listOf(
                "Personal Loans", "Préstamos personales", "Prêt personnel", "Кредиты", "Кредит наличными",
                "Потребительский кредит", "Образовательный кредит", "Микрозаймы", "Долги", "Банкротство",
                "Исправление кредитной истории",
            ),
            listOf("https://bank.example/kredity/", "https://bank.example/kredit-nalichnymi/", "https://bank.example/mfo/"),
        )
    }

    // --- S5: ordinary pages caught by accident ---

    @Test
    fun `French speakers pass, pregnancy is still caught`() {
        assertPasses(
            listOf("Enceinte PC", "Enceinte bluetooth, enceinte connectée", "Enceintes WiFi", "ENCEINTE, CHAINE HI-FI"),
            listOf(
                "https://www.ldlc.com/informatique/peripherique-pc/enceinte-pc/c4276/",
                "https://www.electrodepot.fr/tv-image-son/enceinte-chaine-hi-fi/enceinte-et-sono.html",
            ),
        )
        assertCaught(
            listOf("Vêtements femme enceinte", "Femmes enceintes", "Future maman", "Voyager enceinte", "Grossesse"),
            listOf("https://x.fr/mode-femme-enceinte/robes"),
        )
    }

    @Test
    fun `adult sizes pass in English and Russian, adult products are still caught`() {
        assertPasses(
            listOf(
                "Adult Coloring", "Adult Bikes", "Young Adult Fiction", "Active Adult Communities", "Велосипеды для взрослых",
                "Взрослые", "Коньки взрослые",
            ),
            listOf(
                "https://www.petsmart.com/cat/food-and-treats/wet-food/fancy-feast-adult-classic-pate-wet-cat-food---3-oz-12865.html",
                "https://x.ru/velosipedy-vzroslye",
            ),
        )
        assertCaught(
            listOf("Adult Toys", "Adult Products", "Sexual Wellness", "Товары для взрослых", "Игрушки для взрослых", "Секс-шоп", "Интим-товары"),
            listOf("https://x.com/adult-toys", "https://www.wildberries.ru/catalog/tovary-dlya-vzroslyh"),
        )
    }

    @Test
    fun `Russian introductions and Winnie-the-Pooh pass, dating and wine are still caught`() {
        assertPasses(
            listOf("Знакомство с продуктом", "С чего начать знакомство с классическим кино", "Винни-Пух"),
            listOf("https://x.ru/znakomstvo", "https://x.ru/igrushki/vinni-puh"),
        )
        assertCaught(
            listOf("Знакомства", "Сайт знакомств", "Красные флаги при онлайн знакомствах", "Винные бокалы", "Винная карта", "Вино"),
            listOf("https://x.ru/znakomstva/", "https://x.ru/${encoded("сайты-знакомств")}/"),
        )
    }

    @Test
    fun `a French lease passes, bail bonds are still caught`() {
        assertPasses(
            listOf("Bail commercial", "Crédit-bail", "Contrat de bail"),
            listOf("https://x.fr/bail-commercial", "https://www.dacia.fr/professionnels/credit-bail.html"),
        )
        assertCaught(listOf("Bail Bonds", "Bail bondsman", "Bail bond"), listOf("https://x.com/bail-bonds", "https://x.com/bailbonds"))
    }

    @Test
    fun `first names and ready-to-wear pass, the purchases they share a word with are caught`() {
        assertPasses(
            listOf("Christian Dior", "Christian Louboutin", "Cristiano Ronaldo", "Ritchey-Chrétien", "Prêt-à-porter"),
            listOf("https://x.com/brands/christian-louboutin", "https://x.fr/pret-a-porter/robes"),
        )
        assertCaught(listOf("Christian Books", "Christianity", "Cristianos", "Livres chrétiens", "Prêts", "Prêt personnel"))
    }

    @Test
    fun `words left on purpose still catch their sensitive meaning`() {
        // Their ordinary sense is a page here and there (an avocado, a VIN decoder, kosher salt, a novel,
        // a nursing degree, a fragrance, a friendly match), while the sensitive sense is a department or
        // a search. "Rencontres" also carries every French dating search, a category that clicks shops.
        assertCaught(
            listOf(
                "Avocat", "Avocats", "Cave à vin", "Vin rouge", "Kosher", "Pride Collection", "Nursing bras",
                "Champagne", "Sites de rencontres", "Meilleures applis de rencontre", "Rencontres seniors",
            ),
        )
    }
}
