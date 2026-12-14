package com.canis.hejje.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

class StretchesTest {
    private val lat0 = 12.9716
    private val lon0 = 77.5946
    private fun north(m: Double) = lat0 + m / 110_540.0

    /** Drives north from the start for [seconds] at [speed]. */
    private fun northbound(id: Long, t: Long = DriveSim.T0, speed: Float = 15f, seconds: Int = 150, idleFirst: Int = 0) =
        TripTrack(id, listOf(DriveSim(t = t).apply { heading = 0.0 }.idle(idleFirst.coerceAtLeast(1)).drive(seconds, speed).segment()))

    @Test fun straightDrive_givesTimeAndDistanceBetweenThePoints() {
        val passes = Stretches.find(north(300.0), lon0, north(1_300.0), lon0, listOf(northbound(1)))
        val p = passes.single()
        assertEquals(1_000.0, p.distanceM, 15.0)
        assertEquals(1_000 / 15.0, p.durationMs / 1000.0, 2.5)
        assertEquals(15f, p.maxSpeed, 0.5f)
        assertTrue(p.lat.size >= 2)
        // A straight road: the drive is as long as the straight line, and does not turn.
        assertEquals(1.0, p.shape.circuity, 0.03)
        assertTrue(p.shape.twistiness < RouteShape.STRAIGHT_MAX)
    }

    @Test fun direction_matters() {
        val tracks = listOf(northbound(1))
        assertTrue(Stretches.find(north(1_300.0), lon0, north(300.0), lon0, tracks).isEmpty())
    }

    @Test fun outAndBack_countsEachDirectionOnce() {
        val sim = DriveSim().apply { heading = 0.0 }.drive(120, 15f).drive(10, 0f, accel = 3f).idle(30)
        sim.heading = 180.0
        sim.drive(130, 15f)
        val tracks = listOf(TripTrack(1, listOf(sim.segment())))
        assertEquals(1, Stretches.find(north(300.0), lon0, north(1_300.0), lon0, tracks).size)
        assertEquals(1, Stretches.find(north(1_300.0), lon0, north(300.0), lon0, tracks).size)
    }

    @Test fun waitingAtTheStart_isNotCounted() {
        // Parked at A for a minute before setting off: the time starts when the car leaves.
        val p = Stretches.find(lat0, lon0, north(600.0), lon0, listOf(northbound(1, idleFirst = 60))).single()
        assertTrue("took ${p.durationMs} ms", p.durationMs in 40_000L..50_000L)
    }

    @Test fun summary_findsTypicalFastestSlowest_andBestHour() {
        val day = 86_400_000L
        // 07:00 UTC drives are quick, 18:00 UTC drives are slow.
        val tracks = listOf(
            northbound(1, t = DriveSim.T0 - DriveSim.T0 % day + 7 * 3_600_000L, speed = 20f),
            northbound(2, t = DriveSim.T0 - DriveSim.T0 % day + day + 7 * 3_600_000L, speed = 19f),
            northbound(3, t = DriveSim.T0 - DriveSim.T0 % day + 18 * 3_600_000L, speed = 8f, seconds = 260),
            northbound(4, t = DriveSim.T0 - DriveSim.T0 % day + day + 18 * 3_600_000L, speed = 7f, seconds = 280),
        )
        val passes = Stretches.find(north(300.0), lon0, north(1_300.0), lon0, tracks)
        assertEquals(4, passes.size)
        val s = Stretches.summarize(passes, ZoneOffset.UTC)!!
        assertEquals(1L, s.fastest.tripId)
        assertEquals(4L, s.slowest.tripId)
        assertEquals(7, s.bestHour!!.first)
        assertEquals(18, s.worstHour!!.first)
        assertTrue(s.passes.first().start > s.passes.last().start) // newest first
    }

    @Test fun snap_findsTheNearestDrivenRoad_withinReach() {
        val tracks = listOf(northbound(1))
        val off = lon0 + 20 / (111_320.0 * Math.cos(Math.toRadians(lat0))) // 20 m east of the road
        val snapped = Stretches.snap(north(500.0), off, tracks, 50.0)
        assertNotNull(snapped)
        assertEquals(lon0, snapped!!.second, 1e-5)
        assertNull(Stretches.snap(north(500.0), lon0 + 0.01, tracks, 50.0)) // about 1 km away
    }

    @Test fun slice_followsTheRouteBetweenTwoTimes() {
        val t0 = 1_700_000_000_000L
        val sim = DriveSim(t = t0).apply { heading = 0.0 }
        sim.drive(600, 15f)
        val seg = sim.segment()
        val track = TripTrack(9, listOf(seg))
        assertEquals(seg.start to seg.end, Stretches.span(track))
        val p = Stretches.slice(track, t0 + 100_000, t0 + 400_000)!!
        assertEquals(300_000L, p.durationMs)
        // About 300 s at 15 m/s, measured along the simplified route line.
        assertEquals(4_500.0, p.distanceM, 4_500.0 * .05)
        assertEquals(0L, p.stoppedMs)
        assertTrue("goes north", p.lat.last() > p.lat.first())
        assertNull(Stretches.slice(track, t0 + 400_000, t0 + 100_000))
        assertNull(Stretches.slice(track, seg.end + 1_000, seg.end + 60_000))
    }

    @Test fun slice_acrossAParkedStop_countsTheStopButNotTheJump() {
        val t0 = 1_700_000_000_000L
        val a = DriveSim(t = t0).apply { heading = 90.0 }
        a.drive(300, 12f).drive(10, 0f, accel = 2f)
        val first = a.segment()
        val b = DriveSim(t = first.end + 120_000, lat = a.lat + 0.01, lon = a.lon).apply { heading = 90.0 }
        b.drive(300, 12f)
        val second = b.segment()
        val p = Stretches.slice(TripTrack(3, listOf(second, first)), first.start + 200_000, second.start + 100_000)!!
        assertEquals(second.start - first.end, p.stoppedMs)
        // ~100 s + ~100 s of driving at 12 m/s; the 1 km jump between the segments isn't counted.
        assertTrue("distance ${p.distanceM}", p.distanceM in 1_900.0..2_600.0)
    }

    @Test fun aTripInTwoRecordings_isFoundByTime_acrossTheStop() {
        // North for 150 s, switched off for 20 min, then north again from the same spot.
        val first = DriveSim().apply { heading = 0.0 }.drive(150, 15f)
        val second = DriveSim(t = first.t + 20 * 60_000L, lat = first.lat, lon = first.lon).apply { heading = 0.0 }.drive(150, 15f)
        val track = TripTrack(1, listOf(first.segment(), second.segment()))
        val a = north(1_000.0)
        val b = north(3_500.0)
        // Not one recording from A to B, so no pass in the usual sense.
        assertTrue(Stretches.find(a, lon0, b, lon0, listOf(track)).isEmpty())
        val ta = Stretches.timeNear(track, a, lon0)!!
        val tb = Stretches.timeNear(track, b, lon0)!!
        assertTrue(ta < track.segments[0].end && tb > track.segments[1].start)
        val part = Stretches.slice(track, ta, tb)!!
        assertEquals(2_500.0, part.distanceM, 150.0)
        assertTrue("parked ${part.stoppedMs}", part.stoppedMs >= 19 * 60_000L)
    }
}
