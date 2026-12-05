package com.fauxx.ui.sync

import android.content.Context
import android.graphics.Bitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fauxx.R
import com.fauxx.locale.AppLocale
import com.fauxx.sync.SyncSettings
import com.fauxx.data.model.SyntheticPersona
import com.fauxx.service.SyncForegroundService
import com.fauxx.sync.data.PairedPeer
import com.fauxx.sync.data.PairedPeerRepository
import com.fauxx.sync.data.ReceivedPersona
import com.fauxx.sync.data.SyncPersonaStore
import com.fauxx.sync.discovery.DiscoveredPeer
import com.fauxx.sync.discovery.NsdDiscovery
import com.fauxx.sync.pairing.PairingManager
import com.fauxx.sync.pairing.QrRenderer
import com.fauxx.sync.transport.TcpClient
import com.fauxx.sync.wire.SyncConstants
import com.fauxx.targeting.layer3.PersonaHistoryDao
import com.fauxx.targeting.layer3.SyncedPersonaRefusal
import com.fauxx.targeting.layer3.syncedPersonaRefusal
import com.google.gson.Gson
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** Immutable UI state for the Sync screen. */
data class SyncUiState(
    val syncEnabled: Boolean = false,
    val fingerprint: String? = null,
    val qrBitmap: Bitmap? = null,
    val myPayload: String? = null,
    val statusMessage: String? = null,
    val lastImport: String? = null,
    /** The stored manual peer address, "host:port", or null (#213). */
    val manualPeer: String? = null,
)

/**
 * Drives the Sync screen (E13 #178): exposes this device's fingerprint + QR, the paired-peer and
 * discovered-peer flows, and the enable/disable, pair, revoke, and push actions. Enabling sync
 * starts the [SyncForegroundService] (which owns the listener/discovery/multicast lifecycle).
 */
@HiltViewModel
class SyncViewModel @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val pairingManager: PairingManager,
    private val pairedPeerRepository: PairedPeerRepository,
    private val tcpClient: TcpClient,
    nsdDiscovery: NsdDiscovery,
    syncPersonaStore: SyncPersonaStore,
    private val personaHistoryDao: PersonaHistoryDao,
    private val syncSettings: SyncSettings,
) : ViewModel() {

    private val gson = Gson()

    /** Status text in the app's language, which the application context lacks below Android 13. */
    private val text: Context get() = AppLocale.localizedContext(appContext)

    private val _uiState = MutableStateFlow(SyncUiState())
    val uiState: StateFlow<SyncUiState> = _uiState.asStateFlow()

    val pairedPeers: StateFlow<List<PairedPeer>> =
        pairedPeerRepository.observeAll()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val discoveredPeers: StateFlow<List<DiscoveredPeer>> = nsdDiscovery.discoveredPeers

    init {
        // #213: seed the toggle from the REAL service state so re-entering the screen (or a fresh
        // process) reflects whether a session is actually running, not the stale OFF default.
        _uiState.value = _uiState.value.copy(syncEnabled = SyncForegroundService.isRunning)
        // The manual peer address survives restarts now; show the stored one.
        viewModelScope.launch {
            val stored = runCatching { syncSettings.read().manualPeer }.getOrNull()
            _uiState.value = _uiState.value.copy(manualPeer = stored)
        }
        // Load this device's identity-derived display values off the main thread.
        viewModelScope.launch {
            val payload = pairingManager.myPairingPayload()
            val fingerprint = pairingManager.myFingerprint()
            val bitmap = withContext(Dispatchers.Default) { QrRenderer.render(payload) }
            _uiState.value = _uiState.value.copy(
                fingerprint = fingerprint,
                qrBitmap = bitmap,
                myPayload = payload.encode()
            )
        }
        // Surface inbound synced personas as a transparency notice (persistence is the gate).
        syncPersonaStore.observeLatest()
            .onEach { received ->
                received?.let { _uiState.value = _uiState.value.copy(lastImport = receivedNotice(text, it)) }
            }
            .launchIn(viewModelScope)
    }

    /**
     * Re-sync the toggle with the real service state (#213). Called on screen resume so the toggle
     * reflects an externally-stopped session (e.g. the notification's Stop action) instead of a
     * stale ON.
     */
    fun refreshSyncEnabledState() {
        val running = SyncForegroundService.isRunning
        if (_uiState.value.syncEnabled != running) {
            _uiState.value = _uiState.value.copy(syncEnabled = running)
        }
    }

    /**
     * Set (or clear, on blank input) a manual peer IP[:port] used as a last-resort route when mDNS
     * discovery is blocked by a VPN/proxy app or Wi-Fi AP client-isolation (#213). The sealed
     * channel still authenticates by paired key, so a wrong address simply fails to deliver.
     */
    fun setManualPeerAddress(input: String) {
        viewModelScope.launch {
            if (input.isBlank()) {
                tcpClient.setManualFallback(null)
                withContext(NonCancellable) { syncSettings.setManualPeer(null) }
                _uiState.value = _uiState.value.copy(
                    manualPeer = null,
                    statusMessage = text.getString(R.string.sync_status_manual_ip_cleared)
                )
                return@launch
            }
            val addr = withContext(Dispatchers.IO) {
                TcpClient.parseHostPort(input, SyncConstants.DEFAULT_SYNC_PORT)
            }
            if (addr == null) {
                _uiState.value = _uiState.value.copy(
                    statusMessage = text.getString(R.string.sync_status_manual_ip_invalid)
                )
                return@launch
            }
            tcpClient.setManualFallback(addr)
            val hostPort = "${addr.hostString}:${addr.port}"
            withContext(NonCancellable) { syncSettings.setManualPeer(hostPort) }
            _uiState.value = _uiState.value.copy(
                manualPeer = hostPort,
                statusMessage = text.getString(R.string.sync_status_manual_ip_set, hostPort)
            )
        }
    }

    /** Enable or disable the LAN sync session (starts/stops the foreground service). */
    fun setSyncEnabled(enabled: Boolean) {
        if (enabled) SyncForegroundService.start(appContext) else SyncForegroundService.stop(appContext)
        // Remembered, so the app starts sync again when it next opens. Not cancelled by leaving
        // the screen right after the switch (#366).
        viewModelScope.launch(NonCancellable) {
            runCatching { syncSettings.setEnabled(enabled) }
        }
        _uiState.value = _uiState.value.copy(
            syncEnabled = enabled,
            statusMessage = text.getString(
                if (enabled) R.string.sync_status_enabled else R.string.sync_status_stopped
            )
        )
    }

    /** Complete pairing from a scanned or pasted base64url payload string. */
    fun completePairing(payload: String) {
        viewModelScope.launch {
            val result = runCatching { pairingManager.completePairing(payload) }
            _uiState.value = _uiState.value.copy(
                statusMessage = result.fold(
                    onSuccess = { text.getString(R.string.sync_status_paired, it.name, it.fingerprint) },
                    onFailure = { text.getString(R.string.sync_status_pair_failed, it.message ?: "") }
                )
            )
        }
    }

    /** Revoke a paired peer. */
    fun revoke(peer: PairedPeer) {
        viewModelScope.launch {
            pairedPeerRepository.unpair(peer.publicKey)
            _uiState.value = _uiState.value.copy(
                statusMessage = text.getString(R.string.sync_status_removed, peer.name)
            )
        }
    }

    /** Push the most recent locally-generated persona to every paired peer. */
    fun pushCurrentPersonaToAll() {
        viewModelScope.launch {
            // #213: routes only populate while the session runs, so pushing with sync disabled
            // deterministically failed with a confusing "no route" error. Tell the user plainly.
            if (!_uiState.value.syncEnabled) {
                _uiState.value = _uiState.value.copy(
                    statusMessage = text.getString(R.string.sync_status_push_requires_enabled)
                )
                return@launch
            }
            val peers = pairedPeers.value
            if (peers.isEmpty()) {
                _uiState.value = _uiState.value.copy(
                    statusMessage = text.getString(R.string.sync_status_no_peers)
                )
                return@launch
            }
            val persona = latestLocalPersona()
            if (persona == null) {
                _uiState.value = _uiState.value.copy(
                    statusMessage = text.getString(R.string.sync_status_no_persona)
                )
                return@launch
            }
            val result = tcpClient.pushPersonaToAll(persona, peers)
            val message = if (result.failedPeerNames.isEmpty()) {
                text.getString(R.string.sync_status_push_result, result.sent, peers.size)
            } else {
                text.getString(
                    R.string.sync_status_push_result_failures,
                    result.sent, peers.size, result.failedPeerNames.joinToString()
                )
            }
            _uiState.value = _uiState.value.copy(statusMessage = message)
        }
    }

    private suspend fun latestLocalPersona(): SyntheticPersona? = withContext(Dispatchers.IO) {
        activeLocalPersona(personaHistoryDao, gson)
    }
}

/**
 * The persona this device uses now: the one stored last, as
 * [com.fauxx.targeting.layer3.PersonaRotationLayer] restores it. Not the newest by `createdAt`: a
 * persona adopted from a paired device keeps the sender's `createdAt`, so a push sent the newest
 * locally made persona instead, and two devices pushing to each other swapped personas.
 */
internal suspend fun activeLocalPersona(dao: PersonaHistoryDao, gson: Gson): SyntheticPersona? =
    dao.getRecentByInsertOrder(0L).firstNotNullOfOrNull {
        runCatching { gson.fromJson(it.personaJson, SyntheticPersona::class.java) }.getOrNull()
    }

/**
 * The Sync screen's notice for the persona received last. It said "Imported" also for one that was
 * refused, while the dashboard kept the old persona and nothing said why. The rule is applied as it
 * stood when the persona arrived, so the notice does not change as time passes.
 */
internal fun receivedNotice(text: Context, received: ReceivedPersona): String {
    val (persona, receivedAt) = received
    val res = when (syncedPersonaRefusal(persona, receivedAt)) {
        null -> R.string.sync_status_imported
        SyncedPersonaRefusal.EXPIRED -> R.string.sync_status_not_used_expired
        SyncedPersonaRefusal.EXPIRES_TOO_LATE -> R.string.sync_status_not_used_clock
    }
    return text.getString(res, persona.name, persona.id.take(8))
}
