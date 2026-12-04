package com.fauxx.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import androidx.annotation.StringRes
import com.fauxx.R
import com.fauxx.locale.AppLocale

/** The engine's foreground-service notification. */
internal const val ENGINE_CHANNEL_ID = "fauxx_engine"

/** The LAN sync foreground-service notification. */
internal const val SYNC_CHANNEL_ID = "fauxx_sync"

/**
 * Fauxx's notification channels, with their names and descriptions in the app's language.
 *
 * A channel is still created the first time something posts to it ([ensure]), so a feature
 * that is never used adds no channel to the system settings. When the language changes,
 * [relabel] renames the channels that exist: the channel's name and description are the only
 * things Android lets an app change on an existing channel, and the same id updates them.
 */
object NotificationChannels {

    private class Spec(
        val id: String,
        @StringRes val name: Int,
        @StringRes val description: Int,
        val importance: Int,
        val showBadge: Boolean,
    )

    private val specs = listOf(
        Spec(
            ENGINE_CHANNEL_ID, R.string.notification_channel_name, R.string.notification_channel_desc,
            NotificationManager.IMPORTANCE_LOW, showBadge = false
        ),
        Spec(
            SYNC_CHANNEL_ID, R.string.sync_notification_channel_name, R.string.sync_notification_channel_desc,
            NotificationManager.IMPORTANCE_LOW, showBadge = false
        ),
        Spec(
            RESUME_CHANNEL_ID, R.string.resume_channel_name, R.string.resume_channel_desc,
            NotificationManager.IMPORTANCE_DEFAULT, showBadge = true
        ),
        // LOW: a confirmation, not a prompt. It appears in the shade without a sound.
        Spec(
            QUIET_HOURS_CHANNEL_ID, R.string.quiet_hours_channel_name, R.string.quiet_hours_channel_desc,
            NotificationManager.IMPORTANCE_LOW, showBadge = false
        ),
        Spec(
            METERED_WIFI_CHANNEL_ID, R.string.metered_wifi_channel_name, R.string.metered_wifi_channel_desc,
            NotificationManager.IMPORTANCE_LOW, showBadge = false
        ),
    )

    /** Every channel id Fauxx uses. */
    val ids: List<String> get() = specs.map { it.id }

    /** Create the channel [id] (or update its name to the current language). */
    fun ensure(context: Context, id: String) {
        val spec = specs.firstOrNull { it.id == id } ?: error("Unknown notification channel $id")
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(build(spec, AppLocale.localizedContext(context)))
    }

    /**
     * Rename the channels that already exist, with text from [text]: a context in the new
     * language, since the system may not have applied it yet when this runs.
     */
    fun relabel(context: Context, text: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        specs.filter { manager.getNotificationChannel(it.id) != null }
            .forEach { manager.createNotificationChannel(build(it, text)) }
    }

    private fun build(spec: Spec, text: Context) =
        NotificationChannel(spec.id, text.getString(spec.name), spec.importance).apply {
            description = text.getString(spec.description)
            setShowBadge(spec.showBadge)
        }
}
