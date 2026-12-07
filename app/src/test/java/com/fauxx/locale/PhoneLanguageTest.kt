package com.fauxx.locale

import android.app.Application
import android.content.Context
import android.os.LocaleList
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.Locale

/**
 * "System default": the engine's language (built-in searches, sites, Accept-Language) follows the
 * phone's. The v0.10.0 rc4 re-check chose System default in the app's picker with the app in
 * Russian on Android 16: the screens turned English, but the searches stayed Russian until some
 * setting was next changed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PhoneLanguageTest {

    private val app: Context = ApplicationProvider.getApplicationContext()
    private val system get() = app.getSystemService(android.app.LocaleManager::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val processDefault = Locale.getDefault()
    private lateinit var dataStore: DataStore<Preferences>
    private lateinit var manager: LocaleManager

    @Before
    fun setUp() {
        for (prefs in listOf("fauxx_app_locale", "fauxx_system_locale")) {
            app.getSharedPreferences(prefs, Context.MODE_PRIVATE).edit().clear().commit()
        }
        AppLocale.resetForTest()
        system.applicationLocales = LocaleList.getEmptyLocaleList()
        val file = File(app.filesDir, "phone-language-${System.nanoTime()}.preferences_pb")
        dataStore = PreferenceDataStoreFactory.create(scope = scope) { file }
        manager = LocaleManager(app, dataStore)
    }

    @After
    fun tearDown() {
        scope.cancel()
        AppLocale.resetForTest()
        Locale.setDefault(processDefault)
    }

    @Test
    fun `choosing System default follows the phone at once, not the language just left`() = runBlocking {
        manager.setUserOverride(SupportedLocale.RU)
        withTimeout(5_000) { manager.currentLocaleFlow.first { it == SupportedLocale.RU } }
        // From Android 13 the system applies the app's language to the whole process, so its
        // default is Russian until the system has applied the next choice.
        Locale.setDefault(Locale.forLanguageTag("ru-RU"))

        manager.setUserOverride(null)

        // The phone is English (Robolectric's system configuration).
        withTimeout(5_000) { manager.currentLocaleFlow.first { it == SupportedLocale.EN } }
        assertEquals(SupportedLocale.EN, manager.currentLocale)
    }

    @Test
    fun `on System default, a change of the phone's language is followed`() = runBlocking {
        withTimeout(5_000) { manager.currentLocaleFlow.first { it == SupportedLocale.EN } }

        RuntimeEnvironment.setQualifiers("es-rES")
        manager.onConfigurationChanged()

        withTimeout(5_000) { manager.currentLocaleFlow.first { it == SupportedLocale.ES } }
        assertEquals(SupportedLocale.ES, manager.currentLocale)
    }

    @Test
    fun `an override is kept whatever the phone's language`() = runBlocking {
        manager.setUserOverride(SupportedLocale.FR)
        withTimeout(5_000) { manager.currentLocaleFlow.first { it == SupportedLocale.FR } }

        RuntimeEnvironment.setQualifiers("ru-rRU")
        manager.onConfigurationChanged()

        assertEquals(SupportedLocale.FR, manager.currentLocale)
    }

    @Test
    fun `the first language the phone lists that Fauxx ships is the one used`() {
        assertEquals(SupportedLocale.ES, firstSupported(LocaleList.forLanguageTags("de-DE,es-ES")))
        assertEquals(SupportedLocale.FR, firstSupported(LocaleList.forLanguageTags("fr-CA,en-US")))
        assertEquals(SupportedLocale.EN, firstSupported(LocaleList.forLanguageTags("de-DE,ja-JP")))
        assertEquals(SupportedLocale.EN, firstSupported(LocaleList.getEmptyLocaleList()))
    }
}
