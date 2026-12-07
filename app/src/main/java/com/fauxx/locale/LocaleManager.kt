package com.fauxx.locale

import android.content.Context
import android.os.Build
import android.os.LocaleList
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import com.fauxx.di.PreferenceKeys
import com.fauxx.service.NotificationChannels
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Single source of truth for the active app locale and the locale used for synthetic
 * activity (search queries, Accept-Language headers, search-engine URL params, persona
 * regions, crawl URL set).
 *
 * Resolution order:
 *  1. User override (persisted in DataStore as [PreferenceKeys.LANGUAGE_OVERRIDE]).
 *  2. System locale, filtered through [SupportedLocale.fromLocale].
 *  3. Fallback [SupportedLocale.EN].
 *
 * The user-facing UI language and the synthetic-activity language are intentionally
 * coupled: shipping a "Spanish UI but English noise" combination would emit fr-FR /
 * en-US Accept-Language mismatches that data brokers can fingerprint as bot activity.
 * One coherent locale per install is what the spike concluded; see
 * `.devloop/spikes/multilingual-support.md`.
 *
 * Consumers (QueryBankManager, HeaderRandomizerInterceptor, etc.) should subscribe to
 * [currentLocaleFlow] so caches invalidate on locale change. Synchronous reads via
 * [currentLocale] are safe but reflect a snapshot.
 */
@Singleton
class LocaleManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dataStore: DataStore<Preferences>
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /**
     * The phone's own language as Fauxx supports it, for "System default". Read again on every
     * configuration change and after every choice made in the app, so [currentLocaleFlow] follows
     * the phone without waiting for a setting to change.
     */
    private val phoneLocale = MutableStateFlow(resolveFromSystem())

    /**
     * Reactive stream of the currently-resolved [SupportedLocale]: the user's override, or with
     * none the phone's language ([phoneLocale]). Emits when either changes.
     *
     * It used to re-read the phone's language only when the stored override changed, and from
     * `Locale.getDefault()`, which from Android 13 is Fauxx's own language while one is chosen.
     * Choosing "System default" removed the override before the system had applied the change, so
     * the old language was read back and kept: the screens turned to the phone's language while
     * the built-in searches, sites and Accept-Language stayed in the old one until some setting
     * was next changed (the v0.10.0 rc4 re-check, Russian to System default on Android 16).
     */
    val currentLocaleFlow: StateFlow<SupportedLocale> = combine(
        dataStore.data.map { prefs -> prefs[PreferenceKeys.LANGUAGE_OVERRIDE] },
        phoneLocale,
    ) { override, phone -> if (override.isNullOrBlank()) phone else SupportedLocale.fromTag(override) }
        .distinctUntilChanged()
        .stateIn(
            scope = scope,
            started = SharingStarted.Eagerly,
            initialValue = phoneLocale.value
        )

    /** Snapshot of [currentLocaleFlow]. Safe to call from non-coroutine contexts. */
    val currentLocale: SupportedLocale
        get() = currentLocaleFlow.value

    /**
     * Reactive stream of just the user-override preference (null = follow system).
     * Settings UI binds to this so the picker reflects "System default" vs an
     * explicit choice.
     */
    val userOverrideFlow: Flow<SupportedLocale?> = dataStore.data
        .map { prefs -> prefs[PreferenceKeys.LANGUAGE_OVERRIDE]?.let(SupportedLocale::fromTag) }
        .distinctUntilChanged()

    /** Serialises the app's own changes of language with [syncWithSystem]. */
    private val choiceLock = Mutex()

    init {
        // Keep AppLocale's mirror in step with DataStore, whatever changed it: the pickers, Clear
        // All Data, or an install that chose a language before the mirror existed.
        scope.launch {
            userOverrideFlow.collect { override -> mirror(override) }
        }
        // A language chosen in the system's settings while Fauxx was not running.
        scope.launch { syncWithSystem() }
    }

    /**
     * Called on a configuration change, which is how a language chosen for Fauxx in the system's
     * settings arrives while it runs.
     */
    fun onConfigurationChanged() {
        // The phone's language may have changed (Settings > System > Languages).
        phoneLocale.value = resolveFromSystem()
        scope.launch { syncWithSystem() }
    }

    /**
     * Android 13+: take in a language chosen for Fauxx in the system's settings (Settings > Apps >
     * Fauxx > Language, which the app's `localeConfig` offers). The system applies it to the
     * screens by itself, but Fauxx's own choice stayed as it was: both pickers ticked the old
     * language, the notification channels kept their old names, and the built-in searches and
     * sites stayed in the old language.
     *
     * Only a change made outside the app is taken in: the system's value is compared with the one
     * Fauxx last gave it or saw there. Otherwise Fauxx's own choice is given to the system when they
     * differ, as after an upgrade to Android 13 from a version where the choice was Fauxx's alone.
     */
    suspend fun syncWithSystem() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        choiceLock.withLock {
            val system = runCatching { systemChoice() }.getOrElse {
                Timber.w(it, "Could not read the system's language for Fauxx")
                return
            }
            val seen = seenPrefs()
            val stored = dataStore.data.first()[PreferenceKeys.LANGUAGE_OVERRIDE]
                ?.let(SupportedLocale::fromTag)
            val lastSeen = if (seen.contains(KEY_SEEN)) seen.getString(KEY_SEEN, null).orEmpty() else null
            val chosenInSystem = if (lastSeen != null) {
                system?.tag.orEmpty() != lastSeen
            } else {
                // No record yet, the first run of this version. A language the system holds and
                // Fauxx does not was chosen there; none at all is an upgrade to Android 13, where
                // the choice was Fauxx's alone.
                system != null && system != stored
            }
            if (chosenInSystem) {
                if (system != stored) {
                    Timber.i("Language chosen in the system's settings: ${system?.tag ?: "the phone's"}")
                    dataStore.edit { prefs ->
                        if (system == null) prefs.remove(PreferenceKeys.LANGUAGE_OVERRIDE)
                        else prefs[PreferenceKeys.LANGUAGE_OVERRIDE] = system.tag
                    }
                    mirror(system)
                }
                recordSeen(system)
            } else {
                if (system != stored) applyToSystem(stored)
                recordSeen(stored)
            }
        }
    }

    /**
     * The language the system holds for Fauxx, as a [SupportedLocale]; null to follow the phone,
     * also for a language Fauxx does not ship (only `adb` can set one).
     */
    @androidx.annotation.RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun systemChoice(): SupportedLocale? {
        val locales = context.getSystemService(android.app.LocaleManager::class.java)?.applicationLocales
        if (locales == null || locales.isEmpty) return null
        val language = locales[0].language.lowercase()
        return SupportedLocale.entries.firstOrNull { it.tag == language }
    }

    private fun seenPrefs() = context.getSharedPreferences(SEEN_PREFS, Context.MODE_PRIVATE)

    /** What the system now holds for Fauxx, as far as Fauxx knows. Written before returning. */
    private suspend fun recordSeen(locale: SupportedLocale?) = withContext(Dispatchers.IO) {
        seenPrefs().edit().putString(KEY_SEEN, locale?.tag.orEmpty()).commit()
    }

    /**
     * Persist a user choice and apply it, so the UI, the services and the notifications follow
     * it. Pass null to clear the override and follow the system locale.
     *
     *  - **API 33+**: the system's per-app language
     *    ([android.app.LocaleManager.setApplicationLocales]), which recreates the activity.
     *  - **API 26-32**: there is no system per-app language. [AppLocale] applies it, and
     *    [com.fauxx.ui.MainActivity] recreates itself when the mirror changes.
     */
    suspend fun setUserOverride(locale: SupportedLocale?) = choiceLock.withLock {
        dataStore.edit { prefs ->
            if (locale == null) {
                prefs.remove(PreferenceKeys.LANGUAGE_OVERRIDE)
            } else {
                prefs[PreferenceKeys.LANGUAGE_OVERRIDE] = locale.tag
            }
        }
        // Before the system recreates anything, so every new context reads the new choice.
        mirror(locale)
        // Recorded first, so the configuration change this causes is not taken for a choice made
        // in the system's settings.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) recordSeen(locale)
        applyToSystem(locale)
        phoneLocale.value = resolveFromSystem()
    }

    /**
     * Store [locale] in [AppLocale]'s mirror and, when it changed, rename the notification
     * channels that exist. The names are built in the new language explicitly: on API 33+ the
     * system applies the per-app language asynchronously.
     */
    private suspend fun mirror(locale: SupportedLocale?) {
        val changed = withContext(Dispatchers.IO) { AppLocale.store(context, locale?.tag) }
        if (changed) {
            runCatching { NotificationChannels.relabel(context, AppLocale.explicitContext(context, locale?.tag)) }
                .onFailure { Timber.w(it, "Could not rename the notification channels") }
        }
    }

    private fun applyToSystem(locale: SupportedLocale?) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val sysLocaleManager = context.getSystemService(android.app.LocaleManager::class.java)
            sysLocaleManager?.applicationLocales = if (locale == null) {
                LocaleList.getEmptyLocaleList()
            } else {
                LocaleList.forLanguageTags(locale.tag)
            }
        }
    }

    /** The phone's language as Fauxx supports it. */
    private fun resolveFromSystem(): SupportedLocale = firstSupported(phoneLocales())

    /**
     * The phone's languages, without Fauxx's own choice. From Android 13 the system applies the
     * app's language to the whole process, so `Locale.getDefault()` is Fauxx's language, not the
     * phone's; the system tells the two apart. Before Android 13 Fauxx applies its choice to its
     * own contexts only ([AppLocale]), and the process's default is the phone's.
     */
    private fun phoneLocales(): LocaleList {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching { context.getSystemService(android.app.LocaleManager::class.java)?.systemLocales }
                .onFailure { Timber.w(it, "Could not read the phone's languages") }
                .getOrNull()
                ?.takeUnless { it.isEmpty }
                ?.let { return it }
        }
        return LocaleList.getDefault()
    }
}

/**
 * The first of [locales] that Fauxx ships, as Android picks the screens' language from the phone's
 * list: with German then Spanish, the screens are Spanish, so the searches and sites are too.
 * [SupportedLocale.EN] when none is.
 */
internal fun firstSupported(locales: LocaleList): SupportedLocale {
    for (i in 0 until locales.size()) {
        val language = locales[i].language.lowercase()
        SupportedLocale.entries.firstOrNull { it.tag == language }?.let { return it }
    }
    return SupportedLocale.EN
}

/** Where [LocaleManager] keeps the language it last gave the system or saw there, Android 13+. */
private const val SEEN_PREFS = "fauxx_system_locale"
private const val KEY_SEEN = "seen"
