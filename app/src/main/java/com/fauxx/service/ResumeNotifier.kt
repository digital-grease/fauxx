package com.fauxx.service

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.fauxx.R
import com.fauxx.locale.AppLocale
import com.fauxx.ui.MainActivity
import timber.log.Timber

/**
 * Shared helper that posts the "Tap to resume protection" notification.
 *
 * Used by:
 * - [BootReceiver] after device reboot / app update
 * - [ResumeWorker] after the engine was voluntarily stopped during a long constraint
 *   pause (quiet hours, prolonged no-usable-network/battery pause).
 * - [PhantomForegroundService] when an FGS start is denied, as a recovery prompt (#156).
 * - [EngineReconcileWorker] when the engine should be running but isn't (a dropped
 *   resume alarm/work), as the watchdog recovery prompt (#156).
 *
 * Tapping the notification opens [MainActivity], which reconciles state from the persisted
 * ENABLED flag and re-starts [PhantomForegroundService] from user interaction — an
 * always-allowed FGS-start context on Android 14+.
 *
 * Centralised here so the channel ID, notification ID, copy, and PendingIntent flags
 * stay consistent across all entry points. A single [RESUME_NOTIFICATION_ID] means
 * re-posts replace rather than stack.
 */
internal const val RESUME_CHANNEL_ID = "fauxx_resume"
internal const val RESUME_NOTIFICATION_ID = 42

/**
 * Post the tap-to-resume notification. No-op when notifications are not permitted
 * (e.g., POST_NOTIFICATIONS denied on Android 13+).
 */
fun postResumeNotification(context: Context) {
    NotificationChannels.ensure(context, RESUME_CHANNEL_ID)
    val notification = buildResumeNotification(context)

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        !NotificationManagerCompat.from(context).areNotificationsEnabled()
    ) {
        Timber.w("POST_NOTIFICATIONS not granted; skipping resume notification")
        return
    }
    try {
        NotificationManagerCompat.from(context)
            .notify(RESUME_NOTIFICATION_ID, notification)
    } catch (e: SecurityException) {
        Timber.w(e, "Failed to post resume notification (SecurityException)")
    }
}

/**
 * Withdraw the tap-to-resume notification: the engine is running, so there is nothing to resume.
 * On Android 15+ a force-stopped app gets BOOT_COMPLETED when it is next launched, so
 * [BootReceiver] posted it while the launch's own reconcile was starting the engine, and it stayed
 * beside the running engine (the v0.10.0 rc4 re-check, Android 16).
 */
fun withdrawResumeNotification(context: Context) {
    runCatching { NotificationManagerCompat.from(context).cancel(RESUME_NOTIFICATION_ID) }
        .onFailure { Timber.w(it, "Failed to withdraw the resume notification") }
}

/**
 * The tap-to-resume notification, in the app's language: a receiver's or service's own
 * context is in the phone's language below Android 13.
 */
internal fun buildResumeNotification(context: Context): Notification {
    val text = AppLocale.localizedContext(context)

    val tapIntent = Intent(context, MainActivity::class.java).apply {
        action = Intent.ACTION_MAIN
        // Constructor form `Intent(context, MainActivity::class.java)` already calls
        // setComponent() internally, but CodeQL's implicit-PendingIntent analysis
        // (CWE-927) doesn't always track the constructor as a component-setter and
        // flags Intent.ACTION_MAIN as implicit even when the target class is set.
        // setPackage() is unambiguously explicit and satisfies both the rule and the
        // OWASP Android Mobile Top 10 hardening guidance for PendingIntents.
        setPackage(context.packageName)
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        putExtra(MainActivity.EXTRA_RESUME_ENGINE, true)
    }
    val pendingFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    val bodyPendingIntent = PendingIntent.getActivity(context, 0, tapIntent, pendingFlags)

    // #121: the "Start" action starts the service HEADLESSLY via a broadcast to
    // StartEngineReceiver — a notification-action tap is an allowed FGS-start context on
    // Android 14+, so it doesn't open the app the way the body tap does. (The v0.3.1 Start
    // action reused the body's getActivity intent and merely reopened the app, which is the
    // bug this fixes.)
    val startActionIntent = Intent(context, StartEngineReceiver::class.java).apply {
        action = StartEngineReceiver.ACTION_START_ENGINE
        // Explicit target package — defensive against implicit-PendingIntent flags (CWE-927).
        setPackage(context.packageName)
    }
    val startActionPendingIntent =
        PendingIntent.getBroadcast(context, 1, startActionIntent, pendingFlags)

    return NotificationCompat.Builder(context, RESUME_CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle(text.getString(R.string.notification_title))
        .setContentText(text.getString(R.string.resume_notification_text))
        .setPriority(NotificationCompat.PRIORITY_DEFAULT)
        .setContentIntent(bodyPendingIntent)
        .addAction(
            R.drawable.ic_notification,
            text.getString(R.string.resume_notification_action_start),
            startActionPendingIntent
        )
        .setAutoCancel(true)
        // The reconcile watchdog (#156) can re-post this every few hours while the engine
        // stays stopped; alert only on the first post so repeats update silently.
        .setOnlyAlertOnce(true)
        .build()
}
