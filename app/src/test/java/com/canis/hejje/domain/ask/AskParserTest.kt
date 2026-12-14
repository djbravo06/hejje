package com.canis.hejje.domain.ask

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * Many ways of asking the same things: each must give the right kind of question, places and dates.
 * Format: question | INTENT or INTENT:METRIC | places as ROLE text, comma separated ("-" none) | date label ("-" none).
 */
class AskParserTest {
    private val today = LocalDate.of(2026, 12, 14) // a Monday
    private val known = listOf(
        KnownName("Home", KnownName.Kind.PLACE, 12.97, 77.59, 100.0),
        KnownName("Office", KnownName.Kind.PLACE, 12.93, 77.62, 150.0),
        KnownName("Silk Board flyover", KnownName.Kind.SEGMENT, points = doubleArrayOf(12.91, 77.62, 12.92, 77.63)),
        KnownName("Commute", KnownName.Kind.TAG),
        KnownName("Errands", KnownName.Kind.TAG),
        KnownName("Indiranagar", KnownName.Kind.AREA, 12.97, 77.64, 1500.0),
        KnownName("Mysuru", KnownName.Kind.AREA, 12.30, 76.64, 1500.0),
        KnownName("Electronic City", KnownName.Kind.AREA, 12.84, 77.66, 1500.0),
        KnownName("Café Coffee Day", KnownName.Kind.PLACE, 12.95, 77.60, 80.0),
    )

    private val cases = """
        best time from home to office | BEST_TIME | FROM Home, TO Office | -
        Best time from Home to the Office | BEST_TIME | FROM Home, TO Office | -
        fastest home to office | BEST_TIME | FROM Home, TO Office | -
        quickest drive home to office | BEST_TIME | FROM Home, TO Office | -
        how long does it take from home to office | BEST_TIME | FROM Home, TO Office | -
        how long does it usually take to get from home to office | BEST_TIME | FROM Home, TO Office | -
        home → office | BEST_TIME | FROM Home, TO Office | -
        home to office | BEST_TIME | FROM Home, TO Office | -
        office to home best time | BEST_TIME | FROM Office, TO Home | -
        when should I leave home for office | BEST_TIME | FROM Home, TO Office | -
        best time to leave from home to office | BEST_TIME | FROM Home, TO Office | -
        usual time between home and office | BEST_TIME | FROM Home, TO Office | -
        typical time from hom to ofice | BEST_TIME | FROM Home, TO Office | -
        best time from home to office last month | BEST_TIME | FROM Home, TO Office | Last month
        fastest from indiranagar to electronic city | BEST_TIME | FROM Indiranagar, TO Electronic City | -
        best time from koramangala to whitefield | BEST_TIME | FROM koramangala, TO whitefield | -
        quickest from hosur to krishnagiri in october | BEST_TIME | FROM hosur, TO krishnagiri | October
        slowest drive from home to office this year | BEST_TIME | FROM Home, TO Office | This year
        home to office mornings | BEST_TIME | FROM Home, TO Office | -
        how long did I spend on silk board double decker flyover today | ROAD_TIME | ON silk board double decker flyover | Today
        How long did I spend on the Silk Board flyover today? | ROAD_TIME | ON Silk Board flyover | Today
        time on silk board flyover this week | ROAD_TIME | ON Silk Board flyover | This week
        silk board flyover today | ROAD_TIME | NONE Silk Board flyover | Today
        silkbord flyover yesterday | ROAD_TIME | NONE Silk Board flyover | Yesterday
        how long on hosur road last week | ROAD_TIME | ON hosur road | Last week
        time spent on outer ring road this month | ROAD_TIME | ON outer ring road | This month
        how much time on nice road in november | ROAD_TIME | ON nice road | November
        how long did i take on the hebbal flyover | ROAD_TIME | ON hebbal flyover | -
        time on mg road | ROAD_TIME | ON mg road | -
        how long did I spend around silk board junction today | NEAR_TIME | AT silk board junction | Today
        time near majestic yesterday | NEAR_TIME | AT majestic | Yesterday
        how long was i at the airport | NEAR_TIME | AT airport | -
        time spent around indiranagar this week | NEAR_TIME | AT Indiranagar | This week
        how far did i drive last month | TOTAL:DISTANCE | - | Last month
        how many km this week | TOTAL:DISTANCE | - | This week
        how many kilometres did I drive in october | TOTAL:DISTANCE | - | October
        distance today | TOTAL:DISTANCE | - | Today
        km driven this year | TOTAL:DISTANCE | - | This year
        how far did i drive for commute this month | TOTAL:DISTANCE | - | This month
        how far have i driven | TOTAL:DISTANCE | - | -
        how far did i drive to mysuru | TOTAL:DISTANCE | TO Mysuru | -
        how many miles last week | TOTAL:DISTANCE | - | Last week
        how many trips this week | TOTAL:TRIPS | - | This week
        how many drives last month | TOTAL:TRIPS | - | Last month
        number of trips in 2025 | TOTAL:TRIPS | - | 2025
        how many times did i go to office this month | TOTAL:TRIPS | TO Office | This month
        how often do i go to indiranagar | TOTAL:TRIPS | TO Indiranagar | -
        how many hours did i drive this week | TOTAL:TIME | - | This week
        how much time did i spend driving last month | TOTAL:TIME | - | Last month
        driving time this year | TOTAL:TIME | - | This year
        time stuck in traffic last week | TOTAL:IDLE | - | Last week
        idle time this month | TOTAL:IDLE | - | This month
        how long was i idling today | TOTAL:IDLE | - | Today
        how much traffic yesterday | TOTAL:IDLE | - | Yesterday
        total climb this year | TOTAL:CLIMB | - | This year
        how much did i climb last month | TOTAL:CLIMB | - | Last month
        average speed this week | TOTAL:AVG_SPEED | - | This week
        my avg speed last month | TOTAL:AVG_SPEED | - | Last month
        cruising speed this year | TOTAL:AVG_SPEED | - | This year
        time above 100 km/h this month | TOTAL:ABOVE_SPEED | - | This month
        how long over 90 kmph last week | TOTAL:ABOVE_SPEED | - | Last week
        time faster than 120 this year | TOTAL:ABOVE_SPEED | - | This year
        night drives this month | TOTAL:NIGHT | - | This month
        how much did i drive at night last month | TOTAL:DISTANCE | - | Last month
        when did i last go to mysuru | LAST_VISIT | TO Mysuru | -
        when was i last in indiranagar | LAST_VISIT | AT Indiranagar | -
        last time i went to the office | LAST_VISIT | TO Office | -
        when did I last visit nandi hills | LAST_VISIT | TO nandi hills | -
        last visit to cafe coffee day | LAST_VISIT | TO Café Coffee Day | -
        when did i last drive on silk board flyover | LAST_VISIT | ON Silk Board flyover | -
        most recent trip to mysuru | LAST_VISIT | TO Mysuru | -
        trips to mysuru | TRIPS | TO Mysuru | -
        show my trips to office in november | TRIPS | TO Office | November
        drives from home last week | TRIPS | FROM Home | Last week
        list trips to indiranagar this year | TRIPS | TO Indiranagar | This year
        which trips went to electronic city | TRIPS | TO Electronic City | -
        trips yesterday | TRIPS | - | Yesterday
        mysuru | TRIPS | NONE Mysuru | -
        longest trip this year | LONGEST | - | This year
        my longest drive ever | LONGEST | - | All time
        biggest trip last month | LONGEST | - | Last month
        top speed this week | TOP_SPEED | - | This week
        what was my max speed in october | TOP_SPEED | - | October
        how fast did i go last month | TOP_SPEED | - | Last month
        highest point this year | HIGHEST | - | This year
        highest altitude ever | HIGHEST | - | All time
        longest streak | STREAK | - | -
        how many days in a row did i drive | STREAK | - | -
        smoothest trip this month | SMOOTHEST | - | This month
        when do i usually leave for office | DEPARTURE | TO Office | -
        what time do i leave home | DEPARTURE | NONE Home | -
        usual departure time on weekdays | DEPARTURE | - | -
        which day do i drive most | BUSIEST_DAY | - | -
        busiest day this year | BUSIEST_DAY | - | This year
        what day of the week do i drive the most | BUSIEST_DAY | - | -
        most visited place this year | MOST_VISITED | - | This year
        where do i go most often | MOST_VISITED | - | -
        my favourite places | MOST_VISITED | - | -
        new places this month | NEW_PLACES | - | This month
        places i went for the first time this year | NEW_PLACES | - | This year
        farthest from home | FARTHEST | FROM Home | -
        furthest i have been this year | FARTHEST | - | This year
        where did i park | PARKED | - | -
        where is my car | PARKED | - | -
        where did I leave the car | PARKED | - | -
        compare this month with last month | COMPARE | - | This month
        this week vs last week | COMPARE | - | This week
        november vs october | COMPARE | - | November
        did i drive more than last month | COMPARE | - | Last month
        compare october and november | COMPARE | - | October
        hard braking this month | HARD | - | This month
        how many hard brakes last week | HARD | - | Last week
        harsh acceleration this year | HARD | - | This year
        brakes today | HARD | - | Today
        average km/l last month | FUEL | - | Last month
        fuel used this year | FUEL | - | This year
        mileage this week | FUEL | - | This week
        how much petrol did i burn in october | FUEL | - | October
        stops this week | STOPS | - | This week
        longest stop last month | STOPS | - | Last month
        how many breaks did i take this month | STOPS | - | This month
        when will i reach 10000 km | MILESTONE | - | -
        when will i hit 25k km | MILESTONE | - | -
        total km ever | TOTAL:DISTANCE | - | All time
        odometer | MILESTONE | - | -
        summarise last week | SUMMARY | - | Last week
        summarize my month | SUMMARY | - | -
        recap of this year | SUMMARY | - | This year
        how was my week | SUMMARY | - | -
        overview of october | SUMMARY | - | October
        last week | SUMMARY | - | Last week
        km per month | CHART | - | -
        distance per week this year | CHART | - | This year
        monthly distance | CHART | - | -
        is my commute getting faster | CHART | - | -
        drives in october on a map | MAP | - | October
        show this month's trips on a map | MAP | - | This month
        map of trips to mysuru | MAP | TO Mysuru | -
        how far did i drive 1-15 oct | TOTAL:DISTANCE | - | 1–15 Oct
        how far did i drive from 1 oct to 15 oct | TOTAL:DISTANCE | - | 1–15 Oct
        trips on 5 oct | TRIPS | - | 5 Oct
        how far did i drive in the last 3 months | TOTAL:DISTANCE | - | Last 3 months
        trips in the past 10 days | TRIPS | - | Last 10 days
        distance in october 2025 | TOTAL:DISTANCE | - | October 2025
        how far did i drive on weekends this month | TOTAL:DISTANCE | - | This month
        trips this morning | TRIPS | - | Today
        how far did I drive the day before yesterday | TOTAL:DISTANCE | - | 12 Dec
        hello | UNKNOWN | - | -
        what is the weather | UNKNOWN | - | -
    """.trimIndent().lines().filter { it.isNotBlank() }

    @Test fun everyWording_isReadAsExpected() {
        val wrong = ArrayList<String>()
        for (line in cases) {
            val (question, kind, places, date) = line.split('|').map { it.trim() }
            val q = AskParser.parse(question, today, known)
            val (intent, metric) = kind.split(':').let { it[0] to it.getOrNull(1) }
            val gotPlaces = q.places.joinToString(", ") { "${it.role} ${it.known?.name ?: it.text}" }.ifEmpty { "-" }
            val gotDate = q.dates.spans.firstOrNull()?.label ?: "-"
            val ok = q.intent.name == intent && (metric == null || q.metric.name == metric) &&
                gotPlaces.equals(places, ignoreCase = true) && gotDate == date
            if (!ok) wrong += "$question\n    want $kind | $places | $date\n    got  ${q.intent}:${q.metric} | $gotPlaces | $gotDate"
        }
        assertTrue("${wrong.size} of ${cases.size} read wrongly:\n" + wrong.joinToString("\n"), wrong.isEmpty())
    }

    @Test fun tags_areFilters_notPlaces() {
        val q = AskParser.parse("how far did i drive for errands this month", today, known)
        assertEquals(listOf("Errands"), q.tags)
        assertTrue(q.places.isEmpty())
        assertEquals(AskIntent.TOTAL, q.intent)
    }

    @Test fun weekendsAndParts_ofTheDay_areRead() {
        val q = AskParser.parse("trips on weekends in the evening last month", today, known)
        assertEquals(true, q.dates.weekends)
        assertEquals(Daypart.EVENING, q.dates.daypart)
        assertEquals("Last month", q.dates.spans.single().label)
    }

    @Test fun twoPeriods_areBothKept_forComparing() {
        val q = AskParser.parse("compare october and november", today, known)
        assertEquals(listOf("October", "November"), q.dates.spans.map { it.label })
        val s = q.dates.spans[0]
        assertEquals(LocalDate.of(2026, 10, 1), s.from)
        assertEquals(LocalDate.of(2026, 10, 31), s.to)
    }

    @Test fun aMonthNotYetStarted_isLastYears() {
        // In December, "January" is the one that already happened.
        val q = AskParser.parse("distance in january", LocalDate.of(2026, 5, 10), known)
        assertEquals(LocalDate.of(2026, 1, 1), q.dates.spans.single().from)
        val q2 = AskParser.parse("distance in august", LocalDate.of(2026, 5, 10), known)
        assertEquals(LocalDate.of(2025, 8, 1), q2.dates.spans.single().from)
    }

    @Test fun numbers_areRead() {
        assertEquals(10000, AskParser.parse("when will I reach 10,000 km", today, known).number)
        assertEquals(25000, AskParser.parse("when will i hit 25k km", today, known).number)
        assertEquals(100, AskParser.parse("time above 100 km/h", today, known).number)
    }
}
