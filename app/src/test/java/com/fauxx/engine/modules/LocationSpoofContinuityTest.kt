package com.fauxx.engine.modules

import android.app.AppOpsManager
import android.content.Context
import android.location.LocationManager
import com.fauxx.data.location.CityCoord
import com.fauxx.data.location.CityDatabase
import com.fauxx.data.location.FakeRouteGenerator
import com.fauxx.data.location.LocationAnchors
import com.fauxx.data.location.PersonaWhereabouts
import com.fauxx.data.location.RoutePoint
import com.fauxx.data.model.PoisonProfile
import com.fauxx.data.model.SyntheticPersona
import com.fauxx.data.querybank.CategoryPool
import com.fauxx.di.QueryGrammarSeed
import com.fauxx.engine.PoisonProfileRepository
import com.fauxx.util.Clock
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.random.Random
import kotlin.time.Duration.Companion.minutes

/**
 * The locations one phone gives out, as anything reading them sees them (#421): weeks of routes from
 * the real module, generator, cities and points, with never a jump no person could make. The v0.10.0
 * end-to-end test measured a new city, a median of 493 km away, on 19 of 23 routes in a row.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LocationSpoofContinuityTest {

    private val assets = File("src/main/assets")
    private val cities: List<CityCoord> =
        Gson().fromJson(File(assets, "city_coords.json").readText(), object : TypeToken<List<CityCoord>>() {}.type)
    private val anchors = LocationAnchors { File(assets, LocationAnchors.ASSET_PATH).readText() }
    private val database = CityDatabase(
        mockk { every { assets } returns mockk { every { open(any()) } answers { Gson().toJson(cities).byteInputStream() } } },
    )

    private var persona: SyntheticPersona = persona("first", "US_WEST")
    private val fixes = mutableListOf<RoutePoint>()
    private val seen = mutableListOf<String>()

    private fun persona(id: String, region: String) = SyntheticPersona(
        id = id, name = id, ageRange = "AGE_35_44", profession = "ENGINEER", region = region,
        interests = setOf(CategoryPool.COOKING), activeUntil = Long.MAX_VALUE,
    )

    private fun TestScope.module(seed: Int): LocationSpoofModule {
        val context = mockk<Context>(relaxed = true)
        val appOps = mockk<AppOpsManager> {
            every { checkOpNoThrow(AppOpsManager.OPSTR_MOCK_LOCATION, any(), any()) } returns AppOpsManager.MODE_ALLOWED
        }
        every { context.getSystemService(Context.LOCATION_SERVICE) } returns mockk<LocationManager>(relaxed = true)
        every { context.getSystemService(Context.APP_OPS_SERVICE) } returns appOps
        val clock = object : Clock {
            override fun currentTimeMillis() = START + currentTime
            override fun elapsedRealtime() = currentTime + 1_000_000L
        }
        val generator = spyk(FakeRouteGenerator(database, clock, Random(seed)))
        every { generator.generateRoute(any(), any(), any(), any(), any()) } answers {
            @Suppress("UNCHECKED_CAST")
            (callOriginal() as List<RoutePoint>).also { fixes += it }
        }
        return LocationSpoofModule(
            context = context,
            routeGenerator = generator,
            whereabouts = PersonaWhereabouts(database, anchors),
            anchors = anchors,
            profileRepo = mockk<PoisonProfileRepository> { every { getProfile() } returns PoisonProfile() },
            personaLayer = mockk { every { personaForChannel(any()) } answers { persona } },
            installSeed = QueryGrammarSeed { 1L },
            clock = clock,
            random = Random(seed),
        )
    }

    /** What the engine does: leave the module out while it is held back, and take its turn otherwise. */
    private suspend fun LocationSpoofModule.turn() {
        if (isHeldBack()) return
        val log = onAction(CategoryPool.COOKING)
        assertTrue(log.detail, log.success)
        seen += log.detail.substringAfter("near ")
    }

    private fun assertNoJumps() {
        for ((a, b) in fixes.zipWithNext()) {
            val metres = FakeRouteGenerator.distanceM(a.latitude, a.longitude, b.latitude, b.longitude)
            val seconds = (b.time - a.time) / 1000.0
            assertTrue("fixes in order", seconds > 0)
            val fastest = if (metres < 500_000) 30.0 else 250.0 // a car, and an airliner
            assertTrue("${metres.toInt()} m in ${seconds.toInt()} s", metres <= fastest * seconds)
        }
    }

    @Test
    fun `weeks of routes never jump`() = runTest(timeout = 2.minutes) {
        val gaps = Random(5)
        val module = module(1).also { it.start() }
        while (currentTime < 45 * DAY) {
            module.turn()
            delay(gaps.nextLong(2_000, 20 * 60_000)) // the next route came 2 s later in the e2e test
        }
        assertNoJumps()
        assertTrue("${seen.size} routes", seen.size > 500)
        val home = seen.groupingBy { it }.eachCount().maxByOrNull { it.value }!!
        assertTrue("home ${home.key} ${home.value} of ${seen.size}", home.value > seen.size * 0.75)
        assertTrue("and a trip: ${seen.toSet()}", seen.toSet().size >= 2)
    }

    @Test
    fun `a rotation to a persona far away waits for the journey`() = runTest(timeout = 1.minutes) {
        val module = module(2).also { it.start() }
        while (fixes.isEmpty()) { module.turn(); delay(60_000) }
        val before = seen.last()
        val rotated = currentTime
        persona = persona("second", "UK")
        assertTrue("not there yet", module.isHeldBack())
        while (seen.last() == before) { module.turn(); delay(60_000) }
        assertTrue("${(currentTime - rotated) / 3_600_000} h", currentTime - rotated > 10 * 3_600_000L)
        assertNoJumps()
    }

    @Test
    fun `a route that would outlast the stay is not started`() = runTest(timeout = 1.minutes) {
        val module = module(3).also { it.start() }
        val whereabouts = PersonaWhereabouts(database, anchors)
        // Every moment of a day, second by second around each change of place.
        while (currentTime < DAY) {
            if (!module.isHeldBack()) {
                val now = whereabouts.at(persona.id, persona.region, START + currentTime)
                val atTheEnd = whereabouts.at(persona.id, persona.region, START + currentTime + 25_000 - 1)
                assertEquals(now, atTheEnd)
            }
            delay(7_000)
        }
    }

    private companion object {
        const val START = 1_800_000_000_000L
        const val DAY = 24 * 60 * 60 * 1000L
    }
}
