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
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.util.Locale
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
     * Reactive stream of the currently-resolved [SupportedLocale]. Emits whenever the
     * persisted user override changes. Re-evaluates the system-locale fallback on every
     * emission, so a user who changes phone language and then toggles any setting will
     * see the new system locale picked up.
     *
     * For real-time response to system locale changes while the app is foregrounded,
     * the hosting `Activity` is recreated by Android on configuration change; the new
     * `LocaleManager` lookups will see the updated system locale.
     */
    val currentLocaleFlow: StateFlow<SupportedLocale> = dataStore.data
        .map { prefs -> resolve(prefs[PreferenceKeys.LANGUAGE_OVERRIDE]) }
        .distinctUntilChanged()
        .stateIn(
            scope = scope,
            started = SharingStarted.Eagerly,
            initialValue = resolveFromSystem()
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

    init {
        // Keep AppLocale's mirror in step with DataStore, whatever changed it: the pickers, Clear
        // All Data, or an install that chose a language before the mirror existed.
        scope.launch {
            userOverrideFlow.collect { override -> mirror(override) }
        }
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
    suspend fun setUserOverride(locale: SupportedLocale?) {
        dataStore.edit { prefs ->
            if (locale == null) {
                prefs.remove(PreferenceKeys.LANGUAGE_OVERRIDE)
            } else {
                prefs[PreferenceKeys.LANGUAGE_OVERRIDE] = locale.tag
            }
        }
        // Before the system recreates anything, so every new context reads the new choice.
        mirror(locale)
        applyToSystem(locale)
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

    private fun resolve(overrideTag: String?): SupportedLocale =
        if (overrideTag.isNullOrBlank()) resolveFromSystem()
        else SupportedLocale.fromTag(overrideTag)

    private fun resolveFromSystem(): SupportedLocale =
        SupportedLocale.fromLocale(Locale.getDefault())
}
