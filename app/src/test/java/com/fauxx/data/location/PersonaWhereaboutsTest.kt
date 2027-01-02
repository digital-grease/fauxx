package com.fauxx.data.location

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId

/** Where a persona lives, goes and travels (#421), over the cities and points the app ships. */
class PersonaWhereaboutsTest {

    private val zone = ZoneId.of("America/Chicago")
    private val start = LocalDateTime.of(2027, 1, 4, 0, 0).atZone(zone).toInstant().toEpochMilli()

    private fun whereabouts() = PersonaWhereabouts(DATABASE, ANCHORS)

    /** [days] of one persona's life, looked at every [everyMin] minutes. */
    private fun life(key: String, region: String?, days: Int, everyMin: Int = 15): List<Pair<Long, Whereabouts>> {
        val w = whereabouts()
        return (0 until days * 24 * 60 step everyMin).map { m ->
            val t = start + m * 60_000L
            t to w.at(key, region, t, zone)!!
        }
    }

    @Test
    fun `a persona keeps its home city, and gets one in its region`() {
        for (region in listOf("US_MIDWEST", "UK", "QUEBEC", "SPAIN", "LATIN_AMERICA")) {
            for (i in 1..20) {
                val home = whereabouts().homeCity("persona-$i", region)!!
                assertTrue("$home is not in $region", region in home.region)
                assertEquals("the same after a restart", home, whereabouts().homeCity("persona-$i", region))
            }
        }
    }

    @Test
    fun `home cities follow population`() {
        val w = whereabouts()
        val homes = (1..4_000).groupingBy { w.homeCity("p$it", "US_NORTHEAST")!!.name }.eachCount()
        val cities = DATABASE.citiesIn("US_NORTHEAST").filter(ANCHORS::covers)
        val people = cities.sumOf { it.population.toDouble() }
        for (city in cities) {
            val share = (homes[city.name] ?: 0) / 4_000.0
            assertEquals("${city.name}'s share", city.population / people, share, 0.03)
        }
    }

    @Test
    fun `a city added later moves only the personas it wins`() {
        val smaller = PersonaWhereabouts(database(CITIES.filter { it.name != "Chicago, United States" }), ANCHORS)
        val w = whereabouts()
        var moved = 0
        for (i in 1..300) {
            val now = w.homeCity("p$i", "US_MIDWEST")!!
            if (now.name == "Chicago, United States") moved++
            else assertEquals(now, smaller.homeCity("p$i", "US_MIDWEST"))
        }
        assertTrue("$moved of 300", moved in 60..120)
    }

    @Test
    fun `a life is mostly at home, with a trip about once or twice a month`() {
        var trips = 0
        var days = 0
        for (i in 1..12) {
            val life = life("p$i", "US_WEST", days = 120)
            val home = whereabouts().homeCity("p$i", "US_WEST")!!.name
            val cities = life.mapNotNull { (it.second as? Whereabouts.At)?.city?.name }
            assertTrue("p$i at home ${cities.count { it == home } * 100 / cities.size}%", cities.count { it == home } > cities.size * 0.75)
            trips += cities.zipWithNext().count { (a, b) -> a == home && b != home }
            days += 120
        }
        val aMonth = trips * 30.0 / days
        assertTrue("$aMonth trips a month", aMonth in 1.0..2.0)
    }

    @Test
    fun `a persona moves between a few places, and sleeps at the same one`() {
        val w = whereabouts()
        val home = w.homeCity("p1", "UK")!!
        val atHome = life("p1", "UK", days = 60).mapNotNull { (t, where) -> (where as? Whereabouts.At)?.let { t to it } }
            .filter { it.second.city == home }
        assertTrue(atHome.map { it.second.anchor }.toSet().size in 2..4)
        val nights = atHome.filter { (it.first - start) / 3_600_000 % 24 in 0..6 }.map { it.second.anchor }.toSet()
        assertEquals("one base", 1, nights.size)
    }

    @Test
    fun `nobody gets anywhere faster than a person could`() {
        for ((i, region) in listOf("US_WEST", "ASIA_PACIFIC", "MIDDLE_EAST_AFRICA", "WESTERN_EUROPE", "QUEBEC", null).withIndex()) {
            val stays = life("traveller-$i", region, days = 100, everyMin = 5)
                .mapNotNull { (t, where) -> (where as? Whereabouts.At)?.let { t to it.anchor } }
            for ((a, b) in stays.zipWithNext()) {
                if (a.second == b.second) continue
                val metres = FakeRouteGenerator.distanceM(a.second.lat, a.second.lng, b.second.lat, b.second.lng)
                // Looked at every 5 minutes, so the gap seen is up to 5 minutes short at either end.
                val seconds = (b.first - a.first) / 1000.0 + 600
                assertTrue(
                    "$region: ${(metres / 1000).toInt()} km in ${(seconds / 60).toInt()} min",
                    PersonaWhereabouts.travelMs(metres) / 1000.0 <= seconds,
                )
            }
        }
    }

    @Test
    fun `travel times are a person's`() {
        fun kmh(km: Double) = km / (PersonaWhereabouts.travelMs(km * 1000) / 3_600_000.0)
        assertEquals("GPS jitter is no journey", 0L, PersonaWhereabouts.travelMs(10.0))
        assertTrue("across the street: ${kmh(0.3)}", kmh(0.3) in 3.0..6.0)
        assertTrue("across town: ${kmh(10.0)}", kmh(10.0) in 8.0..25.0)
        assertTrue("to the next city: ${kmh(300.0)}", kmh(300.0) in 40.0..90.0)
        assertTrue("across an ocean: ${kmh(6_000.0)}", kmh(6_000.0) in 300.0..700.0)
    }

    @Test
    fun `an answer holds until the time it gives`() {
        val w = whereabouts()
        var t = start
        repeat(300) {
            val where = w.at("p3", "US_SOUTHEAST", t, zone)!!
            val until = if (where is Whereabouts.At) where.untilMs else (where as Whereabouts.Travelling).untilMs
            assertTrue("moves on: $where at $t", until > t)
            assertEquals(where, w.at("p3", "US_SOUTHEAST", until - 1, zone))
            assertNotEquals(where, w.at("p3", "US_SOUTHEAST", until, zone))
            t = until
        }
    }

    @Test
    fun `no covered city in the region means nowhere, and an unknown region anywhere`() {
        val rome = CityCoord("Rome, Italy", 41.9028, 12.4964, "WESTERN_EUROPE", 3_000_000)
        val medina = CityCoord("Medina, Saudi Arabia", 24.5247, 39.5692, "MIDDLE_EAST_AFRICA", 1_000_000)
        val anchors = LocationAnchors { """{"cities": {"Rome, Italy": [[41.96575, 12.50694, 420]]}}""" }
        val w = PersonaWhereabouts(database(listOf(rome, medina)), anchors)
        assertNull("no fallback to another region", w.at("p", "MIDDLE_EAST_AFRICA", start, zone))
        assertEquals(rome, (w.at("p", "NO_SUCH_REGION", start, zone) as Whereabouts.At).city)
        assertEquals(rome, (w.at("p", null, start, zone) as Whereabouts.At).city)
        assertNull("no points at all", PersonaWhereabouts(database(listOf(rome)), LocationAnchors { "{}" }).at("p", null, start, zone))
    }

    private companion object {
        private val assets = File("src/main/assets")
        val CITIES: List<CityCoord> =
            Gson().fromJson(File(assets, "city_coords.json").readText(), object : TypeToken<List<CityCoord>>() {}.type)
        val ANCHORS = LocationAnchors { File(assets, LocationAnchors.ASSET_PATH).readText() }
        val DATABASE = database(CITIES)

        fun database(cities: List<CityCoord>) = CityDatabase(
            mockk { every { assets } returns mockk { every { open(any()) } answers { Gson().toJson(cities).byteInputStream() } } },
        )
    }
}
