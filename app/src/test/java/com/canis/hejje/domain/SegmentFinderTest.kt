package com.canis.hejje.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SegmentFinderTest {
    private val day = 86_400_000L

    /** Drives north for [north] s, then for [then] s on [turn] (degrees), at 15 m/s. */
    private fun trip(id: Long, north: Int = 170, turn: Double? = null, then: Int = 0, heading: Double = 0.0, lat: Double = 12.9716) =
        TripTrack(id, listOf(DriveSim(t = DriveSim.T0 + id * day, lat = lat).apply { this.heading = heading }.drive(north, 15f)
            .apply { if (turn != null) { this.heading = turn; drive(then, 15f) } }.segment()))

    @Test fun aRoadDrivenFourTimes_isFound_withItsDrives() {
        val tracks = (1L..4L).map { trip(it) } + trip(10, heading = 90.0) + trip(11, heading = 90.0)
        val found = SegmentFinder.find(tracks)
        val s = found.single()
        assertEquals(4, s.summary.passes.size)
        assertTrue("about 2.5 km: ${s.summary.distanceM}", s.summary.distanceM in 1_800.0..2_700.0)
        assertTrue(s.bLat > s.aLat)
    }

    @Test fun theOtherDirection_andRareRoads_areNotCounted() {
        // Two drives south along the same road and two elsewhere: never three the same way.
        val start = 12.9716 + 2_500 / 110_540.0
        val tracks = listOf(trip(1), trip(2), trip(3, heading = 180.0, lat = start), trip(4, heading = 180.0, lat = start))
        assertTrue(SegmentFinder.find(tracks).isEmpty())
    }

    @Test fun routesThatPart_areSplitWhereTheyPart() {
        // Six drives share 2.5 km north, then three turn east and three west.
        val tracks = (1L..3L).map { trip(it, turn = 90.0, then = 120) } + (4L..6L).map { trip(it, turn = 270.0, then = 120) }
        val found = SegmentFinder.find(tracks)
        val shared = found.first()
        assertEquals(6, shared.summary.passes.size)
        assertTrue("the shared road: ${shared.summary.distanceM}", shared.summary.distanceM in 1_800.0..2_800.0)
        assertTrue("east and west found too: ${found.map { it.summary.passes.size }}", found.count { it.summary.passes.size == 3 } == 2)
    }

    @Test fun routesThatDriftApartSlowly_endWhereTheyReallyPart() {
        fun drive(id: Long, shape: Int): TripTrack {
            val sim = DriveSim(t = DriveSim.T0 + id * day, pressureAtStart = 915f)
            sim.drive(240, 14f).drive(30, 9f, turnPerSec = 3.0).drive(300, 22f, climbPerSec = 0.1f).drive(8, 0f, accel = 4.2f).idle(70)
                .drive(200, 16f, turnPerSec = -0.4 * shape).drive(25, 8f, turnPerSec = -3.0).drive(260, 27f, climbPerSec = -0.05f).drive(20, 0f, accel = 1.6f)
            return TripTrack(id, listOf(sim.segment()))
        }
        // Six drives share about 10 km, then bend away in pairs: two of a kind is not enough.
        val s = SegmentFinder.find((1L..6L).map { drive(it, (it % 3 + 1).toInt()) }).single()
        assertEquals(6, s.summary.passes.size)
        assertTrue("shared part: ${s.summary.distanceM}", s.summary.distanceM in 9_500.0..11_500.0)
    }

    @Test fun savedSegments_areLeftOut() {
        val tracks = (1L..4L).map { trip(it) }
        val s = SegmentFinder.find(tracks).single()
        assertTrue(SegmentFinder.find(tracks, skip = listOf(doubleArrayOf(s.aLat, s.aLon, s.bLat, s.bLon))).isEmpty())
    }
}
