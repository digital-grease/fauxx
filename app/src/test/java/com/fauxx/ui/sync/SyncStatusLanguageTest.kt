package com.fauxx.ui.sync

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.fauxx.data.model.SyntheticPersona
import com.fauxx.data.querybank.CategoryPool
import com.fauxx.locale.AppLocale
import com.fauxx.sync.SyncSettings
import com.fauxx.sync.data.PairedPeerRepository
import com.fauxx.sync.data.ReceivedPersona
import com.fauxx.sync.data.SyncPersonaStore
import com.fauxx.sync.discovery.NsdDiscovery
import com.fauxx.sync.pairing.PairingManager
import com.fauxx.sync.wire.PairingPayload
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import android.os.Looper

/**
 * The LAN Sync screen's status lines follow a language change. Its view model outlives the
 * activity's recreation, and it held finished strings, so the v0.10.0 rc4 re-check saw
 * "Синхронизация остановлена." on an otherwise English Sync screen, and the received-persona
 * notice in English on a Spanish one, until the screen was left and opened again. The view model
 * now holds the resource and its arguments; the screen resolves them in the language it is
 * drawn in.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SyncStatusLanguageTest {

    private val app: Context = ApplicationProvider.getApplicationContext()
    private val en get() = AppLocale.explicitContext(app, "en")
    private val ru get() = AppLocale.explicitContext(app, "ru")
    private val es get() = AppLocale.explicitContext(app, "es")

    private fun viewModel(received: ReceivedPersona? = null): SyncViewModel {
        val pairing = mockk<PairingManager> {
            coEvery { myPairingPayload(any()) } returns PairingPayload(1, "test", "pk", null, 45999)
            coEvery { myFingerprint() } returns "aaaa:bbbb:cccc:dddd"
        }
        val peers = mockk<PairedPeerRepository> { every { observeAll() } returns flowOf(emptyList()) }
        val discovery = mockk<NsdDiscovery> { every { discoveredPeers } returns MutableStateFlow(emptyList()) }
        val store = mockk<SyncPersonaStore> { every { observeLatest() } returns flowOf(received) }
        val settings = mockk<SyncSettings>(relaxed = true) {
            coEvery { read() } returns SyncSettings.Stored(enabled = false, manualPeer = null)
        }
        return SyncViewModel(
            app, pairing, peers, mockk(relaxed = true), discovery, store, mockk(relaxed = true), settings,
        ).also { shadowOf(Looper.getMainLooper()).idle() }
    }

    @Test
    fun `a status line reads in the language it is shown in, not the one it was made in`() {
        val vm = viewModel()

        vm.setSyncEnabled(false)
        val status = vm.uiState.value.statusMessage!!

        assertEquals("Синхронизация остановлена.", status.resolve(ru))
        assertEquals("Sync stopped.", status.resolve(en))
    }

    @Test
    fun `the received-persona notice reads in the language it is shown in`() {
        val receivedAt = 1_780_000_000_000L
        val persona = SyntheticPersona(
            id = "d394c0fe-0000-4000-8000-000000000000",
            name = "James Johnson",
            ageRange = "35-44",
            profession = "Engineer",
            region = "US_MIDWEST",
            interests = setOf(CategoryPool.TECHNOLOGY),
            createdAt = receivedAt - 86_400_000L,
            activeUntil = receivedAt + 30 * 86_400_000L,
        )
        val vm = viewModel(ReceivedPersona(persona, receivedAt))

        val notice = vm.uiState.value.lastImport!!

        assertEquals("Imported decoy persona James Johnson (d394c0fe)", notice.resolve(en))
        assertEquals("Persona señuelo importada James Johnson (d394c0fe)", notice.resolve(es))
    }
}
