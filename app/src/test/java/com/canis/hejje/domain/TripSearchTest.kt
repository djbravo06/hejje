package com.canis.hejje.domain

import com.canis.hejje.data.PlaceRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

class TripSearchTest {
    private val zone: ZoneId = ZoneOffset.UTC
    private val today = LocalDate.of(2026, 12, 14) // a Monday
    private fun at(day: LocalDate, hour: Int = 9) = day.atTime(hour, 0).toInstant(ZoneOffset.UTC).toEpochMilli()

    private val trips = listOf(
        SearchTrip(1, at(today), 12_000.0, "Home · Koramangala, Bengaluru", "Office · Whitefield, Bengaluru", tags = listOf("Commute")),
        SearchTrip(2, at(today.minusDays(2)), 61_000.0, "Home", "Nandi Hills", note = "Sunrise with the family, then breakfast at the hill top", via = listOf("Hebbal", "Yelahanka")),
        SearchTrip(3, at(LocalDate.of(2026, 10, 12), 18), 148_000.0, "Home", "Mysuru", tags = listOf("Road trip"), via = listOf("Ramanagara", "Mandya")),
        SearchTrip(4, at(today.minusDays(9)), 4_000.0, "Indiranagar, Bengaluru", "MG Road, Bengaluru", note = "Picked up the cake", tags = listOf("Errand")),
        SearchTrip(5, at(today.minusDays(30)), 9_000.0, "Koramangala, Bengaluru", "Silk Board, Bengaluru"),
    )

    private fun ids(text: String) = TripSearch.search(TripSearch.parse(text, today), trips, zone).map { it.id }

    @Test fun places_matchWithTyposAndUnfinishedWords() {
        assertEquals(listOf(2L), ids("nandi"))
        assertEquals(listOf(2L), ids("nandi hils"))
        assertEquals(listOf(3L), ids("mysru"))
        assertEquals(listOf(1L, 5L), ids("koramangla"))
        assertEquals(listOf(1L, 5L), ids("koram"))
        assertEquals(listOf(5L), ids("silkboard"))
        assertEquals(listOf(4L), ids("mg road"))
    }

    @Test fun everyWordMustMatch_andBetterMatchesComeFirst() {
        // "home" matches four trips; "nandi" narrows it to one.
        assertEquals(listOf(2L), ids("home nandi"))
        assertEquals(listOf(2L), ids("home to nandi hills"))
        assertTrue(ids("home zzz").isEmpty())
        // A whole word beats a typo: "office" ends trip 1.
        assertEquals(1L, ids("office").first())
    }

    @Test fun placesOnTheWay_notesAndTags_match_andSayWhy() {
        val hit = TripSearch.search(TripSearch.parse("hebbal", today), trips, zone).single()
        assertEquals(2L, hit.id)
        assertEquals("Via Hebbal", hit.why)
        val note = TripSearch.search(TripSearch.parse("cake", today), trips, zone).single()
        assertEquals(4L, note.id)
        assertEquals("Note: Picked up the cake", note.why)
        // "trip" usually just joins words, but here it is part of a tag, and counts.
        assertEquals("Tag: Road trip", TripSearch.search(TripSearch.parse("road trip", today), trips, zone).first().why)
        assertEquals(listOf(1L), ids("commute"))
        assertEquals(listOf(2L), ids("breakfst"))
    }

    @Test fun dates_filter() {
        assertEquals(listOf(1L), ids("today"))
        assertEquals(listOf(3L), ids("12 oct"))
        assertEquals(listOf(3L), ids("october"))
        assertEquals(listOf(3L), ids("mysuru in october"))
        assertEquals(listOf(2L, 4L, 5L), ids("saturdays"))
        assertEquals(listOf(1L, 2L), ids("last 3 days"))
        assertEquals(listOf(3L), ids("evening"))
    }

    @Test fun distances_filter() {
        assertEquals(listOf(2L), ids("60 km"))
        assertEquals(listOf(2L, 3L), ids("over 50 km"))
        assertEquals(listOf(3L), ids("100+ km"))
        assertEquals(listOf(4L), ids("under 5 km"))
        assertEquals(listOf(3L), ids("mysuru over 100 km"))
    }

    @Test fun nothingTyped_showsEveryTrip_newestFirst() {
        assertEquals(listOf(1L, 2L, 4L, 5L, 3L), ids(""))
    }

    @Test fun nearAPoint_orAlongARoad_closestFirst() {
        fun track(id: Long, heading: Double) = TripTrack(id, listOf(DriveSim(t = DriveSim.T0 + id * 86_400_000L).apply { this.heading = heading }.drive(200, 15f).segment()))
        val north = track(1, 0.0)
        val east = track(2, 90.0)
        val r = north.segments.single().data.route
        val mid = r.size / 2
        // A point 100 m east of the northbound road, about 1.5 km from the start.
        val point = doubleArrayOf(r.lat[mid], r.lon[mid] + 100 / (111_320.0 * kotlin.math.cos(Math.toRadians(r.lat[mid]))))
        val near = TripNear.find(listOf(point), listOf(north, east), 300.0)
        assertEquals(listOf(1L), near.map { it.id })
        assertTrue("about 100 m: ${near[0].metres}", near[0].metres in 80.0..130.0)
        assertTrue(!near[0].started && !near[0].ended)
        // Both drives start at the same spot: near it, both started there.
        val start = doubleArrayOf(r.lat[0], r.lon[0])
        val both = TripNear.find(listOf(start), listOf(north, east), 300.0)
        assertEquals(setOf(1L, 2L), both.map { it.id }.toSet())
        assertTrue(both.all { it.started })
        // The northbound road itself, as a line: only the drive along it.
        val line = DoubleArray(r.size * 2) { if (it % 2 == 0) r.lat[it / 2] else r.lon[it / 2] }
        val along = TripNear.find(listOf(line), listOf(north, east), 50.0)
        assertTrue("north on it: ${along.map { it.id to it.metres }}", along.any { it.id == 1L && it.metres < 5 && it.started })
    }

    @Test fun mapAnswers_areRead_andRoadPiecesJoined() {
        val json = """
            [{"lat":"12.917","lon":"77.623","category":"highway","type":"trunk","name":"Silk Board Flyover",
              "boundingbox":["12.915","12.919","77.620","77.626"],"address":{"suburb":"BTM Layout","city":"Bengaluru"},
              "geojson":{"type":"LineString","coordinates":[[77.620,12.915],[77.623,12.917]]}},
             {"lat":"12.918","lon":"77.625","category":"highway","type":"trunk","name":"Silk Board Flyover",
              "geojson":{"type":"LineString","coordinates":[[77.623,12.917],[77.626,12.919]]}},
             {"lat":"12.917","lon":"77.622","category":"place","type":"neighbourhood","name":"Silk Board",
              "boundingbox":["12.910","12.924","77.615","77.629"],"address":{"city":"Bengaluru"}}]
        """.trimIndent()
        val hits = PlaceRepository.parseSearch(json)
        assertEquals(2, hits.size)
        val road = hits[0]
        assertTrue(road.road)
        assertEquals(2, road.lines.size)
        assertEquals("BTM Layout, Bengaluru", road.area)
        assertEquals(50.0, road.radius, 0.0)
        val place = hits[1]
        assertTrue(!place.road)
        assertEquals(1_000.0, place.radius, 0.0)
    }
}
