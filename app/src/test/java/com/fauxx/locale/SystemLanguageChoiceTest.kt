package com.fauxx.locale

import android.app.Application
import android.content.Context
import android.os.LocaleList
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ApplicationProvider
import com.fauxx.di.PreferenceKeys
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Android 13+: a language chosen for Fauxx in the system's settings (Settings > Apps > Fauxx >
 * Language). The second v0.10.0 end-to-end test set Spanish there with Russian chosen in the app:
 * the screens turned Spanish, but both pickers still ticked Russian, the notification channels kept
 * their Russian names, and the built-in searches and sites stayed Russian.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SystemLanguageChoiceTest {

    private val app: Context = ApplicationProvider.getApplicationContext()
    private val system get() = app.getSystemService(android.app.LocaleManager::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var dataStore: DataStore<Preferences>
    private lateinit var manager: LocaleManager

    @Before
    fun setUp() {
        for (prefs in listOf("fauxx_app_locale", "fauxx_system_locale")) {
            app.getSharedPreferences(prefs, Context.MODE_PRIVATE).edit().clear().commit()
        }
        AppLocale.resetForTest()
        system.applicationLocales = LocaleList.getEmptyLocaleList()
        val file = File(app.filesDir, "system-language-${System.nanoTime()}.preferences_pb")
        dataStore = PreferenceDataStoreFactory.create(scope = scope) { file }
    }

    @After
    fun tearDown() {
        scope.cancel()
        AppLocale.resetForTest()
    }

    private fun start() { manager = LocaleManager(app, dataStore) }

    private suspend fun stored() = dataStore.data.first()[PreferenceKeys.LANGUAGE_OVERRIDE]

    @Test
    fun `a language chosen in the system's settings becomes Fauxx's own`() = runBlocking {
        start()
        manager.setUserOverride(SupportedLocale.RU)

        system.applicationLocales = LocaleList.forLanguageTags("es-ES")
        manager.syncWithSystem()

        assertEquals("es", stored())
        // The pickers, the built-in searches and sites, and the channels' names follow these.
        withTimeout(5_000) { manager.currentLocaleFlow.first { it == SupportedLocale.ES } }
        assertEquals("es", AppLocale.tag.value)
    }

    @Test
    fun `following the phone, chosen in the system's settings, clears Fauxx's choice`() = runBlocking {
        start()
        manager.setUserOverride(SupportedLocale.RU)

        system.applicationLocales = LocaleList.getEmptyLocaleList()
        manager.syncWithSystem()

        assertNull(stored())
        assertNull(AppLocale.tag.value)
    }

    @Test
    fun `the app's own choice is not undone by the configuration change it causes`() = runBlocking {
        start()
        manager.setUserOverride(SupportedLocale.FR)
        manager.syncWithSystem()

        assertEquals("fr", stored())
        assertEquals("fr", system.applicationLocales.toLanguageTags())
    }

    @Test
    fun `after an upgrade to Android 13 the language chosen in the app is given to the system`() = runBlocking {
        // Chosen on Android 12, where the choice was Fauxx's alone and the system holds none.
        dataStore.edit { it[PreferenceKeys.LANGUAGE_OVERRIDE] = "ru" }
        start()
        manager.syncWithSystem()

        assertEquals("ru", stored())
        assertEquals("ru", system.applicationLocales.toLanguageTags())
    }

    @Test
    fun `a language chosen in the system's settings before this version is taken in on its first run`() = runBlocking {
        dataStore.edit { it[PreferenceKeys.LANGUAGE_OVERRIDE] = "ru" }
        system.applicationLocales = LocaleList.forLanguageTags("fr")
        start()
        manager.syncWithSystem()

        assertEquals("fr", stored())
    }
}
