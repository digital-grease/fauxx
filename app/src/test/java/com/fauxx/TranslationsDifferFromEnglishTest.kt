package com.fauxx

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * No es, fr or ru string is still the English text, unless it is meant to be: a name, a number,
 * a format, or a word that is the same in that language. The end-to-end test found French
 * "Business", Russian "App Signals" and Russian titles starting with "Layer".
 */
class TranslationsDifferFromEnglishTest {

    /** Identical to English in every language: names, a URL, formats, acronyms. */
    private val sameEverywhere = setOf(
        "app_name", "notification_title", "dashboard_title", "onboarding_title", "about_privacy_url",
        "about_support_button", // Buy Me a Coffee, a service's name
        "sync_manual_ip_placeholder", "dashboard_chart_legend_entry", "dashboard_persona_subtitle",
        "targeting_custom_interest_mapped", "action_type_dns_lookup",
    )

    /** Words that are spelled the same in that language. */
    private val sameIn = mapOf(
        "es" to setOf(
            "action_type_cookie_harvest", "category_fitness", "category_legal", "region_argentina",
            "region_chile", "region_colombia", "region_quebec", "targeting_layer3_status_active",
        ),
        "fr" to setOf(
            "action_type_cookie_harvest", "category_agriculture", "category_finance", "category_fitness",
            "category_sports", "dashboard_samsung_sleep_guide", "faq_title", "help_menu_faq",
            "log_detail_type", "modules_title", "nav_modules", "onboarding_profession_title", "region_canada",
            "region_france", "settings_intensity_extreme", "settings_version_info", "about_version",
            "targeting_profile_row_profession",
        ),
        "ru" to setOf("faq_title", "help_menu_faq"),
    )

    private fun strings(dir: String): Map<String, String> {
        val text = File("src/main/res/$dir/strings.xml").readText()
        return Regex("""<string name="([^"]+)"[^>]*>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
            .findAll(text).associate { it.groupValues[1] to it.groupValues[2] }
    }

    @Test
    fun `translations are not left in English`() {
        val english = strings("values")
        val problems = mutableListOf<String>()
        for (language in listOf("es", "fr", "ru")) {
            val translated = strings("values-$language")
            for ((key, value) in translated) {
                if (english[key] != value) continue
                if (value.none { it.isLetter() }) continue
                if (key in sameEverywhere || key in sameIn.getValue(language)) continue
                problems += "$language $key = \"$value\""
            }
        }
        assertTrue("Still in English:\n" + problems.joinToString("\n"), problems.isEmpty())
    }

    @Test
    fun `no Russian string says Layer`() {
        val russian = strings("values-ru")
        val layer = russian.filterValues { Regex("""\bLayer\b""").containsMatchIn(it) }
        assertTrue("Russian strings with \"Layer\": ${layer.keys}", layer.isEmpty())
    }
}
