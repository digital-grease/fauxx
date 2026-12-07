package com.fauxx.engine.webview

import android.content.Context
import androidx.core.content.edit
import java.io.File

/**
 * Deletes the service workers WebView keeps for Fauxx, with their scripts and caches
 * (CacheStorage lives inside the same directory).
 *
 * Without MULTI_PROFILE every persona browses in WebView's default profile, and no WebView call
 * removes its service workers: WebView 69's `WebStorage.deleteAllData` leaves them, so after Clear
 * All Data the v0.10.0 rc4 re-check still found a site's worker registration and its offline
 * cache, which a site can keep an identifier in. Chromium holds this storage open for the life of
 * the process once WebView has loaded, and Clear All Data has loaded it by then (it empties the
 * cookies through CookieManager), so the files are deleted at the next start ([runIfRequested],
 * called by FauxxApp before anything loads WebView).
 */
object ServiceWorkerWipe {

    private const val PREFS = "fauxx_webview_wipe"
    private const val KEY = "service_workers"

    /** Ask for the wipe at the next start. Written before returning, as a restart follows. */
    fun requestAtNextStart(context: Context) {
        prefs(context).edit(commit = true) { putBoolean(KEY, true) }
    }

    /** Whether a wipe waits for the next start. */
    fun isRequested(context: Context): Boolean = prefs(context).getBoolean(KEY, false)

    /**
     * At start, before anything loads WebView: run a requested wipe, then forget the request.
     * Returns the number of directories deleted.
     */
    fun runIfRequested(context: Context): Int {
        if (!isRequested(context)) return 0
        val deleted = wipe(context)
        prefs(context).edit(commit = true) { remove(KEY) }
        return deleted
    }

    /**
     * Delete the service-worker directory of every WebView data directory the app has
     * (`app_webview`, and `app_webview_<suffix>` from Android 9), in both layouts: directly inside
     * it (older WebViews) and inside its `Default` profile. Only while WebView is not loaded in
     * this process. Returns the number of directories deleted.
     */
    fun wipe(context: Context): Int {
        val dataDir = context.applicationInfo.dataDir?.let(::File) ?: return 0
        val roots = dataDir.listFiles { file -> file.isDirectory && file.name.startsWith("app_webview") }.orEmpty()
        return roots.sumOf { root ->
            listOf(File(root, "Service Worker"), File(root, "Default/Service Worker"))
                .count { it.exists() && it.deleteRecursively() }
        }
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
