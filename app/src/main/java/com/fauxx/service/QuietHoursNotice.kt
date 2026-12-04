package com.fauxx.service

import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.fauxx.R
import com.fauxx.locale.AppLocale
import java.util.Calendar
import com.fauxx.engine.scheduling.AllowedHours
import timber.log.Timber

/**
 * Feedback for the "Start action tapped during quiet hours" dead end (issue #198).
 *
 * Tapping **Start** outside the configured active hours does exactly the right thing: the
 * engine starts, immediately resigns with `PAUSED_QUIET_HOURS`, and arms an exact alarm for
 * the start of the next active window. But the only thing the user sees is a
 * foreground-service notification that flashes for about a second and vanishes, so a
 * correct, deliberate action reads as a no-op and gets reported as a bug.
 *
 * This posts a short, self-dismissing notice naming the time protection will actually
 * resume. The functional behavior is untouched, this only explains it.
 *
 * The text is in the app's language, and the time follows the phone's 12/24-hour setting.
 */
internal const val QUIET_HOURS_CHANNEL_ID = "fauxx_quiet_hours"
internal const val QUIET_HOURS_NOTIFICATION_ID = 43

/**
 * The hour the engine will start at when the user asks to start at [nowHour], or null when no
 * notice is warranted because the engine will genuinely run right now.
 *
 * Pure so the "stay silent inside the window" rule can be tested without a NotificationManager.
 */
internal fun quietHoursResumeHour(nowHour: Int, start: Int, end: Int): Int? =
    if (AllowedHours.isWithin(nowHour, start, end)) null else start

/**
 * The notice to show when the user asks to start at [nowHour], in the app's language, or null
 * when none is warranted.
 */
internal fun quietHoursStartNotice(context: Context, nowHour: Int, start: Int, end: Int): String? {
    val hour = quietHoursResumeHour(nowHour, start, end) ?: return null
    val text = AppLocale.localizedContext(context)
    val at = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, hour)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }
    val time = android.text.format.DateFormat.getTimeFormat(text).format(at.time)
    return text.getString(R.string.quiet_hours_notice, time)
}

/**
 * Post [quietHoursStartNotice] if one is warranted. No-op inside the active window, and
 * no-op when notifications are not permitted (POST_NOTIFICATIONS denied on Android 13+).
 */
fun postQuietHoursStartNotice(context: Context, nowHour: Int, start: Int, end: Int) {
    val message = quietHoursStartNotice(context, nowHour, start, end) ?: return

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        !NotificationManagerCompat.from(context).areNotificationsEnabled()
    ) {
        Timber.w("POST_NOTIFICATIONS not granted; skipping quiet-hours start notice")
        return
    }

    NotificationChannels.ensure(context, QUIET_HOURS_CHANNEL_ID)

    val notification = NotificationCompat.Builder(context, QUIET_HOURS_CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle(AppLocale.localizedContext(context).getString(R.string.notification_title))
        .setContentText(message)
        .setStyle(NotificationCompat.BigTextStyle().bigText(message))
        .setPriority(NotificationCompat.PRIORITY_LOW)
        .setAutoCancel(true)
        // Self-dismissing: the point is a moment of feedback, not a notification the user
        // has to clear. Android caps this at roughly its own maximum if it is too long.
        .setTimeoutAfter(QUIET_HOURS_NOTICE_TIMEOUT_MS)
        .build()

    try {
        NotificationManagerCompat.from(context).notify(QUIET_HOURS_NOTIFICATION_ID, notification)
    } catch (e: SecurityException) {
        Timber.w(e, "Failed to post quiet-hours start notice (SecurityException)")
    }
}

/** How long the notice lingers before Android removes it. */
private const val QUIET_HOURS_NOTICE_TIMEOUT_MS = 30_000L
