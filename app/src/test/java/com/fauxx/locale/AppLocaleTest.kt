package com.fauxx.locale

import android.app.Application
import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ApplicationProvider
import com.fauxx.R
import com.fauxx.di.PreferenceKeys
import com.fauxx.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * The language chosen in the app on Android 8-12, where the system has no per-app language.
 *
 * The end-to-end test found that choosing Spanish on Android 8.0 and 12 changed nothing:
 * AppCompat's backport stores and applies the choice only for an AppCompatActivity, and
 * MainActivity is a ComponentActivity. [AppLocale] now applies it, and these tests fail with it
 * taken out (MainActivity reading English, the mirror never written).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32], application = Application::class)
class AppLocaleTest {

    private val app: Context = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        app.getSharedPreferences("fauxx_app_locale", Context.MODE_PRIVATE).edit().clear().commit()
        AppLocale.resetForTest()
    }

    @After
    fun tearDown() {
        AppLocale.resetForTest()
    }

    @Test
    fun `with nothing chosen the app follows the phone`() {
        assertNull(AppLocale.load(app))
        assertSame(app, AppLocale.wrap(app))
        assertEquals("Settings", AppLocale.localizedContext(app).getString(R.string.nav_settings))
    }

    @Test
    fun `a stored choice localizes the activity and text built outside it`() {
        assertTrue(AppLocale.store(app, "es"))

        assertEquals("Ajustes", AppLocale.wrap(app).getString(R.string.nav_settings))
        assertEquals("Ajustes", AppLocale.localizedContext(app).getString(R.string.nav_settings))
    }

    @Test
    fun `the application keeps its own resources`() {
        // A FauxxApp.getResources() serving localized resources crashed Android 8 at start once a
        // language was chosen: WebView adds its package to the base AssetManager, then looks it
        // up through the application's resources ("Package not found: com.android.chrome").
        val declared = com.fauxx.FauxxApp::class.java.declaredMethods.map { it.name }
        assertFalse("FauxxApp must not override getResources", "getResources" in declared)
        assertFalse("FauxxApp must not override getAssets", "getAssets" in declared)
    }

    @Test
    fun `MainActivity reads its strings in the chosen language`() {
        AppLocale.store(app, "es")
        // Built, not created: attachBaseContext runs, onCreate (and its Hilt injection) does not.
        val activity = Robolectric.buildActivity(MainActivity::class.java).get()

        assertEquals("Ajustes", activity.getString(R.string.nav_settings))
        assertEquals("es", activity.resources.configuration.locales[0].language)
    }

    @Test
    fun `the choice survives a process restart`() {
        AppLocale.store(app, "fr")
        AppLocale.resetForTest()

        assertEquals("fr", AppLocale.load(app))
        assertEquals("Paramètres", AppLocale.wrap(app).getString(R.string.nav_settings))
    }

    @Test
    fun `storing reports only real changes, and null clears the choice`() {
        assertTrue(AppLocale.store(app, "ru"))
        assertFalse(AppLocale.store(app, "ru"))
        assertTrue(AppLocale.store(app, null))
        assertNull(AppLocale.tag.value)
        AppLocale.resetForTest()
        assertNull(AppLocale.load(app))
    }

    @Test
    fun `only the locale is overridden`() {
        AppLocale.store(app, "es")
        val base = app.resources.configuration
        val wrapped = AppLocale.wrap(app).resources.configuration

        assertEquals(base.uiMode, wrapped.uiMode)
        assertEquals(base.fontScale, wrapped.fontScale, 0f)
        assertEquals(base.densityDpi, wrapped.densityDpi)
    }

    @Test
    fun `LocaleManager keeps the mirror in step with DataStore`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val file = File(app.filesDir, "locale-test-${System.nanoTime()}.preferences_pb")
            val dataStore = PreferenceDataStoreFactory.create(scope = scope) { file }
            val manager = LocaleManager(app, dataStore)

            // The picker: stored before setUserOverride returns, so a recreate reads it.
            manager.setUserOverride(SupportedLocale.ES)
            assertEquals("es", AppLocale.tag.value)

            // Anything else that changes DataStore, such as Clear All Data.
            dataStore.edit { it.remove(PreferenceKeys.LANGUAGE_OVERRIDE) }
            withTimeout(5_000) { AppLocale.tag.first { it == null } }

            // An install that chose a language before the mirror existed.
            dataStore.edit { it[PreferenceKeys.LANGUAGE_OVERRIDE] = "fr" }
            withTimeout(5_000) { AppLocale.tag.first { it == "fr" } }
            Unit
        } finally {
            scope.cancel()
        }
    }
}

/** From Android 13 the system applies the per-app language; Fauxx leaves it alone. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AppLocaleSystemTest {

    private val app: Context = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        app.getSharedPreferences("fauxx_app_locale", Context.MODE_PRIVATE).edit().clear().commit()
        AppLocale.resetForTest()
    }

    @After
    fun tearDown() {
        AppLocale.resetForTest()
    }

    @Test
    fun `nothing is wrapped from Android 13`() {
        AppLocale.store(app, "es")

        assertSame(app, AppLocale.wrap(app))
        assertSame(app, AppLocale.localizedContext(app))
    }

    @Test
    fun `an explicit context still builds text in a given language`() {
        assertEquals("Ajustes", AppLocale.explicitContext(app, "es").getString(R.string.nav_settings))
    }
}
