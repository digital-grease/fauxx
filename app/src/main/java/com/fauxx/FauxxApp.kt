package com.fauxx

import android.app.Application
import android.content.Context
import android.os.Build
import android.util.Log
import android.webkit.WebView
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.fauxx.engine.modules.MockLocationProviderCleaner
import com.fauxx.engine.webview.ServiceWorkerWipe
import com.fauxx.locale.AppLocale
import com.fauxx.locale.LocaleManager
import com.fauxx.service.EngineReconcileWorker
import com.fauxx.service.RetentionWorker
import java.util.concurrent.TimeUnit
import com.fauxx.logging.CrashReportWriter
import com.fauxx.logging.EncryptedFileTree
import dagger.hilt.android.HiltAndroidApp
import timber.log.Timber
import javax.inject.Inject

/**
 * Application class for Fauxx. Serves as the Hilt entry point and configures WorkManager
 * with Hilt worker factory for dependency injection in background workers.
 */
@HiltAndroidApp
class FauxxApp : Application(), Configuration.Provider {

    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    @Inject
    lateinit var encryptedFileTree: EncryptedFileTree

    @Inject
    lateinit var crashReportWriter: CrashReportWriter

    @Inject
    lateinit var mockLocationProviderCleaner: MockLocationProviderCleaner

    /**
     * Injected so it exists from the start of every process: it keeps [AppLocale]'s mirror of
     * the chosen language in step with DataStore, also for a receiver or worker that runs with
     * no activity.
     */
    @Inject
    lateinit var localeManager: LocaleManager

    /**
     * Read the language chosen in the app once, for [AppLocale]'s users in this process.
     *
     * The application's own resources are deliberately NOT replaced with localized ones: on
     * Android 8 WebView adds its package to the application's base AssetManager when it loads,
     * then looks the package up through the application's resources, and a replaced Resources
     * without it crashed the app at start ("Package not found: com.android.chrome"). Text built
     * outside an activity reads [AppLocale.localizedContext] instead.
     */
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        AppLocale.load(base)
    }

    /** A language chosen for Fauxx in the system's settings arrives as a configuration change. */
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::localeManager.isInitialized) localeManager.onConfigurationChanged()
    }

    override fun onCreate() {
        super.onCreate()

        // Give Fauxx's WebViews their own on-disk data directory, separate from the platform's
        // default WebView store, so the phantom browsing pool's cookies and DOM storage share no
        // state with any other WebView (finding #4). Must run before the first WebView is ever
        // constructed in this process; nothing here creates one before this point. API 28+.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                WebView.setDataDirectorySuffix("fauxx_phantom")
            } catch (e: IllegalStateException) {
                // Thrown only if a WebView was already created in this process — should not happen
                // this early, but never let it crash startup.
                Log.e("FauxxApp", "setDataDirectorySuffix after a WebView already existed", e)
            }
        }

        // Sweep any orphaned system mock-location provider left by a previous process that was
        // killed before it could tear down — OEM battery manager, OOM, or swipe-away (finding #6 /
        // issue #66). Safe here: the engine has not started in this fresh process, so this can only
        // remove a stale provider, never an active one. Runs on every cold start, so an orphan can
        // never outlive a single app restart even when no teardown callback fired.
        try {
            mockLocationProviderCleaner.clearOrphanedProvider()
        } catch (e: Exception) {
            Log.e("FauxxApp", "Orphaned mock-location sweep failed", e)
        }

        // Load SQLCipher native library early, before any Room database access.
        // Must happen at app startup — not lazily in a Hilt provider — to avoid
        // UnsatisfiedLinkError when a DAO is accessed before the DB singleton is created.
        try {
            System.loadLibrary("sqlcipher")
        } catch (e: UnsatisfiedLinkError) {
            Log.e("FauxxApp", "Failed to load SQLCipher native library", e)
            throw e
        }

        // Plant Timber trees: DebugTree for logcat in debug builds, EncryptedFileTree always.
        if (BuildConfig.DEBUG) {
            Timber.plant(Timber.DebugTree())
        }
        try {
            Timber.plant(encryptedFileTree)
        } catch (e: Exception) {
            Log.e("FauxxApp", "Failed to initialize encrypted file logging", e)
        }

        // WebView's service workers can only be deleted here, before WebView loads (nothing above
        // loads it): once after the update that turns them away (#422), and after Clear All Data on a
        // WebView without MULTI_PROFILE, which restarts Fauxx to get here (DataReset.WebViewData).
        try {
            val deleted = ServiceWorkerWipe.runAtStart(this)
            if (deleted > 0) Timber.i("Deleted WebView's service workers ($deleted)")
        } catch (e: Exception) {
            Timber.e(e, "Could not delete WebView's service workers")
        }

        // NOTE: the boot-hang guard counter is incremented in MainActivity.onCreate, not
        // here. Counting every process start safe-moded healthy installs, because
        // background starts (BootReceiver, RetentionWorker, AlarmResumeReceiver) can
        // never reach the success callback that resets the counter (issue #157).

        // Install crash handler that writes stack trace + recent logs to a file.
        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            crashReportWriter.writeCrashReport(throwable)
            defaultHandler?.uncaughtException(thread, throwable)
        }

        // Schedule the daily action-log retention prune (issue #73). KEEP so an existing
        // schedule survives cold starts; the worker re-reads the user's retention setting each
        // run, so a changed value takes effect on the next daily prune.
        try {
            WorkManager.getInstance(this).enqueueUniquePeriodicWork(
                RetentionWorker.WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<RetentionWorker>(1, TimeUnit.DAYS).build()
            )
        } catch (e: Exception) {
            Log.e("FauxxApp", "Failed to schedule log retention worker", e)
        }

        // Schedule the engine-reconcile watchdog (issue #156). If the auto-resume alarm/work was
        // dropped (alarm-blocking OEM, force-stop, a kill before re-arming), the engine can stay
        // off while ENABLED=true with nothing to revive it. This periodic check posts the
        // tap-to-resume notification when the engine should be running but isn't, bounding
        // "silently off forever" to a few hours. KEEP so it survives cold starts — note that
        // KEEP also means a future change to the 6h period won't take effect on existing
        // installs until the work is cleared; switch to UPDATE if the cadence is ever retuned.
        try {
            WorkManager.getInstance(this).enqueueUniquePeriodicWork(
                EngineReconcileWorker.WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<EngineReconcileWorker>(6, TimeUnit.HOURS).build()
            )
        } catch (e: Exception) {
            Log.e("FauxxApp", "Failed to schedule engine reconcile worker", e)
        }
    }

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()
}
