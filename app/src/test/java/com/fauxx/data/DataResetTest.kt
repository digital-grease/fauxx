package com.fauxx.data

import com.fauxx.data.crawllist.UrlHealthTracker
import com.fauxx.data.custompool.CustomPoolRepository
import com.fauxx.data.db.ActionLogDao
import com.fauxx.data.model.PoisonProfile
import com.fauxx.data.model.SyntheticPersona
import com.fauxx.data.querybank.MarkovQueryGenerator
import com.fauxx.engine.PoisonEngine
import com.fauxx.engine.PoisonProfileRepository
import com.fauxx.engine.scheduling.CircadianObserver
import com.fauxx.engine.webview.PersonaJarStore
import com.fauxx.logging.EncryptedFileTree
import com.fauxx.service.ResumeScheduler
import com.fauxx.sync.SealedChannel
import com.fauxx.sync.data.PairedPeerRepository
import com.fauxx.sync.data.SyncPersonaStore
import com.fauxx.targeting.TargetingEngine
import com.fauxx.targeting.layer1.DemographicProfileDao
import com.fauxx.targeting.layer2.PlatformProfileDao
import com.fauxx.targeting.layer2.ProfileSnapshotDao
import com.fauxx.targeting.layer3.PersonaChannel
import com.fauxx.targeting.layer3.PersonaHistoryDao
import com.fauxx.targeting.layer3.PersonaRotationLayer
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Clear All Data stops the engine before anything is deleted, cancels what could bring it back,
 * forgets the personas in memory, and deletes everything, pairings and the device key included.
 *
 * The end-to-end test found the engine still acting with the old persona after a reset, though
 * the dialog said it would stop, and the paired devices and device key kept.
 */
class DataResetTest {

    private var profile = PoisonProfile().copy(enabled = true)
    private val profileRepo: PoisonProfileRepository = mockk(relaxed = true) {
        every { getProfile() } answers { profile }
        val transform = slot<(PoisonProfile) -> PoisonProfile>()
        coEvery { updateProfile(capture(transform)) } answers { profile = transform.captured(profile) }
        coEvery { saveProfile(any()) } answers { profile = firstArg() }
    }
    private val engine: PoisonEngine = mockk(relaxed = true)
    private val resumeScheduler: ResumeScheduler = mockk(relaxed = true)
    private val actionLogDao: ActionLogDao = mockk(relaxed = true)
    private val demographicDao: DemographicProfileDao = mockk(relaxed = true)
    private val platformDao: PlatformProfileDao = mockk(relaxed = true)
    private val snapshotDao: ProfileSnapshotDao = mockk(relaxed = true)
    private val historyDao: PersonaHistoryDao = mockk(relaxed = true)
    private val personaLayer: PersonaRotationLayer = mockk(relaxed = true)
    private val targetingEngine: TargetingEngine = mockk(relaxed = true)
    private val customPool: CustomPoolRepository = mockk(relaxed = true)
    private val circadian: CircadianObserver = mockk(relaxed = true)
    private val crawlHealth: UrlHealthTracker = mockk(relaxed = true)
    private val fileTree: EncryptedFileTree = mockk(relaxed = true)
    private val markov: MarkovQueryGenerator = mockk(relaxed = true)
    private val pairedPeers: PairedPeerRepository = mockk(relaxed = true)
    private val syncedPersonas: SyncPersonaStore = mockk(relaxed = true)
    private val sealedChannel: SealedChannel = mockk(relaxed = true)
    private val jars: PersonaJarStore = mockk(relaxed = true)
    private val syncSettings: com.fauxx.sync.SyncSettings = mockk(relaxed = true)
    private val mobileData: com.fauxx.engine.MobileDataMeter = mockk(relaxed = true)
    private val services: DataReset.ServiceControl = mockk(relaxed = true)
    private val webViewData: DataReset.WebViewData = mockk(relaxed = true)

    private fun reset() = DataReset(
        engine, resumeScheduler, profileRepo, actionLogDao, demographicDao, platformDao, snapshotDao,
        historyDao, personaLayer, targetingEngine, customPool, circadian, crawlHealth, fileTree, markov,
        pairedPeers, syncedPersonas, sealedChannel, jars, syncSettings, mobileData, services, webViewData,
        main = Dispatchers.Unconfined, io = Dispatchers.Unconfined,
    )

    @Test
    fun `service workers that can only go at the next start restart Fauxx, after everything else`() = runBlocking {
        // WebView 69 (no MULTI_PROFILE): the rc4 re-check found a site's service worker and its
        // cache after Clear All Data, which no WebView call removes while WebView is loaded.
        every { webViewData.clearServiceWorkers() } returns true

        reset().resetAll().join()

        coVerifyOrder {
            jars.clearDefaultStorage()
            webViewData.clearServiceWorkers()
            profileRepo.saveProfile(PoisonProfile())
            fileTree.flush()
            webViewData.restartApp()
        }
    }

    @Test
    fun `the mobile data count goes too`() = runBlocking {
        reset().resetAll().join()
        io.mockk.coVerify { mobileData.clear() }
    }

    @Test
    fun `no restart when the service workers went at once or need nothing`() = runBlocking {
        every { webViewData.clearServiceWorkers() } returns false

        reset().resetAll().join()

        verify { webViewData.clearServiceWorkers() }
        verify(exactly = 0) { webViewData.restartApp() }
    }

    @Test
    fun `the engine is stopped and torn down before anything is deleted`() = runBlocking {
        reset().resetAll().join()

        coVerifyOrder {
            profileRepo.updateProfile(any())
            services.stopEngineService()
            engine.stop()
            engine.awaitTeardown()
            resumeScheduler.cancel()
            personaLayer.clear()
            actionLogDao.deleteOlderThan(Long.MAX_VALUE)
        }
        assertFalse("ENABLED is off", profile.enabled)
    }

    @Test
    fun `nothing can bring the engine back, and sync stops`() = runBlocking {
        reset().resetAll().join()

        verify { resumeScheduler.cancel() }
        verify { services.stopSyncService() }
    }

    @Test
    fun `everything is deleted, pairings and the device key included`() = runBlocking {
        reset().resetAll().join()

        coVerify { actionLogDao.deleteOlderThan(Long.MAX_VALUE) }
        coVerify { demographicDao.delete() }
        coVerify { platformDao.deleteAll() }
        coVerify { snapshotDao.deleteAll() }
        coVerify { historyDao.deleteAll() }
        coVerify { customPool.clearAll() }
        coVerify { circadian.clear() }
        coVerify { crawlHealth.clear() }
        verify { fileTree.clearLogs() }
        verify { markov.clearAllState() }
        coVerify { syncedPersonas.clear() }
        coVerify { pairedPeers.clear() }
        verify { sealedChannel.resetIdentity() }
        coVerify { syncSettings.clear() }
        coVerify { jars.deleteJarsExcept(emptySet()) }
        // Every persona's jar on a WebView without MULTI_PROFILE.
        coVerify { jars.clearDefaultStorage() }
        verify { personaLayer.clear() }
        verify { targetingEngine.setLayer1Enabled(false) }
        verify { targetingEngine.setLayer2Enabled(false) }
        verify { targetingEngine.setLayer3Enabled(false) }
        assertEquals("settings back to defaults", PoisonProfile(), profile)
    }

    @Test
    fun `one failing part does not stop the rest`() = runBlocking {
        every { sealedChannel.resetIdentity() } throws IllegalStateException("keystore unavailable")
        coEvery { actionLogDao.deleteOlderThan(any()) } throws RuntimeException("disk")

        reset().resetAll().join()

        coVerify { pairedPeers.clear() }
        coVerify { jars.deleteJarsExcept(emptySet()) }
        assertEquals(PoisonProfile(), profile)
    }
}

/** The personas in memory go with Clear All Data. */
class PersonaRotationLayerClearTest {

    @Test
    fun `clear forgets the current and previous persona`() {
        val layer = PersonaRotationLayer(mockk(relaxed = true), mockk(relaxed = true))
        val persona: SyntheticPersona = mockk(relaxed = true) { every { id } returns "p1" }
        layer.setPersonasForTest(current = persona, previous = mockk(relaxed = true) { every { id } returns "p0" })
        layer.setEnabled(false)

        layer.clear()

        assertTrue(layer.livePersonaIds().isEmpty())
        assertTrue(layer.needsPersonaRefresh())
        assertNull(layer.personaForChannel(PersonaChannel.LOCATION))
    }
}
