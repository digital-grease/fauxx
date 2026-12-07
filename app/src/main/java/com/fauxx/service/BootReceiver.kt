package com.fauxx.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.fauxx.data.model.PoisonProfile
import com.fauxx.di.PreferenceKeys
import com.fauxx.di.fauxxDataStore
import com.fauxx.engine.EngineState
import com.fauxx.engine.scheduling.AllowedHours
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import java.util.Calendar

/**
 * Handles post-reboot / post-update resumption of the [PhantomForegroundService].
 *
 * Android 14+ (targetSdk 36) forbids starting the foreground service from any
 * BOOT_COMPLETED context chain — including WorkManager expedited work triggered by boot.
 * So instead of auto-restarting the FGS, we post a "tap to resume protection" notification.
 * Tapping it opens [com.fauxx.ui.MainActivity] with `EXTRA_RESUME_ENGINE`, and the engine
 * starts from user interaction — always an allowed FGS-start context.
 *
 * Nothing happens unless:
 *  - [PreferenceKeys.ENABLED] was true pre-reboot, AND
 *  - [PreferenceKeys.RESUME_ON_BOOT] is true (user-controlled toggle in Settings).
 *
 * Then it depends on the time ([bootAction]):
 *  - Inside the active hours: the tap-to-resume notification ([postResumeNotification]).
 *  - Outside them: the resume is armed for the opening through [ResumeScheduler], the same
 *    call the engine makes at the close. A reboot loses that alarm, and asking for a tap in
 *    the middle of the night only started an engine that paused again at once, and left it
 *    off in the morning when the tap never came. With an exact alarm the engine now starts by
 *    itself at the opening; without one, the tap notification comes then.
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        Timber.i("Boot/update received, checking if engine should resume")

        // Off the main thread (this was runBlocking on it), with goAsync keeping the receiver
        // alive. The timeout stays inside the broadcast's ~10 s budget. pending is null when a
        // test calls onReceive directly.
        val appContext = context.applicationContext
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            try {
                withTimeoutOrNull(HANDLE_TIMEOUT_MS) { handle(appContext) }
                    ?: Timber.w("BootReceiver: timed out before deciding")
            } catch (e: Exception) {
                Timber.w(e, "BootReceiver: failed")
            } finally {
                pending?.finish()
            }
        }
    }

    /** Read the settings and act on them. Returns what it did, for tests. */
    internal suspend fun handle(
        context: Context,
        nowMs: Long = System.currentTimeMillis(),
        scheduler: ResumeScheduler = ResumeScheduler(context),
    ): BootAction {
        val prefs = context.fauxxDataStore.data.first()
        val defaults = PoisonProfile()
        val start = prefs[PreferenceKeys.ALLOWED_HOURS_START] ?: defaults.allowedHoursStart
        val end = prefs[PreferenceKeys.ALLOWED_HOURS_END] ?: defaults.allowedHoursEnd
        val action = bootAction(
            engineRunning = PhantomForegroundService.isRunning,
            wasEnabled = prefs[PreferenceKeys.ENABLED] ?: false,
            resumeOnBoot = prefs[PreferenceKeys.RESUME_ON_BOOT] ?: true,
            nowMs = nowMs,
            start = start,
            end = end,
        )
        when (action) {
            BootAction.NOTHING -> Timber.i("Engine running, disabled, or resume-on-boot off; no action")
            BootAction.NOTIFY -> {
                Timber.i("Engine was enabled pre-reboot; posting resume notification")
                postResumeNotification(context)
            }
            BootAction.ARM_RESUME -> {
                val at = AllowedHours.nextStartMs(nowMs, start)
                Timber.i("Outside active hours; arming the resume for $at")
                scheduler.schedule(ResumeSpec.AtTime(at), EngineState.PAUSED_QUIET_HOURS)
                // The dashboard's "back at" record, written before the receiver lets go.
                scheduler.awaitRecorded()
            }
        }
        return action
    }

    private companion object {
        const val HANDLE_TIMEOUT_MS = 8_000L
    }
}

/** What [BootReceiver] does after a reboot or an update. */
internal enum class BootAction { NOTHING, NOTIFY, ARM_RESUME }

/**
 * [BootReceiver]'s decision, pure so it can be tested at any hour. Nothing for an engine that
 * already runs: on Android 15+ a force-stopped app gets BOOT_COMPLETED when it is next launched,
 * while that launch is starting the engine.
 */
internal fun bootAction(
    wasEnabled: Boolean,
    resumeOnBoot: Boolean,
    nowMs: Long,
    start: Int,
    end: Int,
    engineRunning: Boolean = false,
): BootAction {
    if (engineRunning || !wasEnabled || !resumeOnBoot) return BootAction.NOTHING
    val hour = Calendar.getInstance().apply { timeInMillis = nowMs }.get(Calendar.HOUR_OF_DAY)
    return if (AllowedHours.isWithin(hour, start, end)) BootAction.NOTIFY else BootAction.ARM_RESUME
}
