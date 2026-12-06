package com.fauxx.ui.screens

import android.os.Build

/** What the Dashboard does about notifications being off. */
internal enum class NotificationPrompt {
    /** Nothing: notifications are on, the engine is off, or the state is not known yet. */
    NONE,

    /** Ask for the permission now, once, on its own. */
    ASK,

    /** Show the notice; its button asks for the permission again. */
    NOTICE_ASK,

    /** Show the notice; its button opens the app's notification settings. */
    NOTICE_SETTINGS,
}

/**
 * The Dashboard's notification prompt. Android 13 added a notification permission, and Fauxx
 * asked for it only when the engine was switched on, so anyone who switched it on in an older
 * version was never asked. Without it, the resume prompt after a reboot and the quiet-hours
 * notice did nothing, and nothing said so.
 *
 * With the engine on and notifications off:
 * - Android 13+, permission missing, never asked: ask once ([NotificationPrompt.ASK]).
 * - Android 13+, permission missing, Android will still show the dialog ([canAskAgain], from
 *   `shouldShowRequestPermissionRationale`): the notice, whose button asks again.
 * - Otherwise (the request is blocked, the permission is granted but notifications are turned
 *   off for the app, or Android 12 and below): the notice, whose button opens the settings.
 *
 * @param askedBefore whether Fauxx has asked before; null until it is read.
 * @param askingNow the system dialog from [NotificationPrompt.ASK] is up: nothing behind it, or
 *   the notice showed its settings button before the user had answered (v0.10.0 end-to-end test).
 */
internal fun notificationPrompt(
    engineEnabled: Boolean,
    notificationsEnabled: Boolean,
    permissionGranted: Boolean,
    askedBefore: Boolean?,
    canAskAgain: Boolean,
    sdkInt: Int = Build.VERSION.SDK_INT,
    askingNow: Boolean = false,
): NotificationPrompt {
    if (!engineEnabled || notificationsEnabled || askedBefore == null || askingNow) return NotificationPrompt.NONE
    val runtimePermission = sdkInt >= Build.VERSION_CODES.TIRAMISU
    if (runtimePermission && !permissionGranted) {
        if (!askedBefore) return NotificationPrompt.ASK
        if (canAskAgain) return NotificationPrompt.NOTICE_ASK
    }
    return NotificationPrompt.NOTICE_SETTINGS
}
