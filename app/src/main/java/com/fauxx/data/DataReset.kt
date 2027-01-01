package com.fauxx.data

import android.content.Context
import android.content.Intent
import android.os.Process
import com.fauxx.data.crawllist.UrlHealthTracker
import com.fauxx.data.custompool.CustomPoolRepository
import com.fauxx.data.db.ActionLogDao
import com.fauxx.data.model.PoisonProfile
import com.fauxx.data.querybank.MarkovQueryGenerator
import com.fauxx.engine.MobileDataMeter
import com.fauxx.engine.PoisonEngine
import com.fauxx.engine.PoisonProfileRepository
import com.fauxx.engine.scheduling.CircadianObserver
import com.fauxx.engine.webview.PersonaJarStore
import com.fauxx.engine.webview.ServiceWorkerWipe
import com.fauxx.logging.EncryptedFileTree
import com.fauxx.service.PhantomForegroundService
import com.fauxx.service.ResumeScheduler
import com.fauxx.service.SyncForegroundService
import com.fauxx.sync.SealedChannel
import com.fauxx.sync.SyncSettings
import com.fauxx.sync.data.PairedPeerRepository
import com.fauxx.sync.data.SyncPersonaStore
import com.fauxx.targeting.TargetingEngine
import com.fauxx.targeting.layer1.DemographicProfileDao
import com.fauxx.targeting.layer2.PlatformProfileDao
import com.fauxx.targeting.layer2.ProfileSnapshotDao
import com.fauxx.targeting.layer3.PersonaHistoryDao
import com.fauxx.targeting.layer3.PersonaRotationLayer
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Settings > Clear All Data.
 *
 * The end-to-end test found the engine still running after it, acting with the old persona in
 * memory until a restart, although the dialog says "The engine will stop", and the paired
 * devices and device key kept without a word. Now, in order:
 * 1. The engine stops, through the same path as the Dashboard switch (ENABLED off, the service
 *    told to stop), and its teardown is awaited, so it writes nothing after the wipe.
 * 2. Any scheduled resume is cancelled (the alarm and the WorkManager job), and LAN sync stops.
 * 3. The personas in memory are forgotten.
 * 4. The data is deleted: logs, profiles, persona history, personas received from paired
 *    devices, the paired devices themselves, the device key (a new one is made on next use),
 *    and the per-persona cookie jars that are not in use.
 * 5. Settings go back to their defaults.
 * 6. On a WebView without MULTI_PROFILE, where every persona browsed in the default profile, its
 *    service workers go too ([WebViewData]). They can only be deleted before WebView loads, so
 *    Fauxx closes and opens again.
 *
 * It runs in its own application-scoped job, not the screen's: closing Settings must not cancel
 * it halfway (the lesson of #366).
 */
@Singleton
class DataReset internal constructor(
    private val poisonEngine: PoisonEngine,
    private val resumeScheduler: ResumeScheduler,
    private val profileRepo: PoisonProfileRepository,
    private val actionLogDao: ActionLogDao,
    private val demographicDao: DemographicProfileDao,
    private val platformDao: PlatformProfileDao,
    private val profileSnapshotDao: ProfileSnapshotDao,
    private val personaHistoryDao: PersonaHistoryDao,
    private val personaLayer: PersonaRotationLayer,
    private val targetingEngine: TargetingEngine,
    private val customPool: CustomPoolRepository,
    private val circadianObserver: CircadianObserver,
    private val crawlHealth: UrlHealthTracker,
    private val encryptedFileTree: EncryptedFileTree,
    private val markovGenerator: MarkovQueryGenerator,
    private val pairedPeers: PairedPeerRepository,
    private val syncedPersonas: SyncPersonaStore,
    private val sealedChannel: SealedChannel,
    private val personaJars: PersonaJarStore,
    private val syncSettings: SyncSettings,
    private val mobileData: MobileDataMeter,
    private val serviceControl: ServiceControl,
    private val webViewData: WebViewData,
    private val main: CoroutineDispatcher,
    io: CoroutineDispatcher,
) {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        poisonEngine: PoisonEngine,
        resumeScheduler: ResumeScheduler,
        profileRepo: PoisonProfileRepository,
        actionLogDao: ActionLogDao,
        demographicDao: DemographicProfileDao,
        platformDao: PlatformProfileDao,
        profileSnapshotDao: ProfileSnapshotDao,
        personaHistoryDao: PersonaHistoryDao,
        personaLayer: PersonaRotationLayer,
        targetingEngine: TargetingEngine,
        customPool: CustomPoolRepository,
        circadianObserver: CircadianObserver,
        crawlHealth: UrlHealthTracker,
        encryptedFileTree: EncryptedFileTree,
        markovGenerator: MarkovQueryGenerator,
        pairedPeers: PairedPeerRepository,
        syncedPersonas: SyncPersonaStore,
        sealedChannel: SealedChannel,
        personaJars: PersonaJarStore,
        syncSettings: SyncSettings,
        mobileData: MobileDataMeter,
    ) : this(
        poisonEngine, resumeScheduler, profileRepo, actionLogDao, demographicDao, platformDao,
        profileSnapshotDao, personaHistoryDao, personaLayer, targetingEngine, customPool,
        circadianObserver, crawlHealth, encryptedFileTree, markovGenerator, pairedPeers,
        syncedPersonas, sealedChannel, personaJars, syncSettings, mobileData,
        ServiceControl.Android(context), WebViewData.Android(context, personaJars), Dispatchers.Main, Dispatchers.IO,
    )

    private val scope = CoroutineScope(SupervisorJob() + io)

    /** Start the reset. The returned job completes when everything is gone. */
    fun resetAll(): Job = scope.launch {
        // 1. Stop the engine, as the Dashboard switch does, and wait for it.
        profileRepo.updateProfile { it.copy(enabled = false) }
        serviceControl.stopEngineService()
        withContext(main) { poisonEngine.stop() }
        withTimeoutOrNull(ENGINE_TEARDOWN_TIMEOUT_MS) { poisonEngine.awaitTeardown() }
            ?: Timber.w("DataReset: engine teardown still running; wiping anyway")

        // 2. Nothing may bring it back, and LAN sync stops with the pairings.
        step("cancel resume") { resumeScheduler.cancel() }
        step("stop sync") { serviceControl.stopSyncService() }

        // 3. The personas in memory.
        step("forget personas") { personaLayer.clear() }

        // 4. The data.
        step("action log") { actionLogDao.deleteOlderThan(Long.MAX_VALUE) }
        step("demographic profile") { demographicDao.delete() }
        step("platform profile") { platformDao.deleteAll() }
        // Imported broker ad-interest history, including any clean "control" account (#172).
        step("profile snapshots") { profileSnapshotDao.deleteAll() }
        step("persona history") { personaHistoryDao.deleteAll() }
        // The user's own searches and sites (#328) are personal data too.
        step("custom pool") { customPool.clearAll() }
        // The learned daily-rhythm histogram, in memory and on disk (E10 #177).
        step("daily rhythm") { circadianObserver.clear() }
        // Which crawl pages kept failing (#353): a record of visits, however impersonal.
        step("crawl health") { crawlHealth.clear() }
        // Today's mobile data (#432).
        step("mobile data count") { mobileData.clear() }
        // The recoverable trail: encrypted log files (up to 48h of query/persona text) and the
        // Markov model trained from custom interests.
        step("encrypted logs") { encryptedFileTree.clearLogs() }
        step("markov model") { markovGenerator.clearAllState() }
        // LAN sync: received personas, the paired devices, and this device's key.
        step("synced personas") { syncedPersonas.clear() }
        step("paired devices") { pairedPeers.clear() }
        step("device key") { sealedChannel.resetIdentity() }
        // Whether sync was left on, and the manual peer address (an IP on the user's network).
        step("sync settings") { syncSettings.clear() }
        // Per-persona cookie jars (#242). A jar still loaded by the stopping engine stays until
        // the next start's sweep, which keeps only the new persona's.
        step("cookie jars") { personaJars.deleteJarsExcept(emptySet()) }
        // The default profile: every persona's jar on a WebView without MULTI_PROFILE.
        step("shared WebView storage") { personaJars.clearDefaultStorage() }
        // Its service workers and their caches, which no WebView call clears there.
        var restart = false
        step("service workers") { restart = webViewData.clearServiceWorkers() }

        // 5. Settings.
        step("layers") {
            targetingEngine.setLayer1Enabled(false)
            targetingEngine.setLayer2Enabled(false)
            targetingEngine.setLayer3Enabled(false)
        }
        profileRepo.saveProfile(PoisonProfile())
        Timber.i("DataReset: done")

        // 6. The service workers can only be deleted before WebView loads: at the next start.
        if (restart) {
            Timber.i("DataReset: restarting to delete WebView's service workers")
            step("restart") {
                encryptedFileTree.flush()
                webViewData.restartApp()
            }
        }
    }

    /** Whether Clear All Data closes and reopens Fauxx (see [WebViewData]), so the dialog can say so. */
    fun restartNeeded(): Boolean = runCatching { webViewData.restartNeeded() }.getOrDefault(false)

    /** One part of the wipe; a failure is logged and the rest still runs. */
    private suspend fun step(name: String, block: suspend () -> Unit) {
        runCatching { block() }.onFailure { Timber.e(it, "DataReset: $name failed") }
    }

    /** Starting and stopping the services, behind an interface so tests need no Android. */
    interface ServiceControl {
        fun stopEngineService()
        fun stopSyncService()

        class Android(private val context: Context) : ServiceControl {
            override fun stopEngineService() {
                // The same intent the Dashboard switch sends: the service cancels any pending
                // resume, stops the engine and leaves the foreground. Harmless if it is not running.
                runCatching { context.startService(PhantomForegroundService.stopIntent(context)) }
                    .onFailure { Timber.w(it, "DataReset: could not reach the engine service") }
            }

            override fun stopSyncService() = SyncForegroundService.stop(context)
        }
    }

    /**
     * WebView's service workers, behind an interface so tests need no WebView. Without
     * MULTI_PROFILE every persona browses in WebView's default profile, and no WebView call removes
     * its service workers or their caches (see [ServiceWorkerWipe]). With MULTI_PROFILE each
     * persona's profile is deleted whole with its jar, so nothing more is needed.
     */
    interface WebViewData {
        /** Arrange their deletion at the next start. True when Fauxx must restart to finish. */
        fun clearServiceWorkers(): Boolean

        /** Whether [clearServiceWorkers] needs a restart on this phone. */
        fun restartNeeded(): Boolean

        /** Close Fauxx and open it again, in a new process. */
        fun restartApp()

        class Android(private val context: Context, private val personaJars: PersonaJarStore) : WebViewData {

            override fun clearServiceWorkers(): Boolean {
                if (personaJars.isSupported) return false
                // WebView is loaded by now (the cookies were emptied through CookieManager), and
                // holds the files open until the process ends.
                ServiceWorkerWipe.requestAtNextStart(context)
                return true
            }

            override fun restartNeeded(): Boolean = !personaJars.isSupported

            override fun restartApp() {
                // A new task in its base state, then this process ends; the system starts a new one
                // for the activity, and FauxxApp deletes the service workers before WebView loads.
                // Without a launch intent, or in the background where Android refuses an activity
                // start, Fauxx just closes, and the deletion happens when it is next opened.
                context.packageManager.getLaunchIntentForPackage(context.packageName)?.component?.let { main ->
                    runCatching { context.startActivity(Intent.makeRestartActivityTask(main)) }
                        .onFailure { Timber.w(it, "DataReset: could not open Fauxx again") }
                }
                Process.killProcess(Process.myPid())
            }
        }
    }

    private companion object {
        const val ENGINE_TEARDOWN_TIMEOUT_MS = 10_000L
    }
}
