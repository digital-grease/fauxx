package com.fauxx.service

import android.content.Context
import androidx.core.content.ContextCompat
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import com.fauxx.di.PreferenceKeys
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.first
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Starts a switched-on engine whose service is not running, so it decides afresh whether it may
 * run, as opening the app does ([com.fauxx.ui.MainActivity]'s reconcile).
 *
 * For a change to a setting the engine's pause depends on. A running engine re-reads its profile
 * on every pass, but one that has resigned waits on a resume set for the old settings: widening the
 * active hours to take in the present left it off, with the dashboard still giving the old opening
 * time, until the app was next opened. If the engine still may not run, it resigns again at once,
 * with a resume set for the new settings.
 */
@Singleton
class EngineRecheck @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dataStore: DataStore<Preferences>,
) {

    suspend fun startIfResigned() {
        if (PhantomForegroundService.isRunning) return
        val enabled = try {
            dataStore.data.first()[PreferenceKeys.ENABLED] ?: false
        } catch (e: Exception) {
            Timber.w(e, "Could not read whether protection is on")
            return
        }
        if (!enabled) return
        Timber.i("A setting the engine's pause depends on changed while it was off; starting it to check again")
        try {
            ContextCompat.startForegroundService(context, PhantomForegroundService.startIntent(context))
        } catch (e: IllegalStateException) {
            Timber.e(e, "Could not start the engine after a settings change")
        } catch (e: SecurityException) {
            Timber.e(e, "Could not start the engine after a settings change (SecurityException)")
        }
    }
}
