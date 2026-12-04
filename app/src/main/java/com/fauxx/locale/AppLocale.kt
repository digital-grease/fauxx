package com.fauxx.locale

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

/**
 * The language chosen in the app, applied by Fauxx itself where Android does not apply it.
 *
 * From Android 13 the system keeps a per-app language and applies it to the whole process, so
 * [LocaleManager] hands the choice to the system. Before Android 13 there is no such thing:
 * AppCompat's backport only works for an `AppCompatActivity` (MainActivity is a
 * `ComponentActivity`), so the choice was never stored or applied, and the app, its services
 * and its notifications stayed in the phone's language. Fauxx now applies it on Android 8-12:
 * MainActivity wraps its base context ([wrap]), and everything that builds text outside an
 * activity (notifications, channels, view-model messages) reads it through [localizedContext].
 * The application's own resources stay as they are; see FauxxApp.attachBaseContext for why.
 *
 * The choice lives in DataStore (`LANGUAGE_OVERRIDE`), which can only be read by suspending.
 * `attachBaseContext` cannot suspend, so this keeps a mirror in a small SharedPreferences file,
 * written whenever the DataStore value changes ([LocaleManager] keeps the two in step), and an
 * in-memory copy read once per process.
 */
object AppLocale {

    private const val PREFS = "fauxx_app_locale"
    private const val KEY_TAG = "override_tag"

    private val _tag = MutableStateFlow<String?>(null)

    /**
     * The chosen language as a [SupportedLocale] tag, or null to follow the system. Valid after
     * [load]; MainActivity recreates itself when it changes.
     */
    val tag: StateFlow<String?> = _tag.asStateFlow()

    @Volatile
    private var loaded = false

    /**
     * The application's localized context for one tag, so it is not rebuilt on every call. Only
     * ever holds the application's own base context, never an activity's.
     */
    @Volatile
    private var cache: Triple<Context, String, Context>? = null

    /** Read the stored choice, once per process. Cheap after the first call. */
    fun load(context: Context): String? {
        if (!loaded) {
            synchronized(this) {
                if (!loaded) {
                    _tag.value = prefs(context).getString(KEY_TAG, null)
                    loaded = true
                }
            }
        }
        return _tag.value
    }

    /**
     * Store [tag] (null to follow the system). Writes to disk before returning, so a recreated
     * activity reads the new value; call it off the main thread. Returns true if it changed.
     */
    fun store(context: Context, tag: String?): Boolean {
        synchronized(this) {
            load(context)
            if (_tag.value == tag) return false
            val editor = prefs(context).edit()
            if (tag == null) editor.remove(KEY_TAG) else editor.putString(KEY_TAG, tag)
            editor.commit()
            _tag.value = tag
            return true
        }
    }

    /**
     * [base] with the chosen language, below Android 13 only. From Android 13, or with no
     * choice made, [base] itself: the system has already applied the right language.
     */
    fun wrap(base: Context): Context {
        if (systemHandlesIt()) return base
        val tag = load(base) ?: return base
        // Not cached: the activity's base context holds the activity.
        return base.createConfigurationContext(localeOnly(tag))
    }

    /**
     * A context whose resources are in the app's language, for text built outside an activity:
     * notifications, notification channels, toasts. It works from any context a receiver,
     * service or worker is given, and does not depend on FauxxApp.
     */
    fun localizedContext(context: Context): Context {
        val app = context.applicationContext ?: context
        if (systemHandlesIt()) return app
        val tag = load(app) ?: return app
        // The application's base context, so every caller shares one cache entry.
        val base = (app as? ContextWrapper)?.baseContext ?: app
        return applicationLocalized(base, tag)
    }

    /**
     * A context in the language [tag] (null: the phone's own), on every API level. For text
     * built right after the user changes the language, before the system has caught up.
     */
    fun explicitContext(context: Context, tag: String?): Context {
        val app = context.applicationContext ?: context
        val override = Configuration()
        if (tag != null) {
            override.setLocales(LocaleList(Locale.forLanguageTag(tag)))
        } else {
            override.setLocales(Resources.getSystem().configuration.locales)
        }
        return app.createConfigurationContext(override)
    }

    private fun applicationLocalized(base: Context, tag: String): Context {
        cache?.let { (cachedBase, cachedTag, localized) ->
            if (cachedBase === base && cachedTag == tag) return localized
        }
        val localized = base.createConfigurationContext(localeOnly(tag))
        cache = Triple(base, tag, localized)
        return localized
    }

    /**
     * A configuration that overrides only the locale, so every other field (night mode, font
     * scale, density) keeps following the system.
     */
    private fun localeOnly(tag: String) =
        Configuration().apply { setLocales(LocaleList(Locale.forLanguageTag(tag))) }

    private fun systemHandlesIt() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Forget the in-memory copy, so a test can start from the stored value. */
    internal fun resetForTest() {
        synchronized(this) {
            loaded = false
            cache = null
            _tag.value = null
        }
    }
}
