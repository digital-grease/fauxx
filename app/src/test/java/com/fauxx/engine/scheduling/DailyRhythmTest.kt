package com.fauxx.engine.scheduling

import java.time.LocalDate
import java.util.Calendar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A persona's day and week (#322 item 5), and the budget accruing along them. */
class DailyRhythmTest {

    private val minute = 60_000L
    private val hour = 60 * minute

    /** Local [hour]:00 on [date]. */
    private fun at(date: LocalDate, hourOfDay: Int, minuteOfHour: Int = 0): Long = Calendar.getInstance().apply {
        clear()
        set(date.year, date.monthValue - 1, date.dayOfMonth, hourOfDay, minuteOfHour, 0)
    }.timeInMillis

    private val monday = LocalDate.of(2026, 1, 5)
    private val personas = (1..40).map { SessionHabits.derive("persona-$it") }

    @Test
    fun `every calendar week averages at most the displayed rate, and close to it`() {
        for (h in personas) {
            for (week in 0 until 8) {
                val days = (0 until 7).map { DailyRhythm.dayFactor(h, monday.plusDays(7L * week + it).toEpochDay()) }
                val mean = days.average()
                assertTrue("${h.key} week $week mean $mean", mean <= 1.0 + 1e-9 && mean > 0.95)
                assertTrue("${h.key} days within bounds: $days", days.all { it in DailyRhythm.MIN_DAY_FACTOR..DailyRhythm.MAX_DAY_FACTOR + 1e-9 })
            }
        }
    }

    @Test
    fun `days vary, and a persona leans to weekends or weekdays as drawn`() {
        val busyWeekends = personas.first { it.weekendRatio > 1.5 }
        val busyWeekdays = personas.first { it.weekendRatio < 0.8 }
        fun weekendOverWeekday(h: SessionHabits): Double {
            val days = (0 until 56).map { monday.plusDays(it.toLong()) }
            val weekend = days.filter { it.dayOfWeek.value >= 6 }.map { DailyRhythm.dayFactor(h, it.toEpochDay()) }.average()
            val weekday = days.filter { it.dayOfWeek.value < 6 }.map { DailyRhythm.dayFactor(h, it.toEpochDay()) }.average()
            return weekend / weekday
        }
        assertTrue(weekendOverWeekday(busyWeekends) > 1.2)
        assertTrue(weekendOverWeekday(busyWeekdays) < 0.95)
        val oneWeek = (0 until 7).map { DailyRhythm.dayFactor(personas[0], monday.plusDays(it.toLong()).toEpochDay()) }
        assertTrue("weekdays are not all alike: $oneWeek", oneWeek.take(5).distinct().size == 5)
    }

    @Test
    fun `the default habits give a flat pace`() {
        assertTrue(DailyRhythm.pace(SessionHabits.DEFAULT, 7, 23) === AccrualPace.FLAT)
    }

    @Test
    fun `nothing accrues before the wake time or outside the allowed hours`() {
        val h = personas.first { DailyRhythm.wakeDelayMs(it, monday.toEpochDay()) >= 30 * minute }
        val wake = DailyRhythm.wakeDelayMs(h, monday.toEpochDay())
        val pace = DailyRhythm.pace(h, 7, 23)
        assertEquals(0.0, pace.at(at(monday, 7) + wake - minute), 0.0)
        assertTrue("awake after the wake time", pace.at(at(monday, 7) + wake + 10 * minute) > 0.0)
        assertEquals(0.0, pace.at(at(monday, 3)), 0.0)
        assertEquals(0.0, pace.at(at(monday, 23, 30)), 0.0)
        assertTrue("awake by midday", pace.at(at(monday, 13)) > 0.0)
    }

    @Test
    fun `the wake time moves from day to day`() {
        // #322 review: with one wake time, about half the personas started within two minutes of
        // the same time on most days.
        for (h in personas) {
            val wakes = (0 until 28).map { DailyRhythm.wakeDelayMs(h, monday.plusDays(it.toLong()).toEpochDay()) }
            val median = wakes.sorted()[wakes.size / 2]
            val nearMedian = wakes.count { kotlin.math.abs(it - median) <= 5 * minute }
            assertTrue("${h.key}: $nearMedian of 28 days within 5 min of the median", nearMedian <= 10)
            val atOpen = wakes.count { it < minute }
            assertTrue("${h.key}: $atOpen of 28 days start as the window opens", atOpen <= 3)
            val mean = wakes.average()
            assertTrue("${h.key}: mean ${mean / minute} min vs ${h.wakeDelayMs / minute}", mean <= h.wakeDelayMs + 50 * minute)
        }
    }

    @Test
    fun `the bedtime moves from day to day and stays clear of the close`() {
        // #322 review: the day ran until the window closed, so many days ended within minutes of
        // it. The bedtime varies like the wake time, and is never at or after the close.
        for (h in personas) {
            val leads = (0 until 28).map { DailyRhythm.bedtimeLeadMs(h, monday.plusDays(it.toLong()).toEpochDay()) }
            assertTrue("${h.key}: every bedtime comes before the close: $leads", leads.all { it > 0 })
            val atClose = leads.count { it < 3 * minute }
            assertTrue("${h.key}: $atClose of 28 bedtimes within 3 min of the close", atClose <= 1)
            val median = leads.sorted()[leads.size / 2]
            val nearMedian = leads.count { kotlin.math.abs(it - median) <= minute }
            assertTrue("${h.key}: $nearMedian of 28 days within a minute of the median", nearMedian <= 10)
            assertTrue("${h.key}: median ${median / minute} min vs ${h.bedtimeLeadMs / minute}", median in h.bedtimeLeadMs / 2..h.bedtimeLeadMs * 2)
        }
        assertEquals("flat habits have no bedtime", 0L, DailyRhythm.bedtimeLeadMs(SessionHabits.DEFAULT, monday.toEpochDay()))
        assertEquals(null, DailyRhythm.bedtimeMs(SessionHabits.DEFAULT, at(monday, 12), 7, 23))
        assertEquals("an all-day window has none", null, DailyRhythm.bedtimeMs(personas[0], at(monday, 12), 0, 0))
        assertEquals("nor does a time outside the window", null, DailyRhythm.bedtimeMs(personas[0], at(monday, 23, 30), 7, 23))
    }

    @Test
    fun `nothing accrues after the bedtime, and the wind-down ends there`() {
        val day = monday.toEpochDay()
        val normal = personas.first { !DailyRhythm.isLateNight(it, day) }
        val lead = DailyRhythm.bedtimeLeadMs(normal, day)
        val bedtime = DailyRhythm.bedtimeMs(normal, at(monday, 12), 7, 23)!!
        // A 16-hour window has room for the whole shape, so the bedtime is the day's lead before 23:00.
        assertEquals(at(monday, 23) - lead, bedtime)
        val pace = DailyRhythm.pace(normal, 7, 23)
        assertEquals(0.0, pace.at(bedtime), 0.0)
        assertEquals(0.0, pace.at(bedtime + (at(monday, 23) - bedtime) / 2), 0.0)
        val justBefore = pace.at(bedtime - minute)
        assertTrue("winding down just before the bedtime: $justBefore", justBefore > 0.0 && justBefore < 0.1)
        assertTrue("busier an hour earlier", pace.at(bedtime - hour) > justBefore)

        val late = personas.first { DailyRhythm.isLateNight(it, day) }
        val lateBedtime = DailyRhythm.bedtimeMs(late, at(monday, 12), 7, 23)!!
        val latePace = DailyRhythm.pace(late, 7, 23)
        assertEquals("a late night has no wind-down", latePace.at(at(monday, 17)), latePace.at(lateBedtime - minute), 1e-9)
        assertEquals("but still a bedtime", 0.0, latePace.at(lateBedtime), 0.0)
    }

    @Test
    fun `a day's accrual is its day factor times the window, unless the plateau is capped`() {
        for (h in personas.take(15)) {
            val pace = DailyRhythm.pace(h, 7, 23)
            val budget = ActionBudget.holding(0.0, at(monday, 7)).also { it.pace = pace }
            var total = 0.0
            var t = at(monday, 7)
            while (t < at(monday, 23)) {
                t += 10 * minute
                val before = budget.available
                budget.accrue(t, 60)
                total += budget.available - before
                // Spend as it accrues, so the one-hour capacity never clips what accrued.
                while (budget.canSpend()) budget.spend()
            }
            val expected = DailyRhythm.dayFactor(h, monday.toEpochDay()) * 60 * 16
            assertTrue("${h.key}: $total vs $expected", total <= expected * 1.02)
            assertTrue("${h.key}: $total vs $expected", total >= expected * 0.6)
        }
    }

    @Test
    fun `time until saved accounts for the wait before waking`() {
        val h = personas.first { DailyRhythm.wakeDelayMs(it, monday.toEpochDay()) >= 60 * minute }
        val wake = DailyRhythm.wakeDelayMs(h, monday.toEpochDay())
        val budget = ActionBudget.holding(0.0, at(monday, 7)).also { it.pace = DailyRhythm.pace(h, 7, 23) }
        val wait = budget.msUntil(1.0, 60)
        assertTrue("waits past the wake time (${wake / minute} min): ${wait / minute} min", wait >= wake)
        assertTrue(wait < 6 * hour)
    }
}
