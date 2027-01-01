package com.fauxx.engine

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import com.fauxx.data.model.IntensityLevel
import com.fauxx.support.FakeClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.TimeZone

/** What the daily mobile data limit counts (#432): which bytes, on which network, on which day. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class MobileDataMeterTest {

    private val realZone = TimeZone.getDefault()
    private val clock = FakeClock()
    private var counted = 5_000 * MB // what the phone had counted before Fauxx started
    private var relayed = 0L
    private var counts = true
    private lateinit var store: DataStore<Preferences>

    @Before
    fun setUp() {
        TimeZone.setDefault(TimeZone.getTimeZone("America/Chicago"))
        clock.nowMs = at(12)
        store = PreferenceDataStoreFactory.create(scope = CoroutineScope(UnconfinedTestDispatcher() + Job())) {
            File(RuntimeEnvironment.getApplication().cacheDir, "meter_${System.nanoTime()}.preferences_pb")
        }
    }

    @After
    fun tearDown() = TimeZone.setDefault(realZone)

    private fun at(hour: Int, day: Int = 15): Long =
        LocalDateTime.of(2027, 1, day, hour, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    private fun meter() = StoredMobileDataMeter(
        { if (counts) ByteReading(counted, relayed) else null }, store, clock,
        CoroutineScope(UnconfinedTestDispatcher() + Job()),
    )

    private fun running(onMobileData: Boolean = true) = meter().also {
        it.networkChanged(onMobileData)
        runBlocking { it.startRun() }
    }

    @Test
    fun `counts what is used on mobile data from the start of the run`() {
        val meter = running()
        assertEquals("nothing from before the run", 0L, meter.usedTodayBytes())
        counted += 7 * MB
        assertEquals(7 * MB, meter.usedTodayBytes())
        assertEquals("reading it again adds nothing", 7 * MB, meter.usedTodayBytes())
    }

    @Test
    fun `wi-fi does not count, and each stretch goes to the network it was used on`() {
        val meter = running(onMobileData = false)
        counted += 50 * MB // Wi-Fi
        meter.networkChanged(true)
        counted += 3 * MB // mobile
        meter.networkChanged(false)
        counted += 40 * MB // Wi-Fi
        meter.networkChanged(true)
        counted += 2 * MB // mobile
        assertEquals(5 * MB, meter.usedTodayBytes())
    }

    @Test
    fun `an unknown network counts as mobile data`() {
        assertTrue(meter().onMobileData)
    }

    @Test
    fun `pages loaded through custom DNS count once, not three times`() {
        val meter = running()
        relayed += 10 * MB
        counted += 30 * MB // the network, and loopback in both directions
        assertEquals(10 * MB, meter.usedTodayBytes())
        counted += 1 * MB // something not relayed
        assertEquals(11 * MB, meter.usedTodayBytes())
    }

    @Test
    fun `relayed pages count on a phone that leaves loopback out`() {
        val meter = running()
        relayed += 10 * MB
        counted += 10 * MB
        assertEquals(10 * MB, meter.usedTodayBytes())
    }

    @Test
    fun `Android's count arriving late is not charged twice`() {
        // Newer Android versions cache the per-app count for a moment.
        val meter = running()
        relayed += 10 * MB
        assertEquals(10 * MB, meter.usedTodayBytes())
        counted += 30 * MB
        assertEquals(10 * MB, meter.usedTodayBytes())
    }

    @Test
    fun `a killed process does not hand out a fresh allowance`() {
        val first = running()
        counted += 40 * MB
        first.usedTodayBytes()
        // No endRun: the process is gone. The next one counts on from what was stored.
        val second = running()
        counted += 5 * MB
        assertEquals(45 * MB, second.usedTodayBytes())
    }

    @Test
    fun `stopping the engine stores the last bytes, and what comes between runs is not counted`() {
        val meter = running()
        counted += 60_000 // under the amount that is stored by itself
        meter.endRun()
        assertEquals(60_000L, runBlocking { meter.usedToday.first() })
        counted += 9 * MB // the engine is off
        runBlocking { meter.startRun() }
        counted += 1 * MB
        assertEquals(1 * MB + 60_000, meter.usedTodayBytes())
    }

    @Test
    fun `a new day starts at nothing`() {
        val meter = running()
        counted += 90 * MB
        assertEquals(90 * MB, meter.usedTodayBytes())
        clock.nowMs = at(0, day = 16)
        assertEquals(0L, meter.usedTodayBytes())
        assertEquals("the dashboard's figure too", 0L, runBlocking { meter.usedToday.first() })
        counted += 2 * MB
        assertEquals(2 * MB, meter.usedTodayBytes())
    }

    @Test
    fun `yesterday's stored count is not today's`() {
        running().also { counted += 90 * MB; it.usedTodayBytes(); it.endRun() }
        clock.nowMs = at(9, day = 16)
        assertEquals(0L, runBlocking { meter().usedToday.first() })
        assertEquals(0L, running().usedTodayBytes())
    }

    @Test
    fun `changing time zone within the day keeps the count`() {
        val meter = running()
        counted += 30 * MB
        meter.usedTodayBytes()
        TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"))
        assertEquals(30 * MB, meter.usedTodayBytes())
    }

    @Test
    fun `a phone that does not count per app says so`() {
        counts = false
        val meter = running()
        assertFalse(meter.supported)
        assertEquals(0L, meter.usedTodayBytes())
    }

    @Test
    fun `clearing forgets the count`() {
        val meter = running()
        counted += 30 * MB
        meter.endRun()
        runBlocking { meter.clear() }
        assertEquals(0L, runBlocking { meter.usedToday.first() })
        assertEquals(0L, running().usedTodayBytes())
    }

    @Test
    fun `estimates follow the level and the images`() {
        assertEquals(24 * MB, MobileDataEstimate.bytesPerHour(IntensityLevel.LOW, images = false))
        assertEquals(36 * MB, MobileDataEstimate.bytesPerHour(IntensityLevel.LOW, images = true))
        assertEquals(180 * MB, MobileDataEstimate.bytesPerHour(IntensityLevel.MEDIUM, images = true))
    }

    private companion object {
        const val MB = 1_000_000L
    }
}
