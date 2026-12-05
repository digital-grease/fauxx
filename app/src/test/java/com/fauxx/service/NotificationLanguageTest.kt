package com.fauxx.service

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.fauxx.R
import com.fauxx.engine.EngineState
import com.fauxx.locale.AppLocale
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Every notification and notification channel is in the app's language.
 *
 * The end-to-end test found all of them in English, in every language: the text was written
 * into the code, and below Android 13 a receiver's or service's context is in the phone's
 * language anyway. The app here is set to Spanish on Android 12L, where only Fauxx applies it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32], application = Application::class)
class NotificationLanguageTest {

    private val app: Context = ApplicationProvider.getApplicationContext()
    private val manager = app.getSystemService(NotificationManager::class.java)
    private val anyIntent: PendingIntent =
        PendingIntent.getBroadcast(app, 0, Intent("test"), PendingIntent.FLAG_IMMUTABLE)

    @Before
    fun setUp() {
        app.getSharedPreferences("fauxx_app_locale", Context.MODE_PRIVATE).edit().clear().commit()
        AppLocale.resetForTest()
        AppLocale.store(app, "es")
    }

    @After
    fun tearDown() {
        AppLocale.resetForTest()
    }

    private fun Notification.title() = extras.getCharSequence(Notification.EXTRA_TITLE).toString()
    private fun Notification.text() = extras.getCharSequence(Notification.EXTRA_TEXT).toString()
    private fun Notification.actionTitles() = actions.map { it.title.toString() }

    @Test
    fun `the resume notification`() {
        val notification = buildResumeNotification(app)

        assertEquals("Toca para reanudar la protección", notification.text())
        assertEquals(listOf("Iniciar"), notification.actionTitles())
    }

    @Test
    fun `the engine notification and every status`() {
        val text = AppLocale.localizedContext(app)
        val notification = engineNotification(
            app, text, engineStatusText(text, EngineState.ACTIVE, 12), anyIntent, anyIntent, anyIntent
        )

        assertEquals("Generando actividad de navegación variada — 12 acciones hoy", notification.text())
        assertEquals(listOf("Abrir", "Detener"), notification.actionTitles())
        assertEquals("En pausa — fuera de las horas activas", engineStatusText(text, EngineState.PAUSED_QUIET_HOURS, 0))
        // One action is singular ("1 actions aujourd'hui" in the v0.10.0 end-to-end test).
        assertEquals("Generando actividad de navegación variada — 1 acción hoy", engineStatusText(text, EngineState.ACTIVE, 1))
        for (state in EngineState.entries) {
            val status = engineStatusText(text, state, 1)
            val english = engineStatusText(AppLocale.explicitContext(app, "en"), state, 1)
            assertTrue("$state is still in English: $status", status != english)
        }
    }

    @Test
    fun `the running LAN sync notification follows a language change`() {
        // Built once at the start, it stayed in the old language (v0.10.0 end-to-end test).
        val service = Robolectric.buildService(SyncForegroundService::class.java).get()
        val shadow = Shadows.shadowOf(service.getSystemService(NotificationManager::class.java))
        SyncForegroundService.setRunningForTest(true)
        try {
            service.watchLanguage()
            AppLocale.store(app, "fr")

            val deadline = System.currentTimeMillis() + 5_000
            while (shadow.getNotification(SyncForegroundService.NOTIFICATION_ID) == null &&
                System.currentTimeMillis() < deadline
            ) Thread.sleep(20)
            val posted = shadow.getNotification(SyncForegroundService.NOTIFICATION_ID)
            assertEquals("Synchronisation LAN de Fauxx", posted?.title())
            assertEquals(listOf("Arrêter"), posted?.actionTitles())
        } finally {
            SyncForegroundService.setRunningForTest(false)
            service.onDestroy()
        }
    }

    @Test
    fun `the LAN sync notification`() {
        val notification = syncNotification(app, null, anyIntent)

        assertEquals("Sincronización LAN de Fauxx", notification.title())
        assertEquals("Visible en esta red para sincronizar personas señuelo", notification.text())
        assertEquals(listOf("Detener"), notification.actionTitles())
    }

    @Test
    fun `the quiet-hours and metered Wi-Fi notices`() {
        val quiet = quietHoursStartNotice(app, nowHour = 23, start = 7, end = 23)!!
        assertTrue(quiet, quiet.startsWith("Iniciado. En pausa hasta que empiecen tus horas activas"))
        assertTrue(meteredWifiNoticeText(app).startsWith("En pausa: esta red Wi-Fi es de uso medido"))
    }

    @Test
    fun `every channel is named in the app's language`() {
        for (id in NotificationChannels.ids) NotificationChannels.ensure(app, id)

        assertEquals("Protección de privacidad", manager.getNotificationChannel(ENGINE_CHANNEL_ID).name)
        assertEquals("Sincronización LAN", manager.getNotificationChannel(SYNC_CHANNEL_ID).name)
        assertEquals("Reanudar protección", manager.getNotificationChannel(RESUME_CHANNEL_ID).name)
        assertEquals("Avisos fuera de las horas activas", manager.getNotificationChannel(QUIET_HOURS_CHANNEL_ID).name)
        assertEquals("Avisos de red de uso medido", manager.getNotificationChannel(METERED_WIFI_CHANNEL_ID).name)
    }

    @Test
    fun `a language change renames only the channels that exist`() {
        AppLocale.store(app, null)
        NotificationChannels.ensure(app, RESUME_CHANNEL_ID)
        assertEquals("Resume protection", manager.getNotificationChannel(RESUME_CHANNEL_ID).name)

        NotificationChannels.relabel(app, AppLocale.explicitContext(app, "fr"))

        assertEquals("Reprendre la protection", manager.getNotificationChannel(RESUME_CHANNEL_ID).name)
        assertEquals(null, manager.getNotificationChannel(SYNC_CHANNEL_ID))
    }
}

/** From Android 13 the system's per-app language reaches notifications by itself. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "fr")
class NotificationLanguageSystemTest {

    @Test
    fun `the resume notification follows the system's per-app language`() {
        val app: Context = ApplicationProvider.getApplicationContext()
        AppLocale.resetForTest()
        val text = buildResumeNotification(app).extras.getCharSequence(Notification.EXTRA_TEXT).toString()
        assertEquals("Touchez pour reprendre la protection", text)
    }
}
