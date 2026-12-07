package com.fauxx.service

import android.app.NotificationManager
import android.content.Intent
import androidx.datastore.preferences.core.edit
import androidx.work.NetworkType
import com.fauxx.di.PreferenceKeys
import com.fauxx.di.fauxxDataStore
import com.fauxx.engine.EngineState
import com.fauxx.engine.PoisonEngine
import com.fauxx.engine.modules.MockLocationProviderCleaner
import com.fauxx.engine.webview.PhantomWebViewPool
import com.fauxx.logging.EncryptedFileTree
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/**
 * Lifecycle wiring test for [PhantomForegroundService].
 *
 * Locks in the contract that when [PoisonEngine] signals a long pause via the callback
 * registered through [PoisonEngine.setOnLongPause], the service:
 *   1. Forwards the [ResumeSpec] to [ResumeScheduler.schedule] so a tap-to-resume
 *      notification is queued for the right wake-up condition.
 *   2. Stops itself (foreground state torn down, service stopped), freeing the
 *      Android 14+ foreground-service slot.
 *
 * Both halves of #1 and #2 are needed: scheduling without stopping leaves the FGS up
 * (the original bug); stopping without scheduling means the user gets no notification
 * when conditions are met. This test covers the seam between the engine and the
 * platform that no unit test of [PoisonEngine] alone could exercise.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class PhantomForegroundServiceTest {

    @After
    fun tearDown() {
        // Starting the service flips the process-global isRunning flag; reset it so it
        // can't leak into other tests in the shared JVM fork (e.g. EngineReconcileWorkerTest).
        PhantomForegroundService.setRunningForTest(false)
    }

    @Test
    fun `onEngineResigned schedules the resume spec and stops the service`() {
        val service = Robolectric.buildService(PhantomForegroundService::class.java).get()
        val resumeScheduler: ResumeScheduler = mockk(relaxed = true)
        val encryptedFileTree: EncryptedFileTree = mockk(relaxed = true)
        service.poisonEngine = mockk(relaxed = true) {
            every { engineState } returns MutableStateFlow(EngineState.PAUSED_WIFI)
        }
        service.webViewPool = mockk(relaxed = true)
        service.resumeScheduler = resumeScheduler
        service.encryptedFileTree = encryptedFileTree

        val spec = ResumeSpec.WhenConstraintMet(network = NetworkType.UNMETERED)
        service.onEngineResigned(spec)

        // The pause the engine resigned in is recorded with it, for the dashboard (#346).
        verify(exactly = 1) { resumeScheduler.schedule(spec, EngineState.PAUSED_WIFI) }
        // Logs are flushed before the FGS tears down so a post-resign kill can't drop them (#158).
        verify(exactly = 1) { encryptedFileTree.flush() }
        val shadow = Shadows.shadowOf(service)
        assertTrue("service must have called stopSelf", shadow.isStoppedBySelf)
    }

    @Test
    fun `ACTION_START wires resign and active callbacks and only the active signal cancels the stale resume`() {
        val service = Robolectric.buildService(PhantomForegroundService::class.java).get()
        // ACTION_START launches the notification updaters, which read engineState on IO threads that
        // outlive the test. A relaxed mock's StateFlow fails there, and kotlinx-coroutines-test then
        // reports the stray exception against whichever runTest runs next in the fork.
        val engine: PoisonEngine = mockk(relaxed = true) {
            every { engineState } returns MutableStateFlow(EngineState.ACTIVE)
        }
        val resumeScheduler: ResumeScheduler = mockk(relaxed = true) {
            every { cancel() } just Runs
            every { schedule(any(), any()) } just Runs
        }
        service.poisonEngine = engine
        service.webViewPool = mockk<PhantomWebViewPool>(relaxed = true)
        service.resumeScheduler = resumeScheduler
        service.encryptedFileTree = mockk(relaxed = true)

        // Capture both callbacks the service registers with the engine.
        val resignCb = slot<(ResumeSpec) -> Unit>()
        val activeCb = slot<() -> Unit>()
        every { engine.setOnLongPause(capture(resignCb)) } just Runs
        every { engine.setOnActive(capture(activeCb)) } just Runs

        val startIntent = PhantomForegroundService.startIntent(service)
        service.onStartCommand(startIntent, 0, 1)

        // The stale resume is NOT cancelled on start anymore (#156): cancelling before the
        // engine confirms it is running could wipe a still-needed resume if the process is
        // killed during engine init.
        verify(exactly = 0) { resumeScheduler.cancel() }
        verify(exactly = 1) { engine.setOnLongPause(any()) }
        verify(exactly = 1) { engine.setOnActive(any()) }
        verify(exactly = 1) { engine.start() }

        // The active callback is what retires the stale resume — once the engine has
        // committed to running.
        assertNotNull("active callback must have been captured", activeCb.captured)
        activeCb.captured()
        verify(exactly = 1) { resumeScheduler.cancel() }

        // The resign callback still schedules a fresh resume and stops the service.
        assertNotNull("resign callback must have been captured", resignCb.captured)
        val spec = ResumeSpec.AtTime(System.currentTimeMillis() + 60_000)
        resignCb.captured(spec)
        verify(exactly = 1) { resumeScheduler.schedule(spec, any()) }
        val shadow = Shadows.shadowOf(service)
        assertTrue("invoking the resign callback must stop the service", shadow.isStoppedBySelf)
    }

    @Test
    fun `ACTION_STOP cancels the pending resume and never schedules a new one`() {
        val service = Robolectric.buildService(PhantomForegroundService::class.java).get()
        val resumeScheduler: ResumeScheduler = mockk(relaxed = true)
        // A real state flow for the notification updaters ACTION_START launches (see above).
        service.poisonEngine = mockk(relaxed = true) {
            every { engineState } returns MutableStateFlow(EngineState.ACTIVE)
        }
        service.webViewPool = mockk(relaxed = true)
        service.resumeScheduler = resumeScheduler
        service.encryptedFileTree = mockk(relaxed = true)

        // Start first so notificationJob is non-null and stopForeground is meaningful. The
        // relaxed engine mock never fires onActive, so start() alone cancels nothing.
        service.onStartCommand(PhantomForegroundService.startIntent(service), 0, 1)
        // Then issue the user-initiated stop.
        val stopIntent = PhantomForegroundService.stopIntent(service)
        service.onStartCommand(stopIntent, 0, 2)

        // Disabling the engine retires any pending resume (so a dropped-but-armed resume
        // can't fire later) and must never queue a new tap-to-resume nag.
        verify(exactly = 1) { resumeScheduler.cancel() }
        verify(exactly = 0) { resumeScheduler.schedule(any(), any()) }
    }

    @Test
    fun `onTaskRemoved keeps the engine running and leaves the service up`() {
        // A foreground service is meant to survive swipe-from-recents; on AOSP/Pixel it does, so
        // the engine must keep running and the FGS must stay up (#193). The old behavior stopped
        // the engine here, which flipped the notification to "Stopped" on those devices. We also
        // must NOT sweep the mock-location provider: removing it without resetting
        // LocationSpoofModule's mockProviderAdded flag would silently break spoofing while the
        // engine is still live. Orphan cleanup for the OEM-kill case is handled by the cold-start
        // sweep in FauxxApp and by onDestroy instead.
        val service = Robolectric.buildService(PhantomForegroundService::class.java).get()
        val cleaner: MockLocationProviderCleaner = mockk(relaxed = true)
        val engine: PoisonEngine = mockk(relaxed = true)
        service.poisonEngine = engine
        service.webViewPool = mockk(relaxed = true)
        service.resumeScheduler = mockk(relaxed = true)
        service.encryptedFileTree = mockk(relaxed = true)
        service.mockLocationProviderCleaner = cleaner
        PhantomForegroundService.setRunningForTest(true)

        service.onTaskRemoved(null)

        verify(exactly = 0) { engine.stop() }
        verify(exactly = 0) { cleaner.clearOrphanedProvider() }
        assertTrue("engine must keep running after swipe-away", PhantomForegroundService.isRunning)
        val shadow = Shadows.shadowOf(service)
        assertFalse("service must not tear itself down on task removal", shadow.isStoppedBySelf)
    }

    @Test
    fun `onDestroy sweeps the mock-location provider`() {
        // onDestroy's engine teardown is async and can lose the race to process death, so the
        // provider removal must also run synchronously here.
        val service = Robolectric.buildService(PhantomForegroundService::class.java).get()
        val cleaner: MockLocationProviderCleaner = mockk(relaxed = true)
        service.poisonEngine = mockk(relaxed = true)
        service.webViewPool = mockk(relaxed = true)
        service.resumeScheduler = mockk(relaxed = true)
        service.encryptedFileTree = mockk(relaxed = true)
        service.mockLocationProviderCleaner = cleaner

        service.onDestroy()

        verify(exactly = 1) { cleaner.clearOrphanedProvider() }
    }

    private fun stoppableService(): PhantomForegroundService {
        val service = Robolectric.buildService(PhantomForegroundService::class.java).get()
        service.poisonEngine = mockk(relaxed = true) {
            every { engineState } returns MutableStateFlow(EngineState.ACTIVE)
        }
        service.webViewPool = mockk(relaxed = true)
        service.resumeScheduler = mockk(relaxed = true)
        service.encryptedFileTree = mockk(relaxed = true)
        service.mockLocationProviderCleaner = mockk(relaxed = true)
        return service
    }

    private fun storedEnabled(service: PhantomForegroundService): Boolean? = runBlocking {
        service.applicationContext.fauxxDataStore.data.first()[PreferenceKeys.ENABLED]
    }

    @Test
    fun `the notification's Stop stores protection as switched off`() {
        val service = stoppableService()
        runBlocking { service.applicationContext.fauxxDataStore.edit { it[PreferenceKeys.ENABLED] = true } }

        val stop = PhantomForegroundService.switchOffIntent(service)
        assertEquals(PhantomForegroundService.ACTION_STOP, stop.action)
        service.onStartCommand(stop, 0, 1)

        // The write runs on the cleanup scope; the dashboard and the reconcile read it.
        val deadline = System.currentTimeMillis() + 5_000
        while (storedEnabled(service) != false && System.currentTimeMillis() < deadline) Thread.sleep(20)
        assertEquals(false, storedEnabled(service))
        assertTrue("service must have called stopSelf", Shadows.shadowOf(service).isStoppedBySelf)
    }

    @Test
    fun `the app's own stop leaves the stored switch to its caller`() {
        val service = stoppableService()
        runBlocking { service.applicationContext.fauxxDataStore.edit { it[PreferenceKeys.ENABLED] = true } }

        // The dashboard, Clear All Data and the receivers store their own value before stopping;
        // a stop racing a quick switch back on must not overwrite it.
        service.onStartCommand(PhantomForegroundService.stopIntent(service), 0, 1)
        Thread.sleep(300)
        assertEquals(true, storedEnabled(service))
        assertTrue(Shadows.shadowOf(service).isStoppedBySelf)
    }

    private fun serviceIn(state: EngineState): PhantomForegroundService =
        Robolectric.buildService(PhantomForegroundService::class.java).get().also {
            it.poisonEngine = mockk(relaxed = true) { every { engineState } returns MutableStateFlow(state) }
            it.webViewPool = mockk(relaxed = true)
            it.resumeScheduler = mockk(relaxed = true)
            it.encryptedFileTree = mockk(relaxed = true)
        }

    private fun notifications(service: PhantomForegroundService) =
        Shadows.shadowOf(service.getSystemService(NotificationManager::class.java))

    @Test
    fun `an update that lands after the resign does not bring the notification back`() {
        // On Android 16, 3 of 4 quiet-hours resigns left "Paused, outside active hours" in the
        // shade with Open and Stop, not clearable, and no service behind it: the state collector's
        // update for the pause raced the resign's removal.
        val service = serviceIn(EngineState.PAUSED_QUIET_HOURS)
        service.updateNotification()
        assertNotNull(notifications(service).getNotification(1))

        service.onEngineResigned(ResumeSpec.AtTime(0L))
        assertNull("the resign removes it", notifications(service).getNotification(1))

        service.updateNotification() // the collector's late update
        assertNull("a late update must not post it again", notifications(service).getNotification(1))
    }

    @Test
    fun `a tap-to-resume notice goes once the engine runs`() {
        // Android 15+ sends BOOT_COMPLETED to a force-stopped app when it is next launched, so the
        // boot receiver posted "Tap to resume" while that launch started the engine, and it stayed
        // beside the running engine (rc4 re-check, Android 16).
        val service = serviceIn(EngineState.ACTIVE)
        postResumeNotification(service)
        assertNotNull(notifications(service).getNotification(RESUME_NOTIFICATION_ID))

        service.onStartCommand(PhantomForegroundService.startIntent(service), 0, 1)
        assertNull("withdrawn once foregrounded", notifications(service).getNotification(RESUME_NOTIFICATION_ID))

        // Posted again after the start (the receiver's check raced it): the next active state withdraws it.
        postResumeNotification(service)
        service.onEngineState(EngineState.ACTIVE)
        assertNull("withdrawn when the engine is active", notifications(service).getNotification(RESUME_NOTIFICATION_ID))
    }

    @Test
    fun `a paused engine leaves a tap-to-resume notice alone`() {
        val service = serviceIn(EngineState.PAUSED_WIFI)
        postResumeNotification(service)
        service.onEngineState(EngineState.PAUSED_WIFI)
        assertNotNull(notifications(service).getNotification(RESUME_NOTIFICATION_ID))
    }

    @Test
    fun `the metered-Wi-Fi notice goes once the engine runs again, not while it is paused`() {
        // It stayed in the shade through the next day after the network was unmetered.
        val service = serviceIn(EngineState.PAUSED_METERED_WIFI)
        postMeteredWifiNotice(service)
        service.onEngineState(EngineState.PAUSED_METERED_WIFI)
        assertNotNull(notifications(service).getNotification(METERED_WIFI_NOTIFICATION_ID))

        service.onEngineState(EngineState.ACTIVE)
        assertNull(notifications(service).getNotification(METERED_WIFI_NOTIFICATION_ID))
    }
}
