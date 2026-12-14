package com.canis.hejje.domain.ask

import com.canis.hejje.domain.DriveSim
import com.canis.hejje.domain.Formatter
import com.canis.hejje.domain.Geo
import com.canis.hejje.domain.NamedPlace
import com.canis.hejje.domain.TripTrack
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/** Answers worked out from simulated drives: four Home → Office drives north at different speeds. */
class AskEngineTest {
    private val day = 86_400_000L
    private val zone: ZoneId = ZoneOffset.UTC
    private val tracks: List<TripTrack> = (1L..4L).map { id ->
        TripTrack(id, listOf(DriveSim(t = DriveSim.T0 + id * day).apply { heading = 0.0 }.drive(4, 8f + id * 2).drive((2_500 / (8f + id * 2)).toInt(), 8f + id * 2).segment()))
    }
    private val trips = tracks.map { t ->
        val s = t.segments.single()
        val r = s.data.route
        var m = 0.0
        for (i in 1 until r.size) m += Geo.distance(r.lat[i - 1], r.lon[i - 1], r.lat[i], r.lon[i])
        AskTrip(
            t.tripId, s.start, s.end, m, s.end - s.start, r.v.max(), r.lat.first(), r.lon.first(), r.lat.last(), r.lon.last(),
            endPlace = "Koramangala, Bengaluru", hardBrakes = t.tripId.toInt() % 2, elevGain = 10f,
        )
    }
    private val home = NamedPlace(1, "Home", trips[0].startLat, trips[0].startLon, 100.0, icon = "home")
    private val office = NamedPlace(2, "Office", trips[0].endLat, trips[0].endLon, 150.0, icon = "work")
    private val today = Instant.ofEpochMilli(trips.last().start).atZone(zone).toLocalDate()

    /** The road the drives use from 0.8 km to 1.8 km: "the flyover". */
    private fun flyover(): DoubleArray {
        val r = tracks[0].segments.single().data.route
        val out = ArrayList<Double>()
        var m = 0.0
        for (i in 0 until r.size) {
            if (i > 0) m += Geo.distance(r.lat[i - 1], r.lon[i - 1], r.lat[i], r.lon[i])
            if (m in 800.0..1_800.0) { out += r.lat[i]; out += r.lon[i] }
        }
        return out.toDoubleArray()
    }

    private var searched = 0

    private fun engine(lookup: Boolean = true, offline: Boolean = false) = AskEngine(
        AskData(
            trips, listOf(home, office), emptyList(), today, zone, Formatter(), null, lookup,
            tracks = { tracks },
            search = { name, _ ->
                searched++
                when {
                    offline -> null
                    name.contains("flyover") -> listOf(MapHit("Silk Board Flyover", 0.0, 0.0, road = true, lines = listOf(flyover())))
                    name.contains("mall") -> listOf(MapHit("Forum Mall", office.lat + 0.0005, office.lon, road = false, sizeM = 80.0))
                    else -> emptyList()
                }
            },
        ),
    )

    private fun ask(q: String, e: AskEngine = engine()) = runBlocking { e.answer(q) }

    @Test fun bestTime_betweenTwoSavedPlaces_usesEveryDrive() {
        val a = ask("best time from home to office")
        assertEquals("Home → Office", a.title)
        assertNotNull(a.headline)
        assertEquals("4", a.facts.first { it.label == "Drives" }.value)
        // The fastest is the last trip (the highest speed), and it can be opened.
        assertEquals(4L, a.facts.first { it.label == "Fastest" }.tripId)
        assertEquals(4, a.tripIds.size)
        assertNotNull("can be opened as a segment", a.segment)
    }

    @Test fun timeOnARoad_foundOnTheMap_isTheDrivesOnIt() {
        val a = ask("How long did I spend on silk board double decker flyover today?")
        assertTrue(a.title, a.title.startsWith("Silk Board Flyover · Today"))
        assertEquals("1 drive", a.sub)
        // About 1 km at 16 m/s: roughly a minute.
        assertTrue("${a.headline}", a.headline!!.contains("min") || a.headline!!.contains("s"))
        assertEquals(listOf(4L), a.tripIds)
        assertTrue(a.facts.first { it.label == "Usually" }.value.contains("4 drives"))
        assertEquals(AskEngine.FLYOVER_NOTE, a.note)
        val seg = a.segment!!
        val length = Geo.distance(seg[0], seg[1], seg[2], seg[3])
        assertTrue("the segment covers the flyover: $length m", length in 800.0..1_100.0)
    }

    @Test fun aPlaceOnTheMap_isMatchedToTheTripsThatEndThere() {
        val a = ask("when did i last go to forum mall")
        assertEquals("Forum Mall", a.title)
        assertEquals("Today", a.headline)
        assertEquals(listOf(4L), a.tripIds)
    }

    @Test fun mapLookupsOff_saysHowToTurnThemOn_andSendsNothing() {
        searched = 0
        val a = ask("time on hebbal flyover", engine(lookup = false))
        assertTrue("${a.headline}", a.headline!!.contains("Look up place names"))
        assertEquals(0, searched)
    }

    @Test fun offline_isSaidPlainly() {
        val a = ask("time on hebbal flyover", engine(offline = true))
        assertTrue("${a.headline}", a.headline!!.contains("internet"))
    }

    @Test fun totals_areExact() {
        val a = ask("how far did i drive")
        val total = trips.sumOf { it.distanceM }
        assertEquals(Formatter().distance(total), a.headline)
        assertEquals("4 trips", a.sub)
        assertEquals("2", ask("how many hard brakes").headline)
    }

    @Test fun records_andSummaries_name_theTrip() {
        val a = ask("top speed")
        assertEquals(listOf(4L), a.tripIds)
        val s = ask("summarise all time")
        assertTrue(s.note!!.contains("4 trips"))
    }

    @Test fun nonsense_isNotGuessed_butExamplesAreOffered() {
        val a = ask("hello")
        assertFalse(a.understood)
        assertTrue(a.suggestions.isNotEmpty())
        assertTrue("uses this phone's places", a.suggestions.any { it.contains("Home") && it.contains("Office") })
    }

    @Test fun aSavedPlaceThatIsMissing_isNotLookedUp() {
        searched = 0
        val a = ask("best time from home to gym")
        assertTrue("${a.headline}", a.headline!!.contains("No saved place called Gym"))
        assertEquals(0, searched)
    }
}
