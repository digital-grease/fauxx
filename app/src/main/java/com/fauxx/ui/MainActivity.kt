package com.fauxx.ui

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.res.stringResource
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.datastore.preferences.core.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.fauxx.R
import com.fauxx.di.PreferenceKeys
import com.fauxx.di.fauxxDataStore
import com.fauxx.locale.AppLocale
import com.fauxx.sync.SyncResume
import com.fauxx.logging.BootGuard
import com.fauxx.logging.CrashDetector
import com.fauxx.service.PhantomForegroundService
import com.fauxx.ui.navigation.FauxxNavGraph
import com.fauxx.ui.screens.CrashReportDialog
import com.fauxx.ui.screens.LogExportSheet
import com.fauxx.ui.theme.FauxxTheme
import com.fauxx.ui.theme.ThemeMode
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject

/**
 * Single-activity entry point for Fauxx. Hosts the Compose navigation graph.
 * Shows [com.fauxx.ui.screens.OnboardingScreen] on first launch only.
 * Shows [CrashReportDialog] if the previous session crashed.
 */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject
    lateinit var crashDetector: CrashDetector

    @Inject
    lateinit var bootGuard: BootGuard

    @Inject
    lateinit var syncResume: SyncResume

    /** The language this activity was created in, below Android 13 (null: the phone's). */
    private var createdWithTag: String? = null

    /** Recreates for a language change once no popup holds focus (Android 8, see the class). */
    private val languageRecreate = FocusGatedRecreate(
        hasWindowFocus = { hasWindowFocus() },
        // Posted so the popup's removal has finished before this window goes.
        recreate = { window.decorView.post { if (!isFinishing && !isDestroyed) recreate() } },
    )

    /**
     * Below Android 13, apply the language chosen in the app ([AppLocale]) before any resource
     * is read. From Android 13 the system has already applied its per-app language and this
     * returns [newBase] unchanged.
     */
    override fun attachBaseContext(newBase: Context) {
        createdWithTag = AppLocale.load(newBase)
        super.attachBaseContext(AppLocale.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        // Below Android 13 nothing else recreates the activity when the language chosen in the
        // app changes (the pickers, or Clear All Data); the new instance applies it in
        // attachBaseContext. Only once this window has focus: recreating while the header's
        // language menu is still closing left Android 8 with no focused window (an ANR).
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            lifecycleScope.launch {
                repeatOnLifecycle(Lifecycle.State.STARTED) {
                    AppLocale.tag.collect { tag -> if (tag != createdWithTag) languageRecreate.request() }
                }
            }
        }

        // Boot-hang guard (#157): count this interactive start before anything below can
        // hang Main (reconcileEngineState → FGS → WebView pool; setContent inflation).
        // Counting here instead of FauxxApp.onCreate keeps background process starts
        // (BootReceiver, RetentionWorker, AlarmResumeReceiver) out of the counter — they
        // can never run the recordBootSuccess handler below, so counting them safe-moded
        // healthy installs (a reboot plus one idle day was enough). Repeat onCreate calls
        // in the same process (activity recreation) are ignored by the guard.
        val counted = runCatching { bootGuard.recordBootStart() }
            .onFailure { Timber.e(it, "BootGuard recordBootStart failed") }
            .getOrDefault(false)

        val inSafeMode = bootGuard.isInSafeMode()
        if (inSafeMode) {
            // Two interactive starts in a row failed to reach the success callback — the
            // most likely cause is that PhantomWebViewPool's WebView constructor is
            // hanging Main during engine startup. Force-disable Layer 2 + the engine
            // before anything tries to start them, then let startup proceed normally.
            // Arm the recovery notice only when this start actually counted: an activity
            // recreation inside the 4s success window must not re-arm the notice that
            // this same launch already consumed (duplicate toast).
            if (counted) bootGuard.markRecoveryTriggered()
            Timber.w("BootGuard: safe mode active — disabling Layer 2 and engine")
            lifecycleScope.launch {
                runCatching {
                    fauxxDataStore.edit { prefs ->
                        prefs[PreferenceKeys.LAYER2_ENABLED] = false
                        prefs[PreferenceKeys.ENABLED] = false
                    }
                }.onFailure { Timber.e(it, "Failed to write safe-mode prefs") }
            }
        }

        if (!inSafeMode) {
            reconcileEngineState(intent)
            // LAN sync as the user left it: on again if it was on, with its manual address.
            lifecycleScope.launch { syncResume.onAppOpened(this@MainActivity) }
        }

        // Surface a one-time toast to the user the first time we exit safe mode so they
        // know why Layer 2 (and the engine) were turned off.
        if (bootGuard.consumePendingRecoveryNotice()) {
            Toast.makeText(
                this,
                R.string.boot_guard_safe_mode_notice,
                Toast.LENGTH_LONG
            ).show()
        }

        // Reset the boot counter after the main thread has been responsive for
        // BOOT_SUCCESS_DELAY_MS. If main is hung before then, the callback never runs
        // and the counter survives to the next boot.
        Handler(Looper.getMainLooper()).postDelayed(
            { runCatching { bootGuard.recordBootSuccess() } },
            BootGuard.BOOT_SUCCESS_DELAY_MS
        )

        val themeFlow = fauxxDataStore.data
            .map { prefs ->
                runCatching {
                    ThemeMode.valueOf(prefs[PreferenceKeys.THEME_MODE] ?: ThemeMode.SYSTEM.name)
                }.getOrDefault(ThemeMode.SYSTEM)
            }
            .distinctUntilChanged()

        setContent {
            val themeMode by themeFlow.collectAsState(initial = ThemeMode.SYSTEM)
            FauxxTheme(mode = themeMode) {
                var showOnboarding by remember { mutableStateOf<Boolean?>(null) }
                var showCrashDialog by remember {
                    mutableStateOf(crashDetector.hasCrashReport())
                }
                var showCrashExportSheet by remember { mutableStateOf(false) }
                var crashReportContent by remember { mutableStateOf("") }

                LaunchedEffect(Unit) {
                    showOnboarding = try {
                        val prefs = fauxxDataStore.data.first()
                        !(prefs[PreferenceKeys.ONBOARDING_COMPLETED] ?: false)
                    } catch (_: Exception) {
                        true // Show onboarding as fallback if DataStore read fails
                    }
                }

                if (showCrashDialog) {
                    CrashReportDialog(
                        onDismiss = {
                            crashDetector.dismissCrashReport()
                            showCrashDialog = false
                        },
                        onShare = {
                            val report = crashDetector.readCrashReport()
                            if (report != null) {
                                crashReportContent = report
                                showCrashExportSheet = true
                            }
                            crashDetector.dismissCrashReport()
                            showCrashDialog = false
                        }
                    )
                }

                if (showCrashExportSheet) {
                    LogExportSheet(
                        title = stringResource(R.string.crash_export_sheet_title),
                        content = crashReportContent,
                        fileName = "fauxx_crash_report.txt",
                        onDismiss = { showCrashExportSheet = false }
                    )
                }

                val onboarding = showOnboarding
                if (onboarding != null) {
                    FauxxNavGraph(showOnboarding = onboarding)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        reconcileEngineState(intent)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        languageRecreate.onWindowFocusChanged(hasFocus)
    }

    /**
     * Reconcile persisted engine intent vs runtime service state on every launch.
     *
     * If the user had the engine enabled (DataStore `ENABLED=true`) but the FGS is not
     * running — e.g., after a reboot where BootReceiver couldn't post its tap-to-resume
     * notification (POST_NOTIFICATIONS denied) — start it now. Activity launch from the
     * launcher or from a notification tap is always an allowed FGS-start context on
     * Android 14+, even for specialUse-type services.
     *
     * [PoisonEngine.start] and [PhantomForegroundService.onStartCommand] are idempotent,
     * so re-dispatching `ACTION_START` when the service is already running is a no-op.
     *
     * The [EXTRA_RESUME_ENGINE] extra (set by BootReceiver's resume notification) is
     * consumed here for cleanliness; the reconcile itself is driven by the persisted
     * `ENABLED` flag, not the extra, so launcher-open works identically.
     */
    private fun reconcileEngineState(intent: Intent?) {
        intent?.removeExtra(EXTRA_RESUME_ENGINE)
        lifecycleScope.launch {
            val enabled = try {
                fauxxDataStore.data.first()[PreferenceKeys.ENABLED] ?: false
            } catch (e: Exception) {
                Timber.w(e, "Failed to read ENABLED flag during reconcile")
                return@launch
            }
            if (!enabled) return@launch
            Timber.i("Reconcile: ENABLED=true, starting PhantomForegroundService")
            try {
                ContextCompat.startForegroundService(
                    this@MainActivity,
                    PhantomForegroundService.startIntent(this@MainActivity)
                )
            } catch (e: IllegalStateException) {
                Timber.e(e, "Failed to start PhantomForegroundService on reconcile")
            } catch (e: SecurityException) {
                Timber.e(e, "Failed to start PhantomForegroundService on reconcile (SecurityException)")
            }
        }
    }

    companion object {
        /**
         * Boolean extra set by [com.fauxx.service.BootReceiver]'s resume notification.
         * Retained as a marker of the notification-tap entry path; the actual FGS start
         * is now driven by the persisted `ENABLED` flag in [reconcileEngineState], so
         * launcher-open and notification-tap share one start path.
         */
        const val EXTRA_RESUME_ENGINE = "com.fauxx.extra.RESUME_ENGINE"
    }
}
