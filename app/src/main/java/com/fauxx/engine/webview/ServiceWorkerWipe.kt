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
 * cookies through CookieManager), so the files are deleted at the next start ([runAtStart],
 * called by FauxxApp before anything loads WebView).
 *
 * Service workers are turned away since [ServiceWorkerRefusal] (#422), so the first start after that
 * update deletes every worker installed before it, in every persona's profile. Left alone, one would
 * still answer for its site, with no way to fetch anything: its pages stayed blank on WebView 158,
 * and Fauxx took the visits for good ones.
 */
object ServiceWorkerWipe {

    private const val PREFS = "fauxx_webview_wipe"
    private const val KEY = "service_workers"

    /** Set once the workers from before [ServiceWorkerRefusal] are gone. */
    private const val KEY_OLD_WORKERS_GONE = "old_service_workers_gone"

    /** Ask for the wipe at the next start. Written before returning, as a restart follows. */
    fun requestAtNextStart(context: Context) {
        prefs(context).edit(commit = true) { putBoolean(KEY, true) }
    }

    /** Whether a wipe waits for the next start. */
    fun isRequested(context: Context): Boolean = prefs(context).getBoolean(KEY, false)

    /**
     * At start, before anything loads WebView: run a requested wipe, and the one for the workers from
     * before they were turned away, then remember that it is done. A wipe that could not delete
     * everything runs again at the next start. Returns the number of directories deleted.
     */
    fun runAtStart(context: Context): Int {
        if (!isRequested(context) && prefs(context).getBoolean(KEY_OLD_WORKERS_GONE, false)) return 0
        val deleted = wipe(context)
        if (directories(context).isEmpty()) {
            prefs(context).edit(commit = true) {
                remove(KEY)
                putBoolean(KEY_OLD_WORKERS_GONE, true)
            }
        }
        return deleted
    }

    /**
     * Delete the service-worker directories ([directories]). Only while WebView is not loaded in this
     * process. Returns the number deleted.
     */
    fun wipe(context: Context): Int = directories(context).count { it.deleteRecursively() }

    /**
     * The service-worker directory of every WebView data directory the app has (`app_webview`, and
     * `app_webview_<suffix>` from Android 9), in both layouts: directly inside it (older WebViews) and
     * inside each of its profiles (`Default`, and `Profile 1`, `Profile 2`... for the personas).
     */
    private fun directories(context: Context): List<File> {
        val dataDir = context.applicationInfo.dataDir?.let(::File) ?: return emptyList()
        val roots = dataDir.listFiles { file -> file.isDirectory && file.name.startsWith("app_webview") }.orEmpty()
        return roots.flatMap { root -> listOf(root) + root.listFiles(File::isDirectory).orEmpty() }
            .map { File(it, "Service Worker") }
            .filter(File::exists)
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
