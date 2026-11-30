package com.fauxx

import com.fauxx.data.crawllist.CrawlListManager
import com.fauxx.data.crawllist.DomainBlocklist
import com.fauxx.data.db.ActionLogDao
import com.fauxx.data.db.ActionLogEntity
import com.fauxx.data.model.ActionType
import com.fauxx.data.location.CityCoord
import com.fauxx.data.location.CityDatabase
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
import com.fauxx.engine.scheduling.ActionDispatcher
import com.fauxx.engine.scheduling.ActionPacer
import com.fauxx.engine.scheduling.RateModulator
import com.fauxx.engine.scheduling.SessionHabitsSource
import com.fauxx.engine.scheduling.SessionScheduler
import com.fauxx.service.ResumeSpec
import com.fauxx.support.FixedPacer
import com.fauxx.support.FakeClock
import com.fauxx.targeting.TargetingEngine
import com.fauxx.util.Clock
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import io.mockk.verify
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import timber.log.Timber
import kotlin.random.Random

/**
 * Integration test for [PoisonEngine.start] / `runLoop` under virtual time.
 *
 * Asserts the *invariant the original FGS-timeout crash violated*:
 * the engine must invoke [PoisonEngine.setOnLongPause] (resigning the foreground
 * service) within a bounded number of simulated milliseconds when stuck in a
 * long-duration constraint pause. The pre-fix `runLoop` would spin `delay()`
 * forever in this state, never invoking the callback — that's the wire this
 * test pins down.
 *
 * Time control: a fake [Clock] advances alongside the [runTest] scheduler so
 * `clock.elapsedRealtime()` and coroutine-delay-driven virtual time stay aligned.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class PoisonEngineLoopTest {

    private val baseProfile = PoisonProfile(
        enabled = true,
        intensity = IntensityLevel.LOW,
        // The relaxed ConnectivityManager mock classifies as CELLULAR (no transport bits
        // set), so engine tests must allow mobile for the loop to dispatch (issue #62).
        mobileIntensity = IntensityLevel.LOW,
        batteryThresholdBattery = 0,
        batteryThresholdCharging = 0,
        allowedHoursStart = 7,
        allowedHoursEnd = 23,
        searchPoisonEnabled = true,
        adPollutionEnabled = false,
        locationSpoofEnabled = false,
        fingerprintEnabled = false,
        cookieSaturationEnabled = false,
        appSignalEnabled = false,
        dnsNoiseEnabled = false,
        layer1Enabled = false,
        layer2Enabled = false,
        layer3Enabled = false
    )

    private lateinit var engine: PoisonEngine

    /** What the fake PowerManager reports (#313); the engine re-reads it on its 60 s re-check. */
    @Volatile private var powerSaveOn = false

    /** Turn Battery Saver on or off the way the system does: the mode, then the change broadcast. */
    private fun setBatterySaver(on: Boolean) {
        powerSaveOn = on
        engine.setCachedConstraintStateForTest(powerSave = on)
    }

    @After
    fun tearDown() {
        if (::engine.isInitialized) engine.destroy()
    }

    @Test
    fun `runLoop resigns when engine starts in quiet hours`() = runTest {
        // 3:00 AM local — outside the 7-23 allowed window, so the very first
        // checkConstraints() call returns PAUSED_QUIET_HOURS.
        val clock = FakeClock(threeAmEpochMs())
        val dispatcher = StandardTestDispatcher(testScheduler)
        engine = buildEngine(clock, profile = baseProfile, loopDispatcher = dispatcher)

        var resignedWith: ResumeSpec? = null
        engine.setOnLongPause { spec -> resignedWith = spec }
        engine.start()

        // Pump the scheduler so the launched coroutine runs.
        advanceVirtualTime(clock, scheduler = testScheduler, by = 100)

        assertNotNull("engine should have resigned during quiet hours", resignedWith)
        assertTrue(
            "quiet-hours resignation must use AtTime spec",
            resignedWith is ResumeSpec.AtTime
        )
    }

    @Test
    fun `an uncaught loop exception tears down and resigns instead of crashing the process`() = runTest {
        // #197: pre-fix, an exception from the loop machinery (here profile.getProfile()) escaped
        // engineJob — a SupervisorJob child the supervisor does not absorb — reached the app's
        // default uncaught handler (FauxxApp), and killed the whole process; isRunning stayed true
        // so the watchdog couldn't recover. The engine must instead catch it, mark STOPPED, and
        // resign so an (auto-)resume is scheduled. Under runTest, an uncaught child exception also
        // fails the test, so this pins the no-propagation contract too.
        val clock = FakeClock(noonEpochMs())
        val dispatcher = StandardTestDispatcher(testScheduler)
        engine = buildEngine(clock, profile = baseProfile, loopDispatcher = dispatcher, profileThrows = true)

        var resignedWith: ResumeSpec? = null
        engine.setOnLongPause { spec -> resignedWith = spec }
        engine.start()

        advanceVirtualTime(clock, scheduler = testScheduler, by = 100)

        assertEquals("a crashed loop must end STOPPED", EngineState.STOPPED, engine.engineState.value)
        assertNotNull("a crashed loop must resign so recovery is scheduled", resignedWith)
        assertTrue(
            "loop-failure recovery must use an AtTime auto-resume",
            resignedWith is ResumeSpec.AtTime
        )
    }

    @Test
    fun `runLoop continues looping during a brief wifi pause and only resigns after 30 minutes`() = runTest {
        val clock = FakeClock(noonEpochMs())
        val dispatcher = StandardTestDispatcher(testScheduler)
        // mobileIntensity null + CELLULAR transport (relaxed CM mock) = paused waiting for
        // Wi-Fi, the same situation the old wifiOnly=true flag produced (issue #62).
        val wifiProfile = baseProfile.copy(mobileIntensity = null)
        engine = buildEngine(clock, profile = wifiProfile, loopDispatcher = dispatcher)

        var resignedWith: ResumeSpec? = null
        engine.setOnLongPause { spec -> resignedWith = spec }
        engine.start()

        // 10 minutes of paused looping — well under the 30-min threshold.
        advanceVirtualTime(clock, scheduler = testScheduler, by = 10 * 60 * 1000)
        assertNull("must not resign before 30-min wifi-pause threshold", resignedWith)

        // Cross the 30-min threshold.
        advanceVirtualTime(clock, scheduler = testScheduler, by = 25 * 60 * 1000)

        assertNotNull(
            "engine must resign after sustained wifi pause exceeds threshold",
            resignedWith
        )
        assertTrue(
            "wifi-pause resignation must use a network-constraint spec",
            resignedWith is ResumeSpec.WhenConstraintMet
        )
        val whenConstraint = resignedWith as ResumeSpec.WhenConstraintMet
        assertEquals(androidx.work.NetworkType.UNMETERED, whenConstraint.network)
    }

    @Test
    fun `a sustained pause logs its reason once, not on every retry tick`() = runTest {
        // #158 headline behavior: a long pause must produce ONE "Paused: ..." line, not one
        // per constraint-check tick. Pre-fix, checkConstraints logged every tick (~10 lines
        // over 10 minutes at LOW intensity's 60s cadence); post-fix, logging is per-transition.
        val tree = CountingPauseTree()
        Timber.plant(tree)
        try {
            val clock = FakeClock(noonEpochMs())
            val dispatcher = StandardTestDispatcher(testScheduler)
            engine = buildEngine(clock, profile = baseProfile, loopDispatcher = dispatcher)
            engine.setOnLongPause { }
            engine.start()
            engine.setCachedConstraintStateForTest(transport = NetworkTransport.NONE) // -> PAUSED_WIFI every tick

            advanceVirtualTime(clock, scheduler = testScheduler, by = 10 * 60 * 1000)
            val pauseLogs = tree.messages.count { it.contains("no usable network") }
            // Stop so runTest's end-of-body drain doesn't spin the never-resigning loop.
            engine.stop()
            advanceVirtualTime(clock, scheduler = testScheduler, by = 100)

            assertEquals("a sustained no-network pause must log its reason once, not per tick", 1, pauseLogs)
        } finally {
            Timber.uproot(tree)
        }
    }

    private class CountingPauseTree : Timber.Tree() {
        val messages = mutableListOf<String>()
        override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
            if (message.startsWith("Paused:")) messages.add(message)
        }
    }

    @Test
    fun `cumulative pause across a network-battery flicker still resigns at the threshold`() = runTest {
        // #158: a no-network to battery flicker must not reset the resign clock. 20 min no-network
        // + 15 min battery is 35 min total, over the 30-min threshold, so the engine must resign
        // even though neither single state lasted 30 min. Pre-fix, the per-transition clock reset
        // counted only the 15-min battery leg and the engine never resigned.
        val clock = FakeClock(noonEpochMs())
        val dispatcher = StandardTestDispatcher(testScheduler)
        val profile = baseProfile.copy(batteryThresholdBattery = 20, batteryThresholdCharging = 20)
        engine = buildEngine(clock, profile = profile, loopDispatcher = dispatcher)

        var resignedWith: ResumeSpec? = null
        engine.setOnLongPause { spec -> resignedWith = spec }
        engine.start()
        // Seed AFTER start() so registerConstraintReceivers (which re-reads transport/battery on
        // start) can't overwrite it. Begin with no usable network, battery full -> PAUSED_WIFI.
        engine.setCachedConstraintStateForTest(transport = NetworkTransport.NONE, batteryLevel = 100)

        advanceVirtualTime(clock, scheduler = testScheduler, by = 20 * 60 * 1000)
        assertNull("must not resign mid-flicker before the cumulative threshold", resignedWith)

        // Flicker to a battery pause (Wi-Fi back, battery now low) without going active.
        engine.setCachedConstraintStateForTest(transport = NetworkTransport.WIFI, batteryLevel = 5)
        advanceVirtualTime(clock, scheduler = testScheduler, by = 15 * 60 * 1000)

        assertNotNull("cumulative 35-min pause must cross the 30-min resign threshold", resignedWith)
        assertTrue(
            "battery-pause resign uses a battery-constraint spec",
            resignedWith is ResumeSpec.WhenConstraintMet
        )
        assertTrue(
            "battery-pause resign requires batteryNotLow",
            (resignedWith as ResumeSpec.WhenConstraintMet).batteryNotLow
        )
    }

    @Test
    fun `runLoop keeps executing actions in an always-on window with the real scheduler`() = runTest {
        // Issue #124 end-to-end regression. Active hours 0-0 is the degenerate
        // "midnight to midnight" window the engine documents as always allowed. The bug
        // lived in the REAL scheduler's divergent copy of that predicate (the other tests
        // in this file use a fixed pace, which is why it was never caught): the engine's
        // constraint gate allowed the action, then the delay computation treated the same
        // instant as quiet hours and returned ms-until-local-midnight. Net effect in the
        // field: exactly ONE action per engine start, at any hour of the day.
        val clock = FakeClock(threeAmEpochMs())
        val dispatcher = StandardTestDispatcher(testScheduler)
        val searchModule: SearchPoisonModule = mockk(relaxed = true) {
            every { isEnabled() } returns true
            coEvery { onAction(any()) } returns ActionLogEntity(
                actionType = ActionType.SEARCH_QUERY,
                category = CategoryPool.GAMING,
                detail = "ok",
                success = true
            )
        }
        engine = buildEngine(
            clock,
            profile = baseProfile.copy(allowedHoursStart = 0, allowedHoursEnd = 0),
            loopDispatcher = dispatcher,
            scheduler = SessionScheduler(clock, Random(42), RateModulator.NEUTRAL, SessionHabitsSource.DEFAULT),
            searchModule = searchModule
        )

        var resignedWith: ResumeSpec? = null
        engine.setOnLongPause { spec -> resignedWith = spec }
        engine.start()

        // Two simulated hours starting at 3 AM. At LOW (12/hr) a session spends the hour's
        // budget saved before it and a break lasts about an hour, so a healthy loop fires
        // several actions; the pre-fix loop fired one and then slept until midnight.
        advanceVirtualTime(clock, scheduler = testScheduler, by = 2 * 60 * 60 * 1000)

        assertNull("an always-on window must never resign for quiet hours", resignedWith)
        coVerify(atLeast = 3) { searchModule.onAction(any()) }

        // Unlike the resign tests above, this engine is (by design) still alive and
        // mid-delay on the test scheduler. Cancel it INSIDE the runTest body and drain
        // its async cleanup coroutine — a foreign-scope task left pending at body end
        // would make the post-body drain advance virtual time forever, because an
        // always-on engine never goes idle.
        engine.destroy()
        testScheduler.advanceTimeBy(5_000)
        testScheduler.runCurrent()
    }

    @Test
    fun `no action starts in the last two minutes of the allowed hours`() = runTest {
        // #322: an action started just before the close could still be loading pages after it.
        // At 22:58:30 in a 7-23 window the engine must wait out the window, then resign for quiet
        // hours, without acting.
        val clock = FakeClock(noonEpochMs() + (10 * 60 + 58) * 60_000L + 30_000L)
        val dispatcher = StandardTestDispatcher(testScheduler)
        val search = countingSearch()
        engine = buildEngine(clock, profile = baseProfile, loopDispatcher = dispatcher, searchModule = search)
        var resignedWith: ResumeSpec? = null
        engine.setOnLongPause { spec -> resignedWith = spec }
        engine.start()

        advanceVirtualTime(clock, scheduler = testScheduler, by = 3 * 60 * 1000)

        coVerify(exactly = 0) { search.onAction(any()) }
        assertTrue("resigns for quiet hours once the window closes", resignedWith is ResumeSpec.AtTime)
    }

    @Test
    fun `runLoop schedules at the mobile rate when on cellular`() = runTest {
        // Issue #62 end-to-end: Wi-Fi tier HIGH (200/hr), mobile tier LOW (12/hr). The
        // relaxed ConnectivityManager mock classifies the transport as CELLULAR, so every
        // scheduling call must use the MOBILE rate — the core promise of the feature.
        val clock = FakeClock(noonEpochMs())
        val dispatcher = StandardTestDispatcher(testScheduler)
        val schedulerMock: ActionPacer = spyk(FixedPacer(1000L))
        engine = buildEngine(
            clock,
            profile = baseProfile.copy(
                intensity = IntensityLevel.HIGH,
                mobileIntensity = IntensityLevel.LOW
            ),
            loopDispatcher = dispatcher,
            scheduler = schedulerMock
        )
        engine.start()

        advanceVirtualTime(clock, scheduler = testScheduler, by = 30_000)

        verify(atLeast = 1) {
            schedulerMock.afterAction(
                actionsPerHour = IntensityLevel.LOW.actionsPerHour,
                executed = any(), success = any(), execMs = any(), allowedStart = any(), allowedEnd = any(),
            )
        }
        verify(exactly = 0) {
            schedulerMock.afterAction(
                actionsPerHour = IntensityLevel.HIGH.actionsPerHour,
                executed = any(), success = any(), execMs = any(), allowedStart = any(), allowedEnd = any(),
            )
        }

        // Same drain as the always-on test: this engine never resigns on its own.
        engine.destroy()
        testScheduler.advanceTimeBy(5_000)
        testScheduler.runCurrent()
    }

    /**
     * Step time forward in small increments so `runTest`'s scheduler can fire
     * each `delay()` resumption. The fake clock advances together with the
     * scheduler so elapsedRealtime() and the coroutine virtual time agree.
     */
    @Test
    fun `Battery Saver pauses the engine without resigning and resumes the moment it ends`() = runTest {
        // #313: with the setting on, Battery Saver pauses the loop. It must NOT resign (nothing
        // could bring a stopped engine back when Battery Saver ends), and it must resume as soon
        // as Battery Saver turns off, not on its next 60-second re-check.
        val clock = FakeClock(noonEpochMs())
        val dispatcher = StandardTestDispatcher(testScheduler)
        engine = buildEngine(clock, profile = baseProfile.copy(pauseOnBatterySaver = true), loopDispatcher = dispatcher)

        var resignedWith: ResumeSpec? = null
        engine.setOnLongPause { spec -> resignedWith = spec }
        engine.start()
        // Seed AFTER start() so registerConstraintReceivers cannot overwrite it.
        setBatterySaver(true)

        // Long past the 30-minute resign threshold the other pauses use.
        advanceVirtualTime(clock, scheduler = testScheduler, by = 2 * 60 * 60 * 1000L)
        assertEquals(EngineState.PAUSED_BATTERY_SAVER, engine.engineState.value)
        assertNull("a Battery Saver pause must never resign", resignedWith)

        setBatterySaver(false)
        advanceVirtualTime(clock, scheduler = testScheduler, by = 1_000)
        assertEquals(
            "the loop must wake when Battery Saver ends, not on its next re-check",
            EngineState.ACTIVE,
            engine.engineState.value
        )

        engine.stop()
        advanceVirtualTime(clock, scheduler = testScheduler, by = 100)
    }

    @Test
    fun `hours of Battery Saver do not make the next brief network pause resign at once`() = runTest {
        // #313 review: the cumulative pause clock kept running through a Battery Saver pause, so
        // after two hours of it, a momentary loss of network resigned on the first tick instead of
        // getting the usual 30 minutes.
        val clock = FakeClock(noonEpochMs())
        val dispatcher = StandardTestDispatcher(testScheduler)
        engine = buildEngine(clock, profile = baseProfile.copy(pauseOnBatterySaver = true), loopDispatcher = dispatcher)

        var resignedWith: ResumeSpec? = null
        engine.setOnLongPause { spec -> resignedWith = spec }
        engine.start()
        setBatterySaver(true)
        advanceVirtualTime(clock, scheduler = testScheduler, by = 2 * 60 * 60 * 1000L)
        assertEquals(EngineState.PAUSED_BATTERY_SAVER, engine.engineState.value)

        // The network drops while Battery Saver is still on.
        engine.setCachedConstraintStateForTest(transport = NetworkTransport.NONE)
        advanceVirtualTime(clock, scheduler = testScheduler, by = 2 * 60 * 1000L)
        assertEquals(EngineState.PAUSED_WIFI, engine.engineState.value)
        assertNull("a two-minute network pause must not resign", resignedWith)

        engine.stop()
        advanceVirtualTime(clock, scheduler = testScheduler, by = 100)
    }

    @Test
    fun `a missed Battery Saver broadcast is corrected by the re-check`() = runTest {
        // #313 review: the change broadcast is not sticky. If one is missed, the 60 s re-check
        // must read the real mode instead of trusting the cached one forever.
        val clock = FakeClock(noonEpochMs())
        val dispatcher = StandardTestDispatcher(testScheduler)
        engine = buildEngine(clock, profile = baseProfile.copy(pauseOnBatterySaver = true), loopDispatcher = dispatcher)
        engine.setOnLongPause { }
        engine.start()
        setBatterySaver(true)
        advanceVirtualTime(clock, scheduler = testScheduler, by = 5_000)
        assertEquals(EngineState.PAUSED_BATTERY_SAVER, engine.engineState.value)

        powerSaveOn = false // Battery Saver ends, but no broadcast arrives
        advanceVirtualTime(clock, scheduler = testScheduler, by = 65_000)
        assertEquals(EngineState.ACTIVE, engine.engineState.value)

        engine.stop()
        advanceVirtualTime(clock, scheduler = testScheduler, by = 100)
    }

    /** Records custom DNS starts and stops in order, as the engine's sessions issue them. */
    private class RecordingCustomDns : com.fauxx.engine.dns.CustomDns {
        val events = java.util.Collections.synchronizedList(mutableListOf<String>())
        override val health = kotlinx.coroutines.flow.MutableStateFlow<com.fauxx.network.dns.DnsHealth>(com.fauxx.network.dns.DnsHealth.Off)
        override suspend fun start() { events += "start" }
        override suspend fun stop() { events += "stop" }
        override fun noiseResolver(): com.fauxx.network.dns.HostResolver? = null
    }

    @Test
    fun `a quick off-on-off-on never lets an older teardown stop the newest session`() = runTest {
        // Review finding: each new session joined only the LATEST teardown. With a slow first
        // teardown and a fast second one, the third session started custom DNS and then the
        // first teardown, still running, stopped it.
        val clock = FakeClock(noonEpochMs())
        val dispatcher = StandardTestDispatcher(testScheduler)
        var stops = 0
        val search: SearchPoisonModule = mockk(relaxed = true) {
            every { isEnabled() } returns true
            // Only the first teardown is slow.
            coEvery { stop() } coAnswers { if (++stops == 1) kotlinx.coroutines.delay(1_500) }
        }
        val dns = RecordingCustomDns()
        engine = buildEngine(clock, profile = baseProfile, loopDispatcher = dispatcher, searchModule = search, customDns = dns)
        engine.setOnLongPause { }

        engine.start()
        advanceVirtualTime(clock, scheduler = testScheduler, by = 1_000)
        engine.stop() // slow teardown
        engine.start()
        engine.stop() // fast teardown
        engine.start()
        advanceVirtualTime(clock, scheduler = testScheduler, by = 5_000)

        assertEquals("the newest session's custom DNS must be the last word", "start", dns.events.last())
        engine.stop()
        advanceVirtualTime(clock, scheduler = testScheduler, by = 3_000)
    }

    @Test
    fun `a start right after destroy is not killed by the destroy teardown`() = runTest {
        // Review finding: destroy()'s teardown ends by cancelling the engine scope. A start()
        // before that reused the same scope, so the new session was silently killed.
        val clock = FakeClock(noonEpochMs())
        val dispatcher = StandardTestDispatcher(testScheduler)
        engine = buildEngine(clock, profile = baseProfile, loopDispatcher = dispatcher)
        engine.setOnLongPause { }
        engine.start()
        advanceVirtualTime(clock, scheduler = testScheduler, by = 1_000)

        engine.destroy()
        engine.start()
        advanceVirtualTime(clock, scheduler = testScheduler, by = 10_000)

        assertEquals(EngineState.ACTIVE, engine.engineState.value)
        engine.stop()
        advanceVirtualTime(clock, scheduler = testScheduler, by = 3_000)
    }

    @Test
    fun `Battery Saver is ignored while the setting is off`() = runTest {
        // #313: opt-in only. With the default profile, Battery Saver changes nothing.
        val clock = FakeClock(noonEpochMs())
        val dispatcher = StandardTestDispatcher(testScheduler)
        engine = buildEngine(clock, profile = baseProfile, loopDispatcher = dispatcher)
        engine.setOnLongPause { }
        engine.start()
        setBatterySaver(true)

        advanceVirtualTime(clock, scheduler = testScheduler, by = 10_000)
        assertEquals(EngineState.ACTIVE, engine.engineState.value)

        engine.stop()
        advanceVirtualTime(clock, scheduler = testScheduler, by = 100)
    }

    @Test
    fun `a resigning pause wins over Battery Saver`() = runTest {
        // #313: the Battery Saver pause never resigns, so it is checked last. Quiet hours with
        // Battery Saver on must still resign and release the foreground service.
        val clock = FakeClock(threeAmEpochMs())
        val dispatcher = StandardTestDispatcher(testScheduler)
        engine = buildEngine(clock, profile = baseProfile.copy(pauseOnBatterySaver = true), loopDispatcher = dispatcher)

        var resignedWith: ResumeSpec? = null
        engine.setOnLongPause { spec -> resignedWith = spec }
        setBatterySaver(true)
        engine.start()
        setBatterySaver(true)

        advanceVirtualTime(clock, scheduler = testScheduler, by = 100)
        assertTrue("quiet hours must still resign under Battery Saver", resignedWith is ResumeSpec.AtTime)
    }

    // --- #316 charging boost ---

    /** A search module that always succeeds, so the test can count actions. */
    private fun countingSearch(): SearchPoisonModule = mockk(relaxed = true) {
        every { isEnabled() } returns true
        coEvery { onAction(any()) } returns ActionLogEntity(
            actionType = ActionType.SEARCH_QUERY,
            category = CategoryPool.GAMING,
            detail = "ok",
            success = true
        )
    }

    /** Every wait after an action is ten minutes, unless the boost redraws it to two seconds. */
    private fun slowScheduler(): ActionPacer = spyk(FixedPacer(10 * 60 * 1000L, redrawMs = 2_000L))

    @Test
    fun `plugging in mid-wait redraws the wait at the charging tier`() = runTest {
        val clock = FakeClock(noonEpochMs())
        val dispatcher = StandardTestDispatcher(testScheduler)
        val search = countingSearch()
        val scheduler = slowScheduler()
        engine = buildEngine(
            clock,
            profile = baseProfile.copy(intensity = IntensityLevel.LOW, chargingIntensity = IntensityLevel.HIGH),
            loopDispatcher = dispatcher,
            scheduler = scheduler,
            searchModule = search,
        )
        engine.setOnLongPause { }
        engine.start()
        // Seed AFTER start() so registerConstraintReceivers cannot overwrite it.
        engine.setCachedConstraintStateForTest(transport = NetworkTransport.WIFI, charging = false)

        advanceVirtualTime(clock, scheduler = testScheduler, by = 60_000)
        coVerify(exactly = 1) { search.onAction(any()) }

        engine.setCachedConstraintStateForTest(charging = true)
        advanceVirtualTime(clock, scheduler = testScheduler, by = 5_000)

        coVerify(exactly = 2) { search.onAction(any()) }
        verify { scheduler.redrawDelayMs(IntensityLevel.HIGH.actionsPerHour) }
        assertTrue(engine.rateConditions.value.charging)
        assertTrue(engine.rateConditions.value.unmetered)

        engine.stop()
        advanceVirtualTime(clock, scheduler = testScheduler, by = 100)
    }

    @Test
    fun `changing the allowed hours mid-wait ends the wait`() = runTest {
        // #322 review: a break drawn to last until the old window's next opening outlasted
        // widened hours, since only the wait for the budget ended on a change of hours.
        val clock = FakeClock(noonEpochMs())
        val dispatcher = StandardTestDispatcher(testScheduler)
        val search = countingSearch()
        var settings = baseProfile.copy(intensity = IntensityLevel.LOW)
        engine = buildEngine(
            clock,
            profile = settings,
            loopDispatcher = dispatcher,
            scheduler = slowScheduler(),
            searchModule = search,
            profileNow = { settings },
        )
        engine.setOnLongPause { }
        engine.start()
        engine.setCachedConstraintStateForTest(transport = NetworkTransport.WIFI, charging = false)
        // Stopped in finally: a failed check would otherwise leave the loop running in virtual
        // time, and the test would hang instead of failing.
        try {
            advanceVirtualTime(clock, scheduler = testScheduler, by = 60_000)
            coVerify(exactly = 1) { search.onAction(any()) }

            settings = settings.copy(allowedHoursEnd = (settings.allowedHoursEnd + 1) % 24)
            advanceVirtualTime(clock, scheduler = testScheduler, by = 2 * 60_000)

            coVerify(exactly = 2) { search.onAction(any()) }
        } finally {
            engine.stop()
            advanceVirtualTime(clock, scheduler = testScheduler, by = 100)
        }
    }

    @Test
    fun `plugging in with the charging boost Off leaves the wait alone`() = runTest {
        val clock = FakeClock(noonEpochMs())
        val dispatcher = StandardTestDispatcher(testScheduler)
        val search = countingSearch()
        val scheduler = slowScheduler()
        engine = buildEngine(
            clock,
            profile = baseProfile.copy(intensity = IntensityLevel.LOW, chargingIntensity = null),
            loopDispatcher = dispatcher,
            scheduler = scheduler,
            searchModule = search,
        )
        engine.setOnLongPause { }
        engine.start()
        engine.setCachedConstraintStateForTest(transport = NetworkTransport.WIFI, charging = false)

        advanceVirtualTime(clock, scheduler = testScheduler, by = 60_000)
        engine.setCachedConstraintStateForTest(charging = true)
        advanceVirtualTime(clock, scheduler = testScheduler, by = 60_000)

        coVerify(exactly = 1) { search.onAction(any()) }
        verify(exactly = 0) { scheduler.redrawDelayMs(any()) }

        engine.stop()
        advanceVirtualTime(clock, scheduler = testScheduler, by = 100)
    }

    @Test
    fun `plugging in on mobile data with the mobile tier Off still never acts`() = runTest {
        // The #316 commenter cannot afford Fauxx on cellular, even while charging.
        val clock = FakeClock(noonEpochMs())
        val dispatcher = StandardTestDispatcher(testScheduler)
        val search = countingSearch()
        engine = buildEngine(
            clock,
            profile = baseProfile.copy(mobileIntensity = null, chargingIntensity = IntensityLevel.EXTREME),
            loopDispatcher = dispatcher,
            scheduler = slowScheduler(),
            searchModule = search,
        )
        engine.setOnLongPause { }
        engine.start()
        engine.setCachedConstraintStateForTest(transport = NetworkTransport.CELLULAR, charging = true)

        advanceVirtualTime(clock, scheduler = testScheduler, by = 60_000)

        assertEquals(EngineState.PAUSED_WIFI, engine.engineState.value)
        coVerify(exactly = 0) { search.onAction(any()) }

        engine.stop()
        advanceVirtualTime(clock, scheduler = testScheduler, by = 100)
    }

    @Test
    fun `the charging boost does not override quiet hours`() = runTest {
        val clock = FakeClock(threeAmEpochMs())
        val dispatcher = StandardTestDispatcher(testScheduler)
        val search = countingSearch()
        engine = buildEngine(
            clock,
            profile = baseProfile.copy(chargingIntensity = IntensityLevel.EXTREME),
            loopDispatcher = dispatcher,
            scheduler = slowScheduler(),
            searchModule = search,
        )
        var resignedWith: ResumeSpec? = null
        engine.setOnLongPause { spec -> resignedWith = spec }
        engine.start()
        engine.setCachedConstraintStateForTest(transport = NetworkTransport.WIFI, charging = true)

        advanceVirtualTime(clock, scheduler = testScheduler, by = 1_000)

        assertTrue("quiet hours must still resign while charging", resignedWith is ResumeSpec.AtTime)
        coVerify(exactly = 0) { search.onAction(any()) }
    }

    private suspend fun advanceVirtualTime(
        clock: FakeClock,
        scheduler: kotlinx.coroutines.test.TestCoroutineScheduler,
        by: Long
    ) {
        // 1s increments — small enough that the engine's smallest delay (~3s
        // CONSTRAINT_CHECK_MIN_MS) still fires reliably; coarse enough that
        // crossing a 30-min boundary doesn't burn many iterations.
        val step = 1_000L
        var remaining = by
        while (remaining > 0) {
            val chunk = minOf(step, remaining)
            clock.nowMs += chunk
            scheduler.advanceTimeBy(chunk)
            scheduler.runCurrent()
            remaining -= chunk
        }
        // Tiny yield so any pending continuations after the last advance get a chance.
        delay(1)
        scheduler.runCurrent()
    }

    /**
     * Today's local 03:00 in epoch ms — used to start tests inside quiet hours.
     */
    private fun threeAmEpochMs(): Long {
        val cal = java.util.Calendar.getInstance().apply {
            set(java.util.Calendar.HOUR_OF_DAY, 3)
            set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        return cal.timeInMillis
    }

    /**
     * Today's local 12:00 in epoch ms — middle of the default 7-23 active window.
     */
    private fun noonEpochMs(): Long {
        val cal = java.util.Calendar.getInstance().apply {
            set(java.util.Calendar.HOUR_OF_DAY, 12)
            set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        return cal.timeInMillis
    }

    private fun buildEngine(
        clock: Clock,
        profile: PoisonProfile,
        moduleFails: Boolean = false,
        loopDispatcher: CoroutineDispatcher,
        scheduler: ActionPacer = FixedPacer(1000L),
        searchModule: SearchPoisonModule? = null,
        // #197: when true, profile.getProfile() throws so the loop machinery raises an uncaught
        // exception, exercising the crash-guard teardown rather than a normal resign.
        profileThrows: Boolean = false,
        customDns: com.fauxx.engine.dns.CustomDns = com.fauxx.engine.dns.CustomDns.NONE,
        /** When set, the profile read at each call, for tests that change settings mid-run. */
        profileNow: (() -> PoisonProfile)? = null,
    ): PoisonEngine {
        val profileRepo: PoisonProfileRepository = mockk {
            if (profileThrows) {
                every { getProfile() } throws RuntimeException("boom: corrupt profile read")
            } else if (profileNow != null) {
                every { getProfile() } answers { profileNow() }
            } else {
                every { getProfile() } returns profile
            }
        }
        val dispatcher: ActionDispatcher = mockk {
            coEvery { selectCategory() } returns CategoryPool.GAMING
        }
        val actionLogDao: ActionLogDao = mockk(relaxed = true)
        val blocklist: DomainBlocklist = mockk {
            every { loadFailed } returns false
        }
        val queryBankManager: QueryBankManager = mockk {
            // MarkovQueryGenerator reads this to know when its bigram model is stale (#256).
            every { corpusGeneration } returns 0
            every { getQueries(any()) } returns listOf("test")
        }
        val crawlListManager: CrawlListManager = mockk {
            every { corpusSize() } returns 100
        }
        val cityDatabase: CityDatabase = mockk {
            every { cities } returns listOf(
                CityCoord("A", 0.0, 0.0, "X"),
                CityCoord("B", 1.0, 1.0, "X")
            )
        }
        val search: SearchPoisonModule = searchModule ?: mockk(relaxed = true) {
            every { isEnabled() } returns true
            if (moduleFails) {
                coEvery { onAction(any()) } throws RuntimeException("forced failure")
            }
        }
        val noopModule: Module = mockk(relaxed = true) {
            every { isEnabled() } returns false
        }
        val targetingEngine: TargetingEngine = mockk(relaxed = true) {
            every { setLayer1Enabled(any()) } answers { }
            every { setLayer2Enabled(any()) } answers { }
            every { setLayer3Enabled(any()) } answers { }
        }

        val connectivityManager: android.net.ConnectivityManager = mockk(relaxed = true)
        val context: android.content.Context = mockk(relaxed = true) {
            every { getSystemService(android.content.Context.CONNECTIVITY_SERVICE) } returns connectivityManager
            every { getSystemService(android.os.PowerManager::class.java) } returns mockk<android.os.PowerManager> {
                every { isPowerSaveMode } answers { powerSaveOn }
            }
        }
        return PoisonEngine(
            context, profileRepo, targetingEngine, dispatcher, scheduler, actionLogDao,
            blocklist, queryBankManager, crawlListManager, cityDatabase,
            search,
            adModule = noopModule,
            locationModule = noopModule,
            fingerprintModule = mockk<FingerprintModule>(relaxed = true) {
                every { isEnabled() } returns false
            },
            cookieModule = mockk<CookieSaturationModule>(relaxed = true) {
                every { isEnabled() } returns false
            },
            appSignalModule = mockk<AppSignalModule>(relaxed = true) {
                every { isEnabled() } returns false
            },
            dnsModule = mockk<DnsNoiseModule>(relaxed = true) {
                every { isEnabled() } returns false
            },
            clock = clock,
            loopDispatcher = loopDispatcher,
            customDns = customDns,
        )
    }
}
