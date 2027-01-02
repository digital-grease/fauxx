package com.fauxx.data.location

import com.fauxx.data.device.DeviceDeriver
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.ceil
import kotlin.math.ln

/** Where a persona is at one moment. */
sealed interface Whereabouts {
    /** At one of its places, [anchor] in [city], until [untilMs]. */
    data class At(val city: CityCoord, val anchor: LocationAnchors.Anchor, val untilMs: Long) : Whereabouts

    /** On the way to the next one, where it arrives at [untilMs]. */
    data class Travelling(val untilMs: Long) : Whereabouts
}

/**
 * Where a persona lives, goes and travels (#421).
 *
 * Location Spoofing used to start every route in a newly drawn city, often seconds after the last
 * one ended hundreds of kilometres away, so anything reading the locations saw travel no person
 * could make. A persona now has:
 * - a home city in its region, drawn in proportion to population, where it spends most of its time;
 * - a few usual places there, of which it is at one at a time: its base from late evening to the
 *   morning, mostly the same place during weekdays, and one of the others now and then;
 * - a trip to another city of its region about once or twice a month, more often a near one or a
 *   large one, for one to four nights.
 *
 * Between two places it is [Whereabouts.Travelling] for as long as the way takes ([travelMs]).
 *
 * Everything follows from the persona's id and the time, with the same hash as the persona's device
 * and habits ([DeviceDeriver.pick]). Nothing is stored, so there is no record of where the decoy has
 * been, a restart changes nothing, and a persona synced to a second phone is in the same city there.
 */
@Singleton
class PersonaWhereabouts @Inject constructor(
    private val cityDatabase: CityDatabase,
    private val anchors: LocationAnchors,
) {
    /** A city with the places a persona goes to there; the first is its base. */
    private class Town(val key: String, val city: CityCoord, val places: List<LocationAnchors.Anchor>)

    /** [town] from [arriveMs] to [backMs]; on the way there from [departMs], and back home at [homeMs]. */
    private class Trip(val town: Town, val departMs: Long, val arriveMs: Long, val backMs: Long, val homeMs: Long)

    /** A stay at one of a town's places. */
    private class Stay(val place: Int, val startMs: Long, val endMs: Long)

    /** The last persona asked about, and its last trip: hashing a region's cities is not free. */
    private data class HomeKey(val key: String, val region: String?)
    private data class TripKey(val home: HomeKey, val block: Long, val zone: ZoneId)
    @Volatile private var lastHome: Pair<HomeKey, Town?>? = null
    @Volatile private var lastTrip: Pair<TripKey, Trip?>? = null

    /**
     * Where the persona [key] (its id, or an install key) of [region] is at [timeMs]. Null when no
     * city of its region has a point clear of sensitive places; never another region instead. A
     * region the city list does not know, or none, means any city.
     */
    fun at(key: String, region: String?, timeMs: Long, zone: ZoneId = ZoneId.systemDefault()): Whereabouts? {
        val home = home(HomeKey(key, region)) ?: return null
        val trip = trip(HomeKey(key, region), home, timeMs, zone) ?: return inTown(home, timeMs, zone)
        return when {
            timeMs < trip.departMs -> inTown(home, timeMs, zone).endingBy(trip.departMs)
            timeMs < trip.arriveMs -> Whereabouts.Travelling(trip.arriveMs)
            timeMs < trip.backMs -> inTown(trip.town, timeMs, zone).endingBy(trip.backMs)
            timeMs < trip.homeMs -> Whereabouts.Travelling(trip.homeMs)
            else -> inTown(home, timeMs, zone)
        }
    }

    /** The persona's home city, or null (see [at]). */
    fun homeCity(key: String, region: String?): CityCoord? = home(HomeKey(key, region))?.city

    private fun Whereabouts.endingBy(endMs: Long): Whereabouts = when (this) {
        is Whereabouts.At -> copy(untilMs = minOf(untilMs, endMs))
        is Whereabouts.Travelling -> copy(untilMs = minOf(untilMs, endMs))
    }

    private fun home(of: HomeKey): Town? {
        lastHome?.let { (key, town) -> if (key == of) return town }
        val city = draw(of.key, "home", cities(of.region)) { it.population.toDouble() }
        val town = city?.let { town(of.key, it) }
        lastHome = of to town
        return town
    }

    private fun cities(region: String?): List<CityCoord> = cityDatabase.citiesIn(region).filter(anchors::covers)

    private fun town(key: String, city: CityCoord): Town =
        Town(key, city, anchors.of(city).sortedBy { pick(key, "place:${it.lat},${it.lng}", FINE) }.take(PLACES))

    /**
     * The trip whose stretch of [TRIP_EVERY_DAYS] days contains [timeMs], or null when there is none.
     * A trip always ends within its stretch, so two never overlap.
     */
    private fun trip(of: HomeKey, home: Town, timeMs: Long, zone: ZoneId): Trip? {
        val offset = pick(of.key, "trip-offset", TRIP_EVERY_DAYS)
        val block = Math.floorDiv(day(timeMs, zone).toEpochDay() + offset, TRIP_EVERY_DAYS.toLong())
        val at = TripKey(of, block, zone)
        lastTrip?.let { (key, trip) -> if (key == at) return trip }
        val trip = if (pick(of.key, "trip:$block", 100) < TRIP_CHANCE_PERCENT) {
            planTrip(of, home, block, LocalDate.ofEpochDay(block * TRIP_EVERY_DAYS - offset), zone)
        } else {
            null
        }
        lastTrip = at to trip
        return trip
    }

    private fun planTrip(of: HomeKey, home: Town, block: Long, from: LocalDate, zone: ZoneId): Trip? {
        fun away(c: CityCoord) = FakeRouteGenerator.distanceM(home.city.lat, home.city.lng, c.lat, c.lng)
        val goal = draw(of.key, "trip-to:$block", cities(of.region).filter { away(it) >= TRIP_MIN_M }) {
            it.population / (away(it) + TRIP_NEARNESS_M)
        } ?: return null
        val way = travelMs(away(goal))
        // Time to get there and stay, however far it is: at least a day more than the way takes.
        val nights = maxOf(1 + pick(of.key, "trip-nights:$block", 4), 1 + ceil(way.toDouble() / DAY_MS).toInt())
        val leaveOn = from.plusDays(pick(of.key, "trip-day:$block", TRIP_LATEST_START).toLong())
        fun daytime(date: LocalDate, field: String): Long =
            time(date, DAYTIME_FROM_MIN + pick(of.key, "$field:$block", DAYTIME_MIN), zone)
        val depart = daytime(leaveOn, "trip-leave")
        val back = daytime(leaveOn.plusDays(nights.toLong()), "trip-return")
        return Trip(town("${of.key}:trip:$block", goal), depart, depart + way, back, back + way)
    }

    /** Where in [town] the persona is at [timeMs]. */
    private fun inTown(town: Town, timeMs: Long, zone: ZoneId): Whereabouts {
        val today = day(timeMs, zone)
        // The day before and after too, as a stay at the base runs over midnight, and as many more
        // as the persona stays in.
        var ahead = 1L
        var stays: List<Stay>
        var i: Int
        do {
            stays = merge((-1L..ahead).flatMap { stays(town, today.plusDays(it), zone) })
            i = stays.indexOfFirst { timeMs < it.endMs }
        } while (i == stays.lastIndex && ahead++ < LONGEST_STAY_DAYS)
        val stay = stays[i]
        val before = stays.getOrNull(i - 1)
        if (before != null) {
            val arrives = stay.startMs + travelMs(distance(town.places[before.place], town.places[stay.place]))
            if (timeMs < arrives) return Whereabouts.Travelling(arrives)
        }
        return Whereabouts.At(town.city, town.places[stay.place], stay.endMs)
    }

    /** One day's stays: the base, late morning, afternoon, evening, and the base again. */
    private fun stays(town: Town, date: LocalDate, zone: ZoneId): List<Stay> {
        val weekend = date.dayOfWeek.value >= 6
        fun chance(part: String, percent: Int) = pick(town.key, "$part:$date", 100) < percent
        fun anywhere(part: String) = pick(town.key, "$part-where:$date", town.places.size)
        fun edge(part: String, minute: Int, spread: Int) =
            time(date, minute - spread + pick(town.key, "$part-edge:$date", 2 * spread + 1), zone)
        val dayPlace = if (town.places.size > 1) 1 else BASE

        val morning = when {
            weekend -> if (chance("morning", 50)) BASE else anywhere("morning")
            else -> if (chance("morning", 80)) dayPlace else anywhere("morning")
        }
        val afternoon = if (chance("afternoon", if (weekend) 40 else 75)) morning else anywhere("afternoon")
        val evening = if (chance("evening", 60)) BASE else anywhere("evening")

        val edges = listOf(
            time(date, 0, zone),
            edge("out", 8 * 60 + 30, 60),
            edge("midday", 12 * 60 + 30, 45),
            edge("evening", 17 * 60 + 30, 60),
            edge("late", 21 * 60 + 30, 45),
            time(date.plusDays(1), 0, zone),
        )
        return listOf(BASE, morning, afternoon, evening, BASE).mapIndexed { i, place -> Stay(place, edges[i], edges[i + 1]) }
    }

    /** Stays in a row at the same place are one. */
    private fun merge(stays: List<Stay>): List<Stay> = stays.fold(mutableListOf()) { out, stay ->
        val last = out.lastOrNull()
        if (last != null && last.place == stay.place) out[out.lastIndex] = Stay(last.place, last.startMs, stay.endMs)
        else out += stay
        out
    }

    /**
     * One of [cities], each as likely as its [weight]: every city gets a waiting time from the hash,
     * shorter the heavier it is, and the shortest wins. Unlike drawing from a list, adding a city to
     * the database later moves only the personas that the new city wins.
     */
    private fun draw(key: String, field: String, cities: List<CityCoord>, weight: (CityCoord) -> Double): CityCoord? =
        cities.filter { weight(it) > 0 }.minByOrNull { -ln((pick(key, "$field:${it.name}", FINE) + 0.5) / FINE) / weight(it) }

    private fun pick(key: String, field: String, size: Int): Int = DeviceDeriver.pick(key, "whereabouts:$field", 0, size)

    private fun day(timeMs: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(timeMs).atZone(zone).toLocalDate()

    private fun time(date: LocalDate, minute: Int, zone: ZoneId): Long =
        date.atTime(LocalTime.ofSecondOfDay(minute * 60L)).atZone(zone).toInstant().toEpochMilli()

    private fun distance(a: LocationAnchors.Anchor, b: LocationAnchors.Anchor) =
        FakeRouteGenerator.distanceM(a.lat, a.lng, b.lat, b.lng)

    companion object {
        private const val BASE = 0

        /** As far as a stay is followed. One this long is rare; its end is then found day by day. */
        private const val LONGEST_STAY_DAYS = 7L

        /** How many places a persona goes to in one city. */
        private const val PLACES = 4

        private const val TRIP_EVERY_DAYS = 20
        private const val TRIP_CHANCE_PERCENT = 90

        /** Of the [TRIP_EVERY_DAYS] days, a trip starts on one of the first this many. */
        private const val TRIP_LATEST_START = 14

        /** A nearer city is a day out at most, not a trip. */
        private const val TRIP_MIN_M = 60_000.0

        /** How much nearer cities are favoured: one this far away counts half of one next door. */
        private const val TRIP_NEARNESS_M = 100_000.0

        /** Trips leave between 08:00 and 16:00. */
        private const val DAYTIME_FROM_MIN = 8 * 60
        private const val DAYTIME_MIN = 8 * 60

        private const val FINE = 1_000_000
        private const val DAY_MS = 24 * 60 * 60 * 1000L

        /**
         * How long a person takes to cover [metres] in a straight line, without hurrying: walking up
         * to a kilometre, across town up to 30 km, by road up to 500 km, and by air beyond.
         */
        fun travelMs(metres: Double): Long = when {
            metres < 20 -> 0L // GPS jitter
            metres < 1_000 -> seconds(metres / 1.2)
            metres < 30_000 -> seconds(5 * 60 + metres / 5)
            metres < 500_000 -> seconds(30 * 60 + metres / 19)
            else -> seconds(5 * 3600 + metres / 190)
        }

        private fun seconds(s: Double): Long = (s * 1000).toLong()
    }
}
