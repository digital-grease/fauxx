package com.fauxx.service

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.datastore.preferences.core.edit
import timber.log.Timber
import com.fauxx.R
import com.fauxx.locale.AppLocale
import com.fauxx.di.PreferenceKeys
import com.fauxx.di.fauxxDataStore
import com.fauxx.engine.EngineState
import com.fauxx.engine.PoisonEngine
import com.fauxx.engine.modules.MockLocationProviderCleaner
import com.fauxx.engine.webview.PhantomWebViewPool
import com.fauxx.logging.EncryptedFileTree
import com.fauxx.ui.MainActivity
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject

private const val NOTIFICATION_ID = 1
private const val NOTIFICATION_UPDATE_INTERVAL_MS = 60_000L

/**
 * Persistent foreground service that hosts the [PoisonEngine] and keeps it alive in the
 * background. Shows a status notification updated every 60 seconds with:
 * - Active/paused status
 * - Number of actions executed today
 * - Current intensity level
 */
@AndroidEntryPoint
class PhantomForegroundService : Service() {

    @Inject lateinit var poisonEngine: PoisonEngine
    @Inject lateinit var webViewPool: PhantomWebViewPool
    @Inject lateinit var resumeScheduler: ResumeScheduler
    @Inject lateinit var mockLocationProviderCleaner: MockLocationProviderCleaner
    @Inject lateinit var encryptedFileTree: EncryptedFileTree

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Separate scope for teardown work. Outlives [scope] so cleanup coroutines keep
     * running after the main engine scope is cancelled in onDestroy.
     */
    private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var notificationJob: Job? = null

    /**
     * Re-posts the status notification on every [PoisonEngine.engineState] transition so it
     * reflects active/paused/stopped changes immediately instead of lagging up to a full 60s
     * [NOTIFICATION_UPDATE_INTERVAL_MS] tick (#193: the notification read as stale/unreliable).
     */
    private var stateNotificationJob: Job? = null

    /**
     * Serialises posting the status notification with withdrawing it. The updaters post from IO
     * threads, and cancelling their jobs does not stop a notify() already under way, so an update
     * could land after the service had removed its notification and leave a "Paused" notification
     * that cannot be cleared, with no service behind it.
     */
    private val notificationLock = Any()

    /** Set once the notification is withdrawn; no update posts after it. Guarded by [notificationLock]. */
    private var notificationWithdrawn = false

    override fun onCreate() {
        super.onCreate()
        NotificationChannels.ensure(this, ENGINE_CHANNEL_ID)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action ?: ACTION_START

        when (action) {
            ACTION_START -> {
                Timber.i("Starting Phantom service")
                // NOTE: a stale pending resume is NOT cancelled here. It is cancelled only
                // once the engine clears its constraint gate (setOnActive below), so a
                // process death during engine init can't wipe a still-needed resume before
                // it fires (#156). If the engine resigns instead, it reschedules — which
                // replaces the stale entry anyway.
                // startForeground() throws ForegroundServiceStartNotAllowedException (a subclass of
                // IllegalStateException, API 31+) when the FGS-start is blocked — e.g., from a
                // BOOT_COMPLETED context chain on Android 14+, or when the flavor-declared FGS
                // type is not permitted in the current launch context. We catch that here so a
                // denial never kills the process, and post the tap-to-resume notification so the
                // user can recover (BootReceiver only covers boot/update; #156).
                synchronized(notificationLock) { notificationWithdrawn = false }
                try {
                    startForeground(
                        NOTIFICATION_ID,
                        buildNotification(text().getString(R.string.notification_initializing))
                    )
                    isRunning = true
                    withdrawResumeNotification(this)
                } catch (e: IllegalStateException) {
                    Timber.e(e, "startForeground denied (${e.javaClass.simpleName}); posting resume notification and stopping")
                    runCatching { postResumeNotification(this) }
                    stopSelf()
                    return START_NOT_STICKY
                } catch (e: SecurityException) {
                    Timber.e(e, "startForeground denied (SecurityException); posting resume notification and stopping")
                    runCatching { postResumeNotification(this) }
                    stopSelf()
                    return START_NOT_STICKY
                }
                try {
                    // Wire handlers before starting so a same-tick resign or active pass
                    // (e.g., engine started during quiet hours) sees the callback.
                    poisonEngine.setOnLongPause { spec -> onEngineResigned(spec) }
                    poisonEngine.setOnActive {
                        runCatching { resumeScheduler.cancel() }
                            .onFailure { Timber.e(it, "Failed to cancel stale resume on engine active") }
                    }
                    poisonEngine.start()
                    startNotificationUpdates()
                    // A null intent means the OS recreated this START_STICKY service after
                    // reclaiming it (memory pressure, or an OEM killing the swiped-away process);
                    // line 76 maps it back to ACTION_START (#193). Unlike every deliberate start
                    // site, this restart had no upstream ENABLED gate, so honour the user's choice:
                    // if the engine was disabled, stop the service we were auto-recreated into.
                    // Mirrors AlarmResumeReceiver — the FGS slot is already claimed, so verify
                    // ENABLED async and stop if off (stopping needs no FGS-start grant).
                    if (intent == null) {
                        scope.launch {
                            val enabled = runCatching {
                                applicationContext.fauxxDataStore.data.first()[PreferenceKeys.ENABLED] ?: false
                            }.getOrDefault(true) // fail-open: keep protection on a read error
                            if (!enabled) {
                                Timber.i("START_STICKY restart but engine is disabled; stopping")
                                runCatching { startService(stopIntent(this@PhantomForegroundService)) }
                                    .onFailure { Timber.w(it, "Failed to stop disabled-engine restart") }
                            }
                        }
                    }
                    // A successfully-running engine should survive an OS reclaim; the denial paths
                    // above and the engine-failure path below stay non-sticky via the trailing
                    // START_NOT_STICKY.
                    return START_STICKY
                } catch (e: Exception) {
                    Timber.e(e, "Engine failed to start, stopping service")
                    withdrawNotification()
                    stopSelf()
                }
            }
            ACTION_STOP -> {
                Timber.i("Stopping Phantom service")
                // The notification's Stop is the user switching protection off, as the dashboard
                // switch does: store it, or the dashboard keeps showing the engine on and the next
                // app open or reconcile starts it again. The app's own stops have stored it already.
                if (intent?.getBooleanExtra(EXTRA_SWITCH_OFF, false) == true) {
                    cleanupScope.launch(NonCancellable) {
                        runCatching { applicationContext.fauxxDataStore.edit { it[PreferenceKeys.ENABLED] = false } }
                            .onFailure { Timber.e(it, "Failed to store the engine as off") }
                    }
                }
                // The user is disabling the engine, so any pending resume is now stale.
                runCatching { resumeScheduler.cancel() }
                    .onFailure { Timber.e(it, "Error cancelling resume on stop") }
                // poisonEngine.stop() is non-blocking (module teardown runs async on the
                // engine's own scope). Tearing down here on the main thread is safe.
                runCatching { poisonEngine.stop() }
                    .onFailure { Timber.e(it, "Error stopping engine") }
                withdrawNotification()
                stopSelf()
            }
        }

        return START_NOT_STICKY
    }

    /**
     * A foreground service is meant to survive the app being swiped out of recents, and on
     * AOSP/Pixel it does. So we deliberately keep the engine running and leave the FGS up here
     * (#193). The previous implementation stopped the engine in onTaskRemoved, which on those
     * devices left a live-but-idle service whose notification flipped to "Stopped" within ~60s
     * even though nothing had actually asked it to stop.
     *
     * We also intentionally do NOT sweep the mock-location provider here. The still-running engine
     * owns it, and [MockLocationProviderCleaner.clearOrphanedProvider] removes the provider without
     * resetting [LocationSpoofModule]'s internal mockProviderAdded flag — so the live module would
     * keep pushing to a provider that no longer exists and location spoofing would silently die.
     * Orphan cleanup for the aggressive-OEM case (where the process IS killed right after this,
     * skipping onDestroy) is fully covered by the unconditional cold-start sweep in [com.fauxx.FauxxApp]
     * and by [onDestroy].
     *
     * isRunning is left untouched: if the process survives, the engine genuinely is still running;
     * if the OEM kills it, the process-global flag resets to false in the fresh process anyway (#156).
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        // Swipe-away is a common hard-kill on aggressive OEMs and may not reach onDestroy, so make
        // a best-effort attempt to persist buffered logs before a possible kill. Off the main
        // thread — flush() does file I/O + encryption and onTaskRemoved runs on Main (#158).
        cleanupScope.launch(NonCancellable) {
            runCatching { encryptedFileTree.flush() }
                .onFailure { Timber.e(it, "Error flushing logs on task removal") }
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        isRunning = false
        // Android removes a foreground service's notification with it, but not an update posted
        // after that by an updater still finishing.
        withdrawNotification()
        // Remove the mock-location provider synchronously and unconditionally first: the engine's
        // module teardown below runs async on its own scope and can lose the race to process death,
        // which is exactly how the provider gets orphaned (finding #6).
        runCatching { mockLocationProviderCleaner.clearOrphanedProvider() }
            .onFailure { Timber.e(it, "Error clearing mock-location provider on destroy") }
        // Both teardown calls are now non-blocking:
        // - poisonEngine.destroy() dispatches module stop() onto its own IO scope.
        // - webViewPool.destroy() is a suspend fun that dispatches to Main; we launch it
        //   on cleanupScope so the current (main) thread is never blocked waiting for it.
        // Previous implementation used runBlocking { withContext(Dispatchers.Main) { ... } }
        // on the main thread, which deadlocked and produced 5s input-dispatch ANRs.
        runCatching { poisonEngine.destroy() }
            .onFailure { Timber.e(it, "Error destroying engine") }
        cleanupScope.launch(NonCancellable) {
            runCatching { webViewPool.destroy() }
                .onFailure { Timber.e(it, "Error destroying WebView pool") }
            // Best-effort flush of any remaining buffered log lines off the main thread.
            runCatching { encryptedFileTree.flush() }
                .onFailure { Timber.e(it, "Error flushing logs on destroy") }
        }
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /**
     * Invoked by [PoisonEngine] from its run loop when it decides the service should
     * stop and reappear later via tap-to-resume. Schedules the resume notification,
     * then tears the foreground service down. Safe to call from any thread —
     * [stopForeground] / [stopSelf] dispatch internally.
     */
    @androidx.annotation.VisibleForTesting
    internal fun onEngineResigned(spec: ResumeSpec) {
        Timber.i("Engine resigned; scheduling resume ($spec) and stopping FGS")
        // The engine has already set the pause it is resigning in; record it so the dashboard
        // can say why the engine is off and when it comes back once the engine is gone (#346).
        val pausedState = runCatching { poisonEngine.engineState.value }.getOrDefault(EngineState.STOPPED)
        runCatching { resumeScheduler.schedule(spec, pausedState) }
            .onFailure { Timber.e(it, "Failed to schedule resume notification") }
        // Persist buffered log lines now, on this (engine IO) thread, before the FGS stops
        // and the OEM possibly kills the process — otherwise up to a flush-threshold of
        // diagnostic lines covering the resign are lost (#158).
        runCatching { encryptedFileTree.flush() }
            .onFailure { Timber.e(it, "Failed to flush logs on resign") }
        withdrawNotification()
        stopSelf()
    }

    /**
     * Stop the updaters and remove the status notification for good. Under [notificationLock], so
     * an update already posting finishes first and every later one sees [notificationWithdrawn].
     * The explicit cancel removes an update that reached the notification service just before.
     */
    private fun withdrawNotification() {
        synchronized(notificationLock) {
            notificationWithdrawn = true
            stopNotificationUpdates()
            try {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } catch (_: Exception) {
                // stopForeground rarely throws; ignore so the cancel and stopSelf still run.
            }
            runCatching { (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(NOTIFICATION_ID) }
                .onFailure { Timber.w(it, "Failed to cancel the engine notification") }
        }
    }

    private fun startNotificationUpdates() {
        // Idempotent: ACTION_START is re-dispatched to an already-running service on every
        // MainActivity.reconcileEngineState (onCreate/onNewIntent) and from the unguarded start
        // sites, so cancel any existing updaters first or we would leak a duplicate 60s timer and
        // a never-completing engineState collector per re-dispatch (each adding a duplicate notify).
        stopNotificationUpdates()
        notificationJob = scope.launch {
            while (isActive) {
                updateNotification()
                delay(NOTIFICATION_UPDATE_INTERVAL_MS)
            }
        }
        // Re-post immediately on engine-state transitions (active/paused/stopped) so the
        // notification never lags the real state by up to a full 60s tick (#193). collect on a
        // StateFlow emits the current value first, then every change.
        stateNotificationJob = scope.launch {
            poisonEngine.engineState.collect { onEngineState(it) }
        }
    }

    @androidx.annotation.VisibleForTesting
    internal fun onEngineState(state: EngineState) {
        // Running again: a metered-Wi-Fi notice from this run or an earlier one is out of date, and
        // so is a tap-to-resume notice posted while the engine was starting.
        if (state == EngineState.ACTIVE) {
            runCatching { withdrawMeteredWifiNotice(this) }
                .onFailure { Timber.w(it, "Failed to withdraw the metered-Wi-Fi notice") }
            withdrawResumeNotification(this)
        }
        updateNotification()
    }

    private fun stopNotificationUpdates() {
        notificationJob?.cancel()
        notificationJob = null
        stateNotificationJob?.cancel()
        stateNotificationJob = null
    }

    @androidx.annotation.VisibleForTesting
    internal fun updateNotification() {
        synchronized(notificationLock) {
            if (notificationWithdrawn) return
            val status = engineStatusText(text(), poisonEngine.engineState.value, poisonEngine.getTodayActionCount())
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIFICATION_ID, buildNotification(status))
        }
    }

    /**
     * The context notification text comes from, in the app's language. Read on every update,
     * so a running service follows a language change at its next update.
     */
    private fun text(): Context = AppLocale.localizedContext(this)

    private fun buildNotification(status: String): Notification {
        val text = text()
        val tapIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this, 1,
            switchOffIntent(this),
            PendingIntent.FLAG_IMMUTABLE
        )

        val openIntent = PendingIntent.getActivity(
            this, 2,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_IMMUTABLE
        )

        return engineNotification(this, text, status, tapIntent, openIntent, stopIntent)
    }

    companion object {
        const val ACTION_START = "com.fauxx.START"
        const val ACTION_STOP = "com.fauxx.STOP"

        /** On [ACTION_STOP]: the user switched protection off (the notification's Stop), so store it. */
        const val EXTRA_SWITCH_OFF = "com.fauxx.extra.SWITCH_OFF"

        /**
         * True while the service is foregrounded (set after a successful startForeground,
         * cleared in onDestroy). Read by [EngineReconcileWorker] to tell "engine should be
         * running but isn't" from "already running". Process-scoped: a fresh process (after
         * a kill) correctly reads false (#156). WorkManager runs in the same process as the
         * service, so the read is consistent.
         */
        @Volatile
        var isRunning: Boolean = false
            private set

        /**
         * Reset the running flag. The flag is a process-global companion field, so in the
         * shared unit-test JVM fork one test starting the service would otherwise leak
         * `isRunning = true` into the next test. Tests that read it call this in setup.
         */
        @androidx.annotation.VisibleForTesting
        internal fun setRunningForTest(value: Boolean) {
            isRunning = value
        }

        fun startIntent(context: Context) =
            Intent(context, PhantomForegroundService::class.java).apply { action = ACTION_START }

        fun stopIntent(context: Context) =
            Intent(context, PhantomForegroundService::class.java).apply { action = ACTION_STOP }

        /** The notification's Stop: stops the engine and stores protection as switched off. */
        internal fun switchOffIntent(context: Context): Intent =
            stopIntent(context).putExtra(EXTRA_SWITCH_OFF, true)
    }
}

/** The engine notification's status line for [state], in the language of [text]. */
internal fun engineStatusText(text: Context, state: EngineState, actionsToday: Int): String = when (state) {
    EngineState.ACTIVE -> text.resources.getQuantityString(R.plurals.notification_active, actionsToday, actionsToday)
    EngineState.PAUSED_WIFI -> text.getString(R.string.notification_paused_wifi)
    EngineState.PAUSED_METERED_WIFI -> text.getString(R.string.notification_paused_metered_wifi)
    EngineState.PAUSED_NETWORK_BLOCKED -> text.getString(R.string.notification_paused_network_blocked)
    EngineState.PAUSED_BATTERY -> text.getString(R.string.notification_paused_battery)
    EngineState.PAUSED_BATTERY_SAVER -> text.getString(R.string.notification_paused_battery_saver)
    EngineState.PAUSED_MOBILE_DATA_LIMIT -> text.getString(R.string.notification_paused_mobile_data_limit)
    EngineState.PAUSED_RATE_LIMIT -> text.getString(R.string.notification_paused_rate_limit)
    EngineState.PAUSED_QUIET_HOURS -> text.getString(R.string.notification_paused_quiet_hours)
    EngineState.STOPPED -> text.getString(R.string.notification_stopped)
}

/** The engine's foreground notification, with its text from [text] (the app's language). */
internal fun engineNotification(
    context: Context,
    text: Context,
    status: String,
    tapIntent: PendingIntent,
    openIntent: PendingIntent,
    stopIntent: PendingIntent,
): Notification = NotificationCompat.Builder(context, ENGINE_CHANNEL_ID)
    .setContentTitle(text.getString(R.string.notification_title))
    .setContentText(status)
    .setSmallIcon(R.drawable.ic_notification)
    .setContentIntent(tapIntent)
    .addAction(R.drawable.ic_notification, text.getString(R.string.notification_action_open), openIntent)
    .addAction(android.R.drawable.ic_media_pause, text.getString(R.string.notification_action_stop), stopIntent)
    .setOngoing(true)
    .setSilent(true)
    .build()
