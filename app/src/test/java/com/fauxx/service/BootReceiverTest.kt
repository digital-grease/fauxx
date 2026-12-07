package com.fauxx.service

import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.datastore.preferences.core.edit
import com.fauxx.di.PreferenceKeys
import com.fauxx.di.fauxxDataStore
import com.fauxx.engine.EngineState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.util.Calendar

/**
 * Integration test for [BootReceiver]: DataStore primed, then a reboot or an update, then the
 * notification, the armed resume, or nothing.
 *
 * Pinned to API 32 so the Android-13+ POST_NOTIFICATIONS check in [postResumeNotification]
 * doesn't gate the test, and so exact alarms go through SCHEDULE_EXACT_ALARM as on Android 12.
 *
 * The end-to-end test found a reboot during quiet hours asking for a tap at once: the engine
 * then started, paused again, and stayed off in the morning when nobody tapped. Outside the
 * active hours the receiver now arms the resume for the opening instead.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32], application = android.app.Application::class)
class BootReceiverTest {

    private lateinit var context: Context
    private lateinit var notificationManager: NotificationManager
    private lateinit var alarmManager: AlarmManager

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        notificationManager.cancelAll()
        alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        // Reset the data store between tests since RuntimeEnvironment is per-class.
        runBlocking {
            context.fauxxDataStore.edit { it.clear() }
        }
    }

    @After
    fun tearDown() {
        notificationManager.cancelAll()
    }

    /** Today at [hour]:30 local time. */
    private fun todayAt(hour: Int): Long = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, hour)
        set(Calendar.MINUTE, 30)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    private fun hourOf(ms: Long) = Calendar.getInstance().apply { timeInMillis = ms }.get(Calendar.HOUR_OF_DAY)

    private fun handle(nowMs: Long, scheduler: ResumeScheduler = ResumeScheduler(context)) =
        runBlocking { BootReceiver().handle(context, nowMs, scheduler) }

    @Test
    fun `inside the active hours posts the resume notification`() {
        primeDataStore(enabled = true, resumeOnBoot = true)

        assertEquals(BootAction.NOTIFY, handle(todayAt(12)))

        val active = notificationManager.activeNotifications
        assertEquals("expected exactly one notification posted", 1, active.size)
        assertEquals("notification must use the resume channel", RESUME_CHANNEL_ID, active[0].notification.channelId)
        assertNull("no alarm inside the window", shadowOf(alarmManager).nextScheduledAlarm)
    }

    @Test
    fun `outside the active hours arms the resume for the opening and posts nothing`() {
        primeDataStore(enabled = true, resumeOnBoot = true)
        val scheduler = ResumeScheduler(context)
        val now = todayAt(2) // 02:30, active hours 07-23 by default

        assertEquals(BootAction.ARM_RESUME, handle(now, scheduler))

        assertEquals("nothing to tap in the night", 0, notificationManager.activeNotifications.size)
        val alarm = shadowOf(alarmManager).nextScheduledAlarm
        assertNotNull("the resume alarm is armed", alarm)
        assertEquals("at the opening", 7, hourOf(alarm!!.triggerAtTime))
        assertEquals(AlarmManager.RTC_WAKEUP, alarm.type)
        val pending = runBlocking { scheduler.pendingResume.first() }
        assertEquals("the dashboard shows the pause", EngineState.PAUSED_QUIET_HOURS, pending?.pausedState)
        assertEquals(alarm.triggerAtTime, pending?.resumeAtMs)
    }

    @Test
    fun `after the close the resume is armed for tomorrow's opening`() {
        primeDataStore(enabled = true, resumeOnBoot = true)
        val now = todayAt(23)

        assertEquals(BootAction.ARM_RESUME, handle(now))

        val at = shadowOf(alarmManager).nextScheduledAlarm!!.triggerAtTime
        assertEquals(7, hourOf(at))
        assert(at > now && at - now < 24 * 60 * 60 * 1000L) { "tomorrow morning, not today's past opening" }
    }

    @Test
    fun `custom active hours set the opening`() {
        primeDataStore(enabled = true, resumeOnBoot = true, start = 9, end = 17)

        assertEquals(BootAction.ARM_RESUME, handle(todayAt(20)))
        assertEquals(9, hourOf(shadowOf(alarmManager).nextScheduledAlarm!!.triggerAtTime))
    }

    @Test
    fun `an all-day window always notifies`() {
        primeDataStore(enabled = true, resumeOnBoot = true, start = 0, end = 0)
        assertEquals(BootAction.NOTIFY, handle(todayAt(3)))
    }

    @Test
    fun `does nothing when the engine was disabled pre-reboot`() {
        primeDataStore(enabled = false, resumeOnBoot = true)

        assertEquals(BootAction.NOTHING, handle(todayAt(12)))
        assertEquals(BootAction.NOTHING, handle(todayAt(2)))
        assertEquals(0, notificationManager.activeNotifications.size)
        assertNull(shadowOf(alarmManager).nextScheduledAlarm)
    }

    @Test
    fun `does nothing when resume-on-boot is off, at any hour`() {
        primeDataStore(enabled = true, resumeOnBoot = false)

        assertEquals(BootAction.NOTHING, handle(todayAt(12)))
        assertEquals(BootAction.NOTHING, handle(todayAt(2)))
        assertEquals(0, notificationManager.activeNotifications.size)
        assertNull(shadowOf(alarmManager).nextScheduledAlarm)
    }

    @Test
    fun `empty DataStore does nothing`() {
        assertEquals(BootAction.NOTHING, handle(todayAt(12)))
        assertEquals(0, notificationManager.activeNotifications.size)
    }

    @Test
    fun `the broadcast runs the same path for a reboot and an update`() {
        primeDataStore(enabled = true, resumeOnBoot = true, start = 0, end = 0)

        BootReceiver().onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
        awaitNotifications(1)
        notificationManager.cancelAll()

        BootReceiver().onReceive(context, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
        awaitNotifications(1)
    }

    @Test
    fun `ignores unrelated broadcasts`() {
        primeDataStore(enabled = true, resumeOnBoot = true, start = 0, end = 0)

        BootReceiver().onReceive(context, Intent(Intent.ACTION_BATTERY_LOW))

        Thread.sleep(300)
        assertEquals(
            "receiver must not act on broadcasts it didn't filter for",
            0,
            notificationManager.activeNotifications.size
        )
    }

    @Test
    fun `an engine that already runs gets no resume notification`() {
        // Android 15+ sends BOOT_COMPLETED to a force-stopped app when it is next launched, while
        // that launch starts the engine: the rc4 re-check found "Tap to resume" beside it.
        primeDataStore(enabled = true, resumeOnBoot = true)
        PhantomForegroundService.setRunningForTest(true)
        try {
            assertEquals(BootAction.NOTHING, handle(todayAt(12)))
            assertEquals(BootAction.NOTHING, handle(todayAt(2)))
        } finally {
            PhantomForegroundService.setRunningForTest(false)
        }

        assertEquals("nothing to tap", 0, notificationManager.activeNotifications.size)
        assertNull("nothing armed", shadowOf(alarmManager).nextScheduledAlarm)
    }

    @Test
    fun `the decision`() {
        val noon = todayAt(12)
        val night = todayAt(2)
        assertEquals(BootAction.NOTIFY, bootAction(true, true, noon, 7, 23))
        assertEquals(BootAction.ARM_RESUME, bootAction(true, true, night, 7, 23))
        assertEquals(BootAction.NOTIFY, bootAction(true, true, night, 22, 6)) // window wraps midnight
        assertEquals(BootAction.NOTHING, bootAction(false, true, noon, 7, 23))
        assertEquals(BootAction.NOTHING, bootAction(true, false, night, 7, 23))
        assertEquals(BootAction.NOTHING, bootAction(true, true, noon, 7, 23, engineRunning = true))
    }

    /** onReceive works off the main thread; wait for its notification. */
    private fun awaitNotifications(count: Int) {
        val deadline = System.currentTimeMillis() + 5_000
        while (notificationManager.activeNotifications.size < count && System.currentTimeMillis() < deadline) {
            Thread.sleep(20)
        }
        assertEquals(count, notificationManager.activeNotifications.size)
    }

    private fun primeDataStore(enabled: Boolean, resumeOnBoot: Boolean, start: Int? = null, end: Int? = null) {
        runBlocking {
            context.fauxxDataStore.edit { prefs ->
                prefs[PreferenceKeys.ENABLED] = enabled
                prefs[PreferenceKeys.RESUME_ON_BOOT] = resumeOnBoot
                start?.let { prefs[PreferenceKeys.ALLOWED_HOURS_START] = it }
                end?.let { prefs[PreferenceKeys.ALLOWED_HOURS_END] = it }
            }
        }
    }
}
