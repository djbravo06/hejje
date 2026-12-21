package com.canis.hejje.domain.roads

import com.canis.hejje.domain.RawPoint
import com.canis.hejje.domain.StatsCalculator
import com.canis.hejje.domain.TripProcessor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.random.Random

class RoadSnapTest {
    private val key = TileKey(11724, 7599)
    private val bytes = javaClass.getResource("/roads/14-11724-7599.pbf")!!.readBytes()
    private val net = RoadNet.build(mapOf(key to bytes), TileKey.lat(key.y + 0.5), TileKey.lon(key.x + 0.5), bicycle = false)

    /** Raw fixes once a second along a chain of connected main roads, with GPS noise and a 2-minute stop. */
    private fun recording(): Pair<List<RawPoint>, Double> {
        val road = net.pieces.filter { it.cls in setOf("primary", "trunk", "secondary") }.maxByOrNull { it.length }!!
        val r = Random(7)
        val out = ArrayList<RawPoint>()
        var t = 1_700_000_000_000L
        val speed = 11.0
        var s = 0.0
        val stopAt = road.length / 2
        var stopped = false
        while (s < road.length) {
            val (x, y) = net.pointAt(road, s)
            val nx = x + r.nextDouble(-4.0, 4.0); val ny = y + r.nextDouble(-4.0, 4.0)
            val v = if (!stopped && s >= stopAt) 0.0 else speed
            out += RawPoint(t, net.lat(ny), net.lon(nx), speed = v.toFloat(), acc = 5f)
            t += 1000
            if (!stopped && s >= stopAt) {
                if (out.count { it.speed == 0f } >= 120) stopped = true
                continue
            }
            s += speed
        }
        return out to road.length
    }

    @Test
    fun savedSegment_followsTheRoad_measuresAlongIt_andCanBeUndone() {
        val (raw, roadLength) = recording()
        val seg = TripProcessor.process(raw, raw.first().t, raw.last().t)!!
        val before = StatsCalculator.compute(listOf(seg))
        assertTrue(RoadSnap.needs(seg))

        val snapped = RoadSnap.apply(seg, net)
        val fit = assertNotNullFit(snapped)
        assertFalse(RoadSnap.needs(snapped))
        assertTrue("share ${fit.share}", fit.share > 0.9f)
        val after = StatsCalculator.compute(listOf(snapped))
        // Along the road: close to the road's true length (the noisy GPS line was longer).
        assertEquals(roadLength, after.distanceM, roadLength * 0.04)
        assertTrue(after.distanceM <= before.distanceM * 1.05)
        // Every point of the new line is on the road.
        val r = snapped.data.route
        for (i in 0 until r.size) assertTrue(net.near(net.x(r.lon[i]), net.y(r.lat[i]), 2.0).isNotEmpty())
        // Times stay in order, and the stop is still where it was.
        for (i in 1 until r.size) assertTrue(r.t[i] >= r.t[i - 1])
        assertEquals(before.movingMs.toDouble(), after.movingMs.toDouble(), 1.0)

        // Undo gives back exactly what the GPS recorded.
        val gps = RoadSnap.gps(snapped)
        assertNull(gps.data.roads)
        assertTrue(gps.data.route.lat.contentEquals(seg.data.route.lat))
        assertTrue(gps.data.profile.dist.contentEquals(seg.data.profile.dist))
        // Matching again changes nothing.
        val again = RoadSnap.apply(snapped, net)
        assertTrue(again.data.route.lat.contentEquals(snapped.data.route.lat))

        dump(seg, snapped)
    }

    @Test
    fun noRoads_marksTheSegmentDone_withoutChangingIt() {
        val (raw, _) = recording()
        val seg = TripProcessor.process(raw, raw.first().t, raw.last().t)!!
        val out = RoadSnap.apply(seg, RoadNet(net.lat0, net.lon0, emptyList(), emptyList()))
        assertFalse(RoadSnap.needs(out))
        assertNull(out.data.roads!!.gpsRoute)
        assertTrue(out.data.route.lat.contentEquals(seg.data.route.lat))
        assertEquals(StatsCalculator.compute(listOf(seg)).distanceM, StatsCalculator.compute(listOf(out)).distanceM, 0.001)
    }

    private fun assertNotNullFit(s: com.canis.hejje.domain.Segment) = s.data.roads.also { assertNotNull(it) }!!

    /** Writes both lines and the roads near them for a visual check (build/screens/road-snap.json). */
    private fun dump(raw: com.canis.hejje.domain.Segment, snapped: com.canis.hejje.domain.Segment) {
        val dir = File("build/screens").apply { mkdirs() }
        fun line(r: com.canis.hejje.domain.Route) = (0 until r.size).joinToString(",", "[", "]") { "[${r.lat[it]},${r.lon[it]}]" }
        val roads = net.pieces.joinToString(",", "[", "]") { p -> p.x.indices.joinToString(",", "[", "]") { "[${net.lat(p.y[it])},${net.lon(p.x[it])}]" } }
        File(dir, "road-snap.json").writeText("""{"raw":${line(raw.data.route)},"snapped":${line(snapped.data.route)},"roads":$roads}""")
    }
}
