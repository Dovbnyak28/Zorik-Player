package app.zorik.player.epg

import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DayScheduleBuilderTest {

    private val zone: ZoneId = ZoneOffset.UTC

    private fun programme(id: String, startMillis: Long, stopMillis: Long) =
        EpgProgramme(channelId = "ch", startMillis = startMillis, stopMillis = stopMillis, title = id)

    // 2026-01-01T00:00:00Z
    private val dayStart = 1_767_225_600_000L
    private val hour = 60 * 60 * 1000L

    @Test
    fun `splits programmes into past current and upcoming`() {
        val past = programme("past", dayStart, dayStart + hour)
        val current = programme("current", dayStart + hour, dayStart + 2 * hour)
        val upcoming = programme("upcoming", dayStart + 2 * hour, dayStart + 3 * hour)
        val nowMillis = dayStart + hour + hour / 2

        val schedule = DayScheduleBuilder.build(listOf(upcoming, past, current), nowMillis, zone)

        assertEquals(listOf(past), schedule.past)
        assertEquals(current, schedule.current)
        assertEquals(listOf(upcoming), schedule.upcoming)
    }

    @Test
    fun `programme spanning midnight from yesterday counts as todays current`() {
        val spansMidnight = programme("late-night", dayStart - hour, dayStart + hour)
        val nowMillis = dayStart + hour / 2

        val schedule = DayScheduleBuilder.build(listOf(spansMidnight), nowMillis, zone)

        assertEquals(spansMidnight, schedule.current)
        assertEquals(emptyList<EpgProgramme>(), schedule.past)
        assertEquals(emptyList<EpgProgramme>(), schedule.upcoming)
    }

    @Test
    fun `programme starting just before midnight tonight is included as upcoming`() {
        val lateProgramme = programme("late", dayStart + 23 * hour, dayStart + 25 * hour)
        val nowMillis = dayStart

        val schedule = DayScheduleBuilder.build(listOf(lateProgramme), nowMillis, zone)

        assertEquals(listOf(lateProgramme), schedule.upcoming)
    }

    @Test
    fun `programme entirely on the previous day is excluded`() {
        val yesterday = programme("yesterday", dayStart - 3 * hour, dayStart - hour)
        val nowMillis = dayStart + hour

        val schedule = DayScheduleBuilder.build(listOf(yesterday), nowMillis, zone)

        assertEquals(emptyList<EpgProgramme>(), schedule.past)
        assertNull(schedule.current)
        assertEquals(emptyList<EpgProgramme>(), schedule.upcoming)
    }

    @Test
    fun `programme entirely on the next day is excluded`() {
        val tomorrow = programme("tomorrow", dayStart + 25 * hour, dayStart + 27 * hour)
        val nowMillis = dayStart + hour

        val schedule = DayScheduleBuilder.build(listOf(tomorrow), nowMillis, zone)

        assertEquals(emptyList<EpgProgramme>(), schedule.upcoming)
    }

    @Test
    fun `empty input yields empty schedule`() {
        val schedule = DayScheduleBuilder.build(emptyList(), dayStart, zone)

        assertEquals(emptyList<EpgProgramme>(), schedule.past)
        assertNull(schedule.current)
        assertEquals(emptyList<EpgProgramme>(), schedule.upcoming)
    }

    @Test
    fun `explicit date exposes tomorrow without changing the clock`() {
        val tomorrow = programme("tomorrow", dayStart + 25 * hour, dayStart + 26 * hour)
        val todayNow = dayStart + 2 * hour

        val schedule = DayScheduleBuilder.build(
            listOf(tomorrow),
            todayNow,
            zone,
            LocalDate.of(2026, 1, 2),
        )

        assertEquals(listOf(tomorrow), schedule.upcoming)
        assertNull(schedule.current)
    }

    @Test
    fun `explicit historical date never marks an overnight listing as current`() {
        val overnight = programme("overnight", dayStart - hour, dayStart + hour)
        val todayNow = dayStart + 2 * hour

        val schedule = DayScheduleBuilder.build(
            listOf(overnight),
            todayNow,
            zone,
            LocalDate.of(2025, 12, 31),
        )

        assertEquals(listOf(overnight), schedule.past)
        assertNull(schedule.current)
        assertEquals(emptyList<EpgProgramme>(), schedule.upcoming)
    }

    /**
     * The clocks go back on the last Sunday of October, making that local day 25 hours long. A day
     * end computed as "start + 24h" lands at 23:00 and takes the evening's last hour of listings
     * with it - in Ukraine, prime time.
     */
    @Test
    fun `on the 25-hour day the last hour of the evening is still today`() {
        val kyiv = ZoneId.of("Europe/Kyiv")
        val lateShow = programme(
            "23:30 on the day the clocks go back",
            startMillis = ZonedDateTime.of(2026, 10, 25, 23, 30, 0, 0, kyiv).toInstant().toEpochMilli(),
            stopMillis = ZonedDateTime.of(2026, 10, 26, 0, 30, 0, 0, kyiv).toInstant().toEpochMilli(),
        )
        val nowMillis = ZonedDateTime.of(2026, 10, 25, 20, 0, 0, 0, kyiv).toInstant().toEpochMilli()

        val schedule = DayScheduleBuilder.build(listOf(lateShow), nowMillis, kyiv)

        assertEquals(listOf(lateShow), schedule.upcoming)
    }

    /**
     * And forward on the last Sunday of March, making that day 23 hours long - where the same
     * arithmetic overshoots instead, pulling the small hours of the *next* day into today's guide.
     */
    @Test
    fun `on the 23-hour day tomorrow morning does not leak into today`() {
        val kyiv = ZoneId.of("Europe/Kyiv")
        val tomorrow = programme(
            "00:30 the morning after the clocks go forward",
            startMillis = ZonedDateTime.of(2026, 3, 30, 0, 30, 0, 0, kyiv).toInstant().toEpochMilli(),
            stopMillis = ZonedDateTime.of(2026, 3, 30, 1, 30, 0, 0, kyiv).toInstant().toEpochMilli(),
        )
        val nowMillis = ZonedDateTime.of(2026, 3, 29, 20, 0, 0, 0, kyiv).toInstant().toEpochMilli()

        val schedule = DayScheduleBuilder.build(listOf(tomorrow), nowMillis, kyiv)

        assertEquals(emptyList<EpgProgramme>(), schedule.upcoming)
    }

    /**
     * The three lists are everything the guide sheet draws, so a programme in none of them is a
     * programme nobody can see.
     *
     * They used to be three independent filters - finished, "the first one airing", starts later -
     * and those only partition the day while at most one programme is airing at a time. Overlapping
     * listings are routine (see [ProgrammeLookup], which exists partly because feeds disagree with
     * themselves about where one programme stops and the next starts), and the second of two
     * overlapping programmes matched none of the three: not finished, not the first airing one, not
     * starting later. It was dropped from the day without a trace.
     */
    @Test
    fun `a second programme airing at the same time is still somewhere in the day`() {
        val long = programme("long", dayStart, dayStart + 3 * hour)
        val overlapping = programme("overlapping", dayStart + hour, dayStart + 2 * hour)
        val nowMillis = dayStart + hour + hour / 2

        val schedule = DayScheduleBuilder.build(listOf(long, overlapping), nowMillis, zone)

        assertEquals(long, schedule.current)
        assertEquals(
            "the overlapping programme has to be drawn somewhere",
            listOf(overlapping),
            schedule.past + schedule.upcoming,
        )
    }

    /** The same rule stated as an invariant, so a future rewrite of the bucketing cannot lose a
     * programme in some other shape of feed. */
    @Test
    fun `every programme of the day lands in exactly one bucket`() {
        val programmes = listOf(
            programme("finished", dayStart, dayStart + hour),
            programme("airing", dayStart + hour, dayStart + 4 * hour),
            programme("airing too", dayStart + 2 * hour, dayStart + 3 * hour),
            programme("zero length, now", dayStart + 2 * hour + hour / 2, dayStart + 2 * hour + hour / 2),
            programme("later", dayStart + 5 * hour, dayStart + 6 * hour),
        )
        val nowMillis = dayStart + 2 * hour + hour / 2

        val schedule = DayScheduleBuilder.build(programmes, nowMillis, zone)

        val drawn = schedule.past + listOfNotNull(schedule.current) + schedule.upcoming
        assertEquals("nothing drawn twice", drawn.size, drawn.distinct().size)
        assertEquals(
            "nothing dropped",
            programmes.map { it.title }.toSet(),
            drawn.map { it.title }.toSet(),
        )
    }

    @Test
    fun `unsorted input is sorted before bucketing`() {
        val first = programme("first", dayStart, dayStart + hour)
        val second = programme("second", dayStart + hour, dayStart + 2 * hour)
        val third = programme("third", dayStart + 2 * hour, dayStart + 3 * hour)
        val nowMillis = dayStart + 3 * hour + hour / 2

        val schedule = DayScheduleBuilder.build(listOf(third, first, second), nowMillis, zone)

        assertEquals(listOf(first, second, third), schedule.past)
    }

    /** A listing with no stop time, which the XMLTV parser records as ending where it starts. */
    private fun open(id: String, startMillis: Long) = programme(id, startMillis, startMillis)

    private fun ProgrammeLookup.currentTitle(programmes: List<EpgProgramme>, nowMillis: Long): String? =
        currentAndNext(programmes.sortedBy { it.startMillis }, nowMillis).current?.title

    /**
     * XMLTV makes `stop` optional, and a feed without it means "until the next one starts" - which
     * is how [ProgrammeLookup] has always read it for the player's "now" line. The guide sheet read
     * each such listing as over the moment it began, so it showed the programme on air as past and
     * nothing at all as current.
     */
    @Test
    fun `a feed without stop times has the programme on air that the player shows`() {
        val morning = open("morning", dayStart + 10 * hour)
        val midday = open("midday", dayStart + 11 * hour)
        val afternoon = open("afternoon", dayStart + 12 * hour)
        val nowMillis = dayStart + 11 * hour + hour / 2

        val schedule = DayScheduleBuilder.build(listOf(afternoon, morning, midday), nowMillis, zone)

        assertEquals(
            ProgrammeLookup.currentTitle(listOf(morning, midday, afternoon), nowMillis),
            schedule.current?.title,
        )
        assertEquals("midday", schedule.current?.title)
        assertEquals("it runs until the next listing starts", dayStart + 12 * hour, schedule.current?.stopMillis)
        assertEquals(listOf("morning"), schedule.past.map { it.title })
        assertEquals(dayStart + 11 * hour, schedule.past.single().stopMillis)
        assertEquals(listOf("afternoon"), schedule.upcoming.map { it.title })
    }

    @Test
    fun `a stop-less listing at midnight opens the day it starts`() {
        val midnight = open("midnight", dayStart)
        val later = open("later", dayStart + hour)

        val schedule = DayScheduleBuilder.build(listOf(midnight, later), dayStart + hour / 2, zone)

        assertEquals("midnight", schedule.current?.title)
        assertEquals(listOf("later"), schedule.upcoming.map { it.title })
    }

    /** The last listing of a feed without stop times has no end to borrow; the player keeps it on
     * air, and so does the guide, rather than calling it over the moment it started. */
    @Test
    fun `the last stop-less listing stays on air, as in the player`() {
        val evening = open("evening", dayStart + 20 * hour)
        val night = open("night", dayStart + 22 * hour)
        val nowMillis = dayStart + 23 * hour

        val schedule = DayScheduleBuilder.build(listOf(evening, night), nowMillis, zone)

        assertEquals(ProgrammeLookup.currentTitle(listOf(evening, night), nowMillis), schedule.current?.title)
        assertEquals("night", schedule.current?.title)
        assertEquals(listOf("evening"), schedule.past.map { it.title })
    }

    @Test
    fun `stop times a feed does give are kept as they are`() {
        val declared = programme("declared", dayStart + 10 * hour, dayStart + 10 * hour + hour / 2)
        val next = programme("next", dayStart + 11 * hour, dayStart + 12 * hour)

        val schedule = DayScheduleBuilder.build(listOf(declared, next), dayStart + 10 * hour + 45 * 60_000L, zone)

        assertEquals(listOf(declared), schedule.past)
        assertNull(schedule.current)
        assertEquals(listOf(next), schedule.upcoming)
    }
}
