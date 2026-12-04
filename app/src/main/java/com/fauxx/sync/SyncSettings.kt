package com.fauxx.sync

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import com.fauxx.di.PreferenceKeys
import com.fauxx.service.SyncForegroundService
import com.fauxx.sync.wire.SyncConstants
import com.fauxx.sync.transport.TcpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What LAN sync remembers across restarts: whether the user left it on, and the manual peer
 * address (#213). Both used to live only in memory, so the end-to-end test found sync off and
 * the address gone after every restart.
 */
@Singleton
class SyncSettings @Inject constructor(
    private val dataStore: DataStore<Preferences>,
) {
    data class Stored(val enabled: Boolean, val manualPeer: String?)

    suspend fun read(): Stored {
        val prefs = dataStore.data.first()
        return Stored(
            enabled = prefs[PreferenceKeys.SYNC_ENABLED] ?: false,
            manualPeer = prefs[PreferenceKeys.SYNC_MANUAL_PEER]?.takeIf { it.isNotBlank() },
        )
    }

    suspend fun setEnabled(enabled: Boolean) {
        dataStore.edit { it[PreferenceKeys.SYNC_ENABLED] = enabled }
    }

    /** Store the manual peer as "host:port", or forget it with null. */
    suspend fun setManualPeer(hostPort: String?) {
        dataStore.edit {
            if (hostPort.isNullOrBlank()) it.remove(PreferenceKeys.SYNC_MANUAL_PEER)
            else it[PreferenceKeys.SYNC_MANUAL_PEER] = hostPort
        }
    }

    /** Forget both (Clear All Data). */
    suspend fun clear() {
        dataStore.edit {
            it.remove(PreferenceKeys.SYNC_ENABLED)
            it.remove(PreferenceKeys.SYNC_MANUAL_PEER)
        }
    }
}

/**
 * Puts LAN sync back as the user left it, when the app opens: the manual peer address goes back
 * into [TcpClient], and if sync was on and is not running, the service starts again. Only from
 * the app, never at boot: sync matters only while the user is there, and a background start of
 * the foreground service is not allowed on current Android.
 */
class SyncResume @Inject constructor(
    private val settings: SyncSettings,
    private val tcpClient: TcpClient,
) {
    /** Returns true if it started the service. */
    suspend fun onAppOpened(
        context: Context,
        isRunning: () -> Boolean = { SyncForegroundService.isRunning },
        start: (Context) -> Unit = SyncForegroundService::start,
    ): Boolean {
        val stored = runCatching { settings.read() }.getOrElse {
            Timber.w(it, "SyncResume: could not read the sync settings")
            return false
        }
        restoreManualPeer(stored.manualPeer)
        if (!stored.enabled || isRunning()) return false
        return runCatching { start(context) }
            .onFailure { Timber.w(it, "SyncResume: could not start LAN sync") }
            .isSuccess
    }

    /** Put the stored manual address back into [TcpClient], if there is one and it parses. */
    suspend fun restoreManualPeer() = restoreManualPeer(settings.read().manualPeer)

    private suspend fun restoreManualPeer(hostPort: String?) {
        if (hostPort == null || tcpClient.manualFallback() != null) return
        val addr = withContext(Dispatchers.IO) { TcpClient.parseHostPort(hostPort, SyncConstants.DEFAULT_SYNC_PORT) }
        if (addr != null) tcpClient.setManualFallback(addr)
    }
}
