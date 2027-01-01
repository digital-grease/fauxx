package com.fauxx

import com.fauxx.data.crawllist.CrawlListManager
import com.fauxx.data.crawllist.DomainBlocklist
import com.fauxx.data.db.ActionLogDao
import com.fauxx.data.db.ActionLogEntity
import com.fauxx.data.location.CityCoord
import com.fauxx.data.location.CityDatabase
import com.fauxx.data.model.ActionType
import com.fauxx.data.model.IntensityLevel
import com.fauxx.data.model.PoisonProfile
import com.fauxx.data.querybank.CategoryPool
import com.fauxx.data.querybank.QueryBankManager
import com.fauxx.engine.EngineState
import com.fauxx.engine.NetworkTransport
import com.fauxx.engine.PoisonEngine
import com.fauxx.engine.PoisonProfileRepository
import com.fauxx.engine.modules.AppSignalModule
import com.fauxx.engine.modules.CookieSaturationModule
import com.fauxx.engine.modules.DnsNoiseModule
import com.fauxx.engine.modules.FingerprintModule
import com.fauxx.engine.modules.Module
import com.fauxx.engine.modules.SearchPoisonModule
import com.fauxx.engine.power.EngineWakeup
import com.fauxx.engine.scheduling.ActionDispatcher
import com.fauxx.service.ResumeSpec
import com.fauxx.support.FakeClock
import com.fauxx.support.FakeMobileDataMeter
import com.fauxx.support.FixedPacer
import com.fauxx.targeting.TargetingEngine
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Calendar

/** The daily mobile data limit in the engine (#432): what it stops, and what ends the pause. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class PoisonEngineMobileDataLimitTest {

    /** The engine's own scheduler, as in PoisonEngineWakeTest. */
    private val sched = TestCoroutineScheduler()
    private val clock = FakeClock(today(hour = 12))
    private val meter = FakeMobileDataMeter()
    private val wakeup = FakeWakeup()
    private lateinit var engine: PoisonEngine
    private var actions = 0
    private var resignedWith: ResumeSpec? = null

    /** Every action uses [BYTES_PER_ACTION]. */
    private var profile = PoisonProfile(
        enabled = true,
        intensity = IntensityLevel.LOW,
        mobileIntensity = IntensityLevel.LOW,
        mobileDataLimitMb = 10,
        batteryThresholdBattery = 0,
        batteryThresholdCharging = 0,
        allowedHoursStart = 0,
        allowedHoursEnd = 0,
    )

    @After
    fun tearDown() {
        if (::engine.isInitialized) engine.destroy()
    }

    @Test
    fun `stops on mobile data once the day's limit is used`() {
        start()
        advance(30 * MINUTE)
        assertEquals(EngineState.PAUSED_MOBILE_DATA_LIMIT, engine.engineState.value)
        assertEquals("10 MB at 3 MB an action: the fourth crosses it", 4, actions)
    }

    @Test
    fun `metered wi-fi spends the same limit`() {
        start(NetworkTransport.METERED_WIFI)
        advance(30 * MINUTE)
        assertEquals(EngineState.PAUSED_MOBILE_DATA_LIMIT, engine.engineState.value)
    }

    @Test
    fun `never holds wi-fi back`() {
        meter.used = 500 * MB
        start(NetworkTransport.WIFI)
        advance(30 * MINUTE)
        assertEquals(EngineState.ACTIVE, engine.engineState.value)
        assertTrue("kept going: $actions actions", actions >= 6)
    }

    @Test
    fun `wi-fi ends the pause at once`() {
        start()
        advance(30 * MINUTE)
        engine.setCachedConstraintStateForTest(transport = NetworkTransport.WIFI)
        advance(1_000)
        assertEquals(EngineState.ACTIVE, engine.engineState.value)
        assertEquals(5, actions)
    }

    @Test
    fun `keeps the service through the pause, however long`() {
        start()
        advance(3 * HOUR)
        assertEquals(EngineState.PAUSED_MOBILE_DATA_LIMIT, engine.engineState.value)
        assertNull("a resume can wait for Wi-Fi or for tomorrow, not both", resignedWith)
    }

    @Test
    fun `hours at the limit do not make a brief loss of network resign at once`() {
        start()
        advance(3 * HOUR)
        engine.setCachedConstraintStateForTest(transport = NetworkTransport.NONE)
        advance(2 * MINUTE)
        assertEquals(EngineState.PAUSED_WIFI, engine.engineState.value)
        assertNull(resignedWith)
    }

    @Test
    fun `the next day wakes a sleeping phone and starts a new allowance`() {
        clock.nowMs = today(hour = 22)
        start()
        advance(30 * MINUTE)
        assertEquals(EngineState.PAUSED_MOBILE_DATA_LIMIT, engine.engineState.value)
        val midnight = today(hour = 24)
        assertEquals("an alarm for just after midnight", midnight + 1_000, wakeup.scheduled.last())

        // The CPU sleeps: the clock moves, no coroutine time passes, then the alarm goes off.
        clock.nowMs = midnight + 1_000
        meter.used = 0
        wakeup.fire()
        sched.runCurrent()
        assertEquals(EngineState.ACTIVE, engine.engineState.value)
        assertEquals(5, actions)
    }

    @Test
    fun `the end of the allowed hours still releases the service`() {
        profile = profile.copy(allowedHoursStart = 7, allowedHoursEnd = 23)
        clock.nowMs = today(hour = 21)
        start()
        advance(30 * MINUTE)
        assertEquals(EngineState.PAUSED_MOBILE_DATA_LIMIT, engine.engineState.value)
        assertEquals("the alarm is for the close, not midnight", today(hour = 23) + 1_000, wakeup.scheduled.last())
        clock.nowMs = today(hour = 23) + 1_000
        wakeup.fire()
        sched.runCurrent()
        assertNotNull("resigned for quiet hours", resignedWith)
    }

    @Test
    fun `raising the limit is noticed without a restart`() {
        start()
        advance(30 * MINUTE)
        assertEquals(EngineState.PAUSED_MOBILE_DATA_LIMIT, engine.engineState.value)
        profile = profile.copy(mobileDataLimitMb = 100)
        advance(20_000)
        assertEquals(EngineState.ACTIVE, engine.engineState.value)
    }

    @Test
    fun `no limit never pauses`() {
        profile = profile.copy(mobileDataLimitMb = null)
        meter.used = 5_000 * MB
        start()
        advance(30 * MINUTE)
        assertEquals(EngineState.ACTIVE, engine.engineState.value)
    }

    @Test
    fun `the meter follows the network and the engine's runs`() {
        start(NetworkTransport.WIFI)
        assertEquals(false, meter.onMobileData)
        engine.setCachedConstraintStateForTest(transport = NetworkTransport.CELLULAR)
        assertEquals(true, meter.onMobileData)
        assertEquals(1, meter.runsStarted)
        engine.stop()
        assertEquals("the count is stored on stop", 1, meter.runsEnded)
    }

    private fun start(transport: NetworkTransport = NetworkTransport.CELLULAR) {
        engine = buildEngine()
        engine.setOnLongPause { resignedWith = it }
        engine.start()
        // After start(), which seeds the network from the mocked system service.
        engine.setCachedConstraintStateForTest(transport = transport)
        sched.runCurrent()
    }

    private fun advance(by: Long) {
        var left = by
        while (left > 0) {
            val step = minOf(1_000L, left)
            clock.nowMs += step
            sched.advanceTimeBy(step)
            sched.runCurrent()
            left -= step
        }
    }

    private class FakeWakeup : EngineWakeup {
        val scheduled = mutableListOf<Long>()
        private val fired = Channel<Unit>(Channel.CONFLATED)
        override fun schedule(atElapsedRealtimeMs: Long) {
            scheduled += atElapsedRealtimeMs
        }
        override fun cancel() = Unit
        override suspend fun await(timeoutMs: Long): Boolean =
            withTimeoutOrNull(timeoutMs) { fired.receive() } != null
        override fun releaseHandover() = Unit
        fun fire() {
            fired.trySend(Unit)
        }
    }

    private fun buildEngine(): PoisonEngine {
        val off: Module = mockk(relaxed = true) { every { isEnabled() } returns false }
        val search: SearchPoisonModule = mockk(relaxed = true) {
            every { isEnabled() } returns true
            every { isHeldBack() } returns false
            coEvery { onAction(any()) } answers {
                actions++
                if (meter.onMobileData) meter.used += BYTES_PER_ACTION
                ActionLogEntity(
                    actionType = ActionType.SEARCH_QUERY, category = CategoryPool.GAMING, detail = "q", success = true,
                )
            }
        }
        val context: android.content.Context = mockk(relaxed = true) {
            every { getSystemService(android.content.Context.CONNECTIVITY_SERVICE) } returns
                mockk<android.net.ConnectivityManager>(relaxed = true)
            every { getSystemService(android.os.PowerManager::class.java) } returns mockk<android.os.PowerManager> {
                every { isPowerSaveMode } returns false
                every { isInteractive } returns true
                every { isDeviceIdleMode } returns false
                every { isIgnoringBatteryOptimizations(any()) } returns false
            }
        }
        return PoisonEngine(
            context,
            mockk<PoisonProfileRepository> { every { getProfile() } answers { profile } },
            mockk<TargetingEngine>(relaxed = true),
            mockk<ActionDispatcher> { coEvery { selectCategory() } returns CategoryPool.GAMING },
            FixedPacer(5 * MINUTE), // under Low's own hourly ceiling
            mockk<ActionLogDao>(relaxed = true),
            mockk<DomainBlocklist> { every { loadFailed } returns false },
            mockk<QueryBankManager> {
                every { corpusGeneration } returns 0
                every { getQueries(any()) } returns listOf("test")
            },
            mockk<CrawlListManager> { every { corpusSize() } returns 100 },
            mockk<CityDatabase> {
                every { cities } returns listOf(CityCoord("A", 0.0, 0.0, "X"), CityCoord("B", 1.0, 1.0, "X"))
            },
            search,
            adModule = off,
            locationModule = off,
            fingerprintModule = mockk<FingerprintModule>(relaxed = true) { every { isEnabled() } returns false },
            cookieModule = mockk<CookieSaturationModule>(relaxed = true) { every { isEnabled() } returns false },
            appSignalModule = mockk<AppSignalModule>(relaxed = true) { every { isEnabled() } returns false },
            dnsModule = mockk<DnsNoiseModule>(relaxed = true) { every { isEnabled() } returns false },
            clock = clock,
            loopDispatcher = StandardTestDispatcher(sched),
            wakeup = wakeup,
            mobileData = meter,
        )
    }

    private companion object {
        const val MINUTE = 60_000L
        const val HOUR = 60 * MINUTE
        const val MB = 1_000_000L
        const val BYTES_PER_ACTION = 3 * MB

        fun today(hour: Int): Long = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }
}
