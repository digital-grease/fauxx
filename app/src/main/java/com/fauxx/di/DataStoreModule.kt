package com.fauxx.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStore
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import javax.inject.Singleton
import kotlin.random.Random

/** Top-level extension property — creates a single DataStore instance for the app. */
val Context.fauxxDataStore: DataStore<Preferences> by preferencesDataStore(name = "fauxx_prefs")

/**
 * Preference keys matching all fields previously stored in EncryptedSharedPreferences.
 */
object PreferenceKeys {
    // Engine state
    val ENABLED = booleanPreferencesKey("enabled")
    val INTENSITY = stringPreferencesKey("intensity")

    // Legacy (pre-0.3.2) on/off mobile toggle. Superseded by MOBILE_INTENSITY (issue #62) but
    // still READ for lazy migration and still WRITTEN (derived) so a downgrade to an older
    // build keeps a sane setting. Never delete the key.
    val WIFI_ONLY = booleanPreferencesKey("wifi_only")

    // IntensityLevel name while on mobile data, or the literal "OFF" sentinel for "pause on
    // mobile". Absent = legacy profile, derive from WIFI_ONLY (issue #62).
    val MOBILE_INTENSITY = stringPreferencesKey("mobile_intensity")

    // IntensityLevel name to raise the Wi-Fi rate to while charging (#316), or the literal "OFF"
    // sentinel. Absent (every profile before #316) = Off, so no migration is needed.
    val CHARGING_INTENSITY = stringPreferencesKey("charging_intensity")
    // Legacy single battery threshold + "ignore it while charging" toggle. Superseded by the two
    // independent thresholds below (#216) but still READ for lazy migration, so a user who had
    // customised the old slider keeps their setting instead of being reset to the default.
    // Read-only, unlike WIFI_ONLY above, which is also written back for downgrade safety: the two
    // thresholds cannot be collapsed into one without losing information. Never delete the keys.
    val BATTERY_THRESHOLD = intPreferencesKey("battery_threshold")
    val IGNORE_BATTERY_THRESHOLD_WHILE_CHARGING =
        booleanPreferencesKey("ignore_battery_threshold_while_charging")

    // Independent battery thresholds (#216): the minimum battery level to keep running on battery
    // and while charging. Absent = legacy profile, derive from the two keys above.
    val BATTERY_THRESHOLD_BATTERY = intPreferencesKey("battery_threshold_battery")
    val BATTERY_THRESHOLD_CHARGING = intPreferencesKey("battery_threshold_charging")

    val EXCLUDED_SEARCH_ENGINES = stringSetPreferencesKey("excluded_search_engines")
    val ALLOWED_HOURS_START = intPreferencesKey("allowed_hours_start")
    val ALLOWED_HOURS_END = intPreferencesKey("allowed_hours_end")
    val LOG_RETENTION_DAYS = intPreferencesKey("log_retention_days")

    // Module toggles
    val MODULE_SEARCH = booleanPreferencesKey("module_search")
    val MODULE_AD = booleanPreferencesKey("module_ad")
    val MODULE_LOCATION = booleanPreferencesKey("module_location")
    val MODULE_FINGERPRINT = booleanPreferencesKey("module_fingerprint")
    val MODULE_COOKIE = booleanPreferencesKey("module_cookie")
    val MODULE_APPSIGNAL = booleanPreferencesKey("module_appsignal")
    val MODULE_DNS = booleanPreferencesKey("module_dns")

    // Layer toggles
    val LAYER1_ENABLED = booleanPreferencesKey("layer1_enabled")
    val LAYER2_ENABLED = booleanPreferencesKey("layer2_enabled")
    val LAYER3_ENABLED = booleanPreferencesKey("layer3_enabled")

    // Adversarial allocation stage (E4 #180). Off by default; a post-combine optimization step,
    // distinct from the L1-L3 layer toggles above.
    val ADVERSARIAL_ALLOCATION_ENABLED = booleanPreferencesKey("adversarial_allocation_enabled")

    // Per-install random seed for the generative-grammar query model (E5 #179). Generated once
    // and persisted so this install's synthetic query distribution is stable and install-unique
    // (breaking the shared-corpus fleet signature). Anonymous (a random Long), not user data.
    val QUERY_GRAMMAR_SEED = androidx.datastore.preferences.core.longPreferencesKey("query_grammar_seed")

    // Onboarding
    val ONBOARDING_COMPLETED = booleanPreferencesKey("onboarding_completed")

    // User consent for background activity
    val CONSENT_ACCEPTED = booleanPreferencesKey("consent_accepted")

    // Samsung devices: user dismissed the sleeping-apps steps on the dashboard (#335)
    val SAMSUNG_SLEEP_GUIDANCE_DISMISSED = booleanPreferencesKey("samsung_sleep_guidance_dismissed")

    /**
     * Whether Fauxx has asked for the notification permission (Android 13+). It asks once on
     * its own; after that the Dashboard's notice asks.
     */
    val NOTIFICATION_PERMISSION_ASKED = booleanPreferencesKey("notification_permission_asked")

    /** LAN sync left on by the user; the app starts it again when it opens. */
    val SYNC_ENABLED = booleanPreferencesKey("sync_enabled")

    /** The manual LAN sync peer, as "host:port" (#213). */
    val SYNC_MANUAL_PEER = stringPreferencesKey("sync_manual_peer")

    // User dismissed the "DuckDuckGo App Tracking Protection may be blocking trackers" hint (#341)
    val DDG_TRACKER_HINT_DISMISSED = booleanPreferencesKey("ddg_tracker_hint_dismissed")

    // The resume the engine is waiting on after resigning (#346): the EngineState name it paused
    // in, and the epoch ms of a time-based resume (absent for a constraint-based one). Written and
    // cleared by ResumeScheduler alongside the alarm / WorkManager job; read by the dashboard.
    val PENDING_RESUME_STATE = stringPreferencesKey("pending_resume_state")
    val PENDING_RESUME_AT = androidx.datastore.preferences.core.longPreferencesKey("pending_resume_at")

    // UI theme preference (SYSTEM / LIGHT / DARK)
    val THEME_MODE = stringPreferencesKey("theme_mode")

    // Post-reboot behavior: when true, BootReceiver posts a "tap to resume" notification
    // if the engine was enabled pre-reboot. Android 14+ blocks true FGS auto-start from
    // BOOT_COMPLETED for our FGS types; this gates the notification path only.
    val RESUME_ON_BOOT = booleanPreferencesKey("resume_on_boot")

    // Whether synthetic page loads fetch images (tracking pixels fire) or skip them to save data.
    val LOAD_IMAGES = booleanPreferencesKey("load_images")

    // Whether LOAD_IMAGES applies on mobile data too (#432). Absent = no.
    val LOAD_IMAGES_ON_MOBILE = booleanPreferencesKey("load_images_on_mobile")

    // Daily mobile data limit in MB (#432); 0 = no limit, absent = the default limit.
    val MOBILE_DATA_LIMIT_MB = intPreferencesKey("mobile_data_limit_mb")

    // Mobile data used so far (#432): the day it belongs to (LocalDate.toEpochDay) and its bytes.
    // Written by StoredMobileDataMeter; not part of the profile.
    val MOBILE_DATA_DAY = androidx.datastore.preferences.core.longPreferencesKey("mobile_data_day")
    val MOBILE_DATA_USED = androidx.datastore.preferences.core.longPreferencesKey("mobile_data_used")

    // Which synthetic pages are drawn as if on screen (#322): a PageRendering name.
    val PAGE_RENDERING = stringPreferencesKey("page_rendering")

    // Pause while Android's Battery Saver is on (#313).
    val PAUSE_ON_BATTERY_SAVER = booleanPreferencesKey("pause_on_battery_saver")

    // Custom DNS for Fauxx's own traffic (#227): mode, DoH preset id, and the user's own DoH URL.
    val DNS_MODE = stringPreferencesKey("dns_mode")
    val DOH_PROVIDER = stringPreferencesKey("doh_provider")
    val DOH_CUSTOM_URL = stringPreferencesKey("doh_custom_url")
    val DOH_CUSTOM_SERVER_IP = stringPreferencesKey("doh_custom_server_ip")
    val DOH_SKIP_CERTIFICATE_CHECK = booleanPreferencesKey("doh_skip_certificate_check")
    val DOH_PINNED_KEY = stringPreferencesKey("doh_pinned_key")
    val PLAIN_DNS_SERVER = stringPreferencesKey("plain_dns_server")
    val ROUTE_DNS_NOISE = booleanPreferencesKey("route_dns_noise")
    val PREFERRED_CUSTOM_DNS_MODE = stringPreferencesKey("preferred_custom_dns_mode")
    // Strict custom DNS (#333): never fall back to the system resolver.
    val DNS_STRICT = booleanPreferencesKey("dns_strict")

    // Issue #7: when set, the engine uses this UA for ALL synthetic traffic
    // instead of randomizing across the user_agents.json pool. Lets users match
    // the synthetic-traffic UA to their real browser so the noise blends with
    // their actual activity. Null/missing = default per-request rotation.
    /**
     * Retired in #201. The per-persona device identity (#242) owns the User-Agent now, and a
     * bare UA override could not carry the matching screen/navigator values, so it produced
     * exactly the cross-layer contradiction #168/#169 removed elsewhere. Kept only so
     * profileToPrefs can clear any stored value; remove once enough releases have passed.
     */
    val CUSTOM_USER_AGENT = stringPreferencesKey("custom_user_agent")

    // App language override. Null/missing = follow system locale (filtered to a
    // SupportedLocale, fallback EN). Otherwise a SupportedLocale.tag value: "en", "es", "fr".
    // Read by com.fauxx.locale.LocaleManager.
    val LANGUAGE_OVERRIDE = stringPreferencesKey("language_override")

    // Layer 2 import (issue #52). IMPORT_REMINDER_MUTED_UNTIL is the epoch ms after
    // which the 90-day-old-import banner is allowed to show again. Set to (now + 30
    // days) on Snooze, set to Long.MAX_VALUE on permanent-mute. 0 (default) means the
    // banner can show now if its 90-day trigger condition is met.
    val IMPORT_REMINDER_MUTED_UNTIL = androidx.datastore.preferences.core.longPreferencesKey("import_reminder_muted_until")
}

/**
 * Hilt module providing the [DataStore]<[Preferences]> singleton.
 */
@Module
@InstallIn(SingletonComponent::class)
object DataStoreModule {

    @Provides
    @Singleton
    fun provideDataStore(@ApplicationContext context: Context): DataStore<Preferences> =
        context.fauxxDataStore

    /**
     * Per-install seed for the generative-grammar query model (E5 #179), provided as a DEFERRED
     * loader so no DataStore IO runs during Hilt graph construction — which can happen on the main
     * thread in a service / ViewModel onCreate (audit fix). The blocking read-or-create resolves
     * lazily on first query generation, which runs on the engine's background dispatcher. The seed
     * is an anonymous random Long, never user data.
     */
    @Provides
    @Singleton
    fun provideQueryGrammarSeed(dataStore: DataStore<Preferences>): QueryGrammarSeed =
        QueryGrammarSeed {
            runBlocking {
                val existing = dataStore.data.first()[PreferenceKeys.QUERY_GRAMMAR_SEED]
                if (existing != null) {
                    existing
                } else {
                    val seed = Random.Default.nextLong()
                    dataStore.edit { it[PreferenceKeys.QUERY_GRAMMAR_SEED] = seed }
                    seed
                }
            }
        }
}

/**
 * Deferred per-install query-grammar seed (#179). Holds a loader rather than the value so the
 * blocking DataStore read happens lazily off the main thread (on first query generation), not at
 * Hilt injection time. Hilt-injectable without a qualifier.
 */
class QueryGrammarSeed(val load: () -> Long)
