package com.canis.hejje.domain.roads

import com.canis.hejje.domain.Geo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

class RoadMatcherTest {
    private val lat0 = 12.92
    private val lon0 = 77.62

    private fun piece(id: Int, xs: DoubleArray, ys: DoubleArray, kind: String = "primary", oneway: Int = 0) =
        RoadNet.Piece(id, "$kind|$oneway", kind, oneway, false, xs, ys)

    private fun net(vararg p: RoadNet.Piece) = RoadNet(lat0, lon0, p.toList(), emptyList())

    /** A drive through metre points (x, y), one fix per second at [speed] m/s, with GPS noise. */
    private fun drive(net: RoadNet, path: List<Pair<Double, Double>>, speed: Double = 12.0, noise: Double = 4.0, offset: Double = 0.0, seed: Int = 1): List<MatchPoint> {
        val r = Random(seed)
        val out = ArrayList<MatchPoint>()
        var t = 0.0
        for (k in 0 until path.size - 1) {
            val (ax, ay) = path[k]; val (bx, by) = path[k + 1]
            val len = Math.hypot(bx - ax, by - ay)
            val nx = -(by - ay) / len; val ny = (bx - ax) / len
            var s = 0.0
            while (s < len) {
                val f = s / len
                val x = ax + f * (bx - ax) + nx * offset + r.nextDouble(-noise, noise)
                val y = ay + f * (by - ay) + ny * offset + r.nextDouble(-noise, noise)
                out += MatchPoint(net.lat(y), net.lon(x), t, speed.toFloat())
                s += speed; t += 1.0
            }
        }
        return out
    }

    private fun distToPiece(net: RoadNet, p: RoadNet.Piece, lat: Double, lon: Double): Double =
        net.near(net.x(lon), net.y(lat), 1000.0).firstOrNull { it.piece.id == p.id }?.d ?: Double.MAX_VALUE

    @Test
    fun straightRoad_snapsOntoIt_andKeepsTheDistance() {
        val road = piece(0, doubleArrayOf(0.0, 2000.0), doubleArrayOf(0.0, 0.0))
        val net = net(road)
        val pts = drive(net, listOf(0.0 to 0.0, 1990.0 to 0.0), noise = 5.0, offset = 4.0)
        val m = RoadMatcher.match(pts, net)
        for (i in 0 until m.size) assertTrue(distToPiece(net, road, m.lat[i], m.lon[i]) < 0.5)
        val (all, onRoad) = m.lengths()
        assertTrue("share ${onRoad / all}", onRoad / all > 0.98)
        assertEquals(1990.0, all, 20.0) // a noisy GPS line would be longer; along the road it is right
    }

    @Test
    fun bend_followsTheRoadsShape() {
        // A quarter circle of radius 150 m, drawn with a vertex every 5 degrees.
        val n = 19
        val xs = DoubleArray(n) { 150 * sin(Math.toRadians(it * 5.0)) }
        val ys = DoubleArray(n) { 150 - 150 * cos(Math.toRadians(it * 5.0)) }
        val road = piece(0, xs, ys)
        val net = net(road)
        // GPS only every ~60 m (a simplified route): the line between fixes would cut the corner.
        val pts = (0 until n step 4).map { MatchPoint(net.lat(ys[it] + 3), net.lon(xs[it] - 2), it.toDouble(), 10f) }
        val m = RoadMatcher.match(pts, net)
        assertTrue("vertices ${m.size}", m.size >= n - 2)
        for (i in 0 until m.size) assertTrue(distToPiece(net, road, m.lat[i], m.lon[i]) < 0.5)
    }

    @Test
    fun dualCarriageway_picksTheSideGoingTheRightWay() {
        // Westbound carriageway north, eastbound south, 14 m apart; the GPS drifts towards the wrong one.
        val west = piece(0, doubleArrayOf(2000.0, 0.0), doubleArrayOf(7.0, 7.0), oneway = 1)
        val east = piece(1, doubleArrayOf(0.0, 2000.0), doubleArrayOf(-7.0, -7.0), oneway = 1)
        val net = net(west, east)
        val pts = drive(net, listOf(0.0 to 2.0, 1900.0 to 2.0), noise = 3.0)
        val m = RoadMatcher.match(pts, net)
        assertTrue(m.pieceOf.count { it == east.id } > m.pieceOf.size * 0.95)
    }

    @Test
    fun offRoad_keepsTheRealPath() {
        val road = piece(0, doubleArrayOf(0.0, 3000.0), doubleArrayOf(0.0, 0.0))
        val net = net(road)
        // Along the road, then 300 m around a car park 80 m north of it, then back on the road.
        val path = listOf(0.0 to 0.0, 1000.0 to 0.0, 1000.0 to 80.0, 1300.0 to 80.0, 1300.0 to 0.0, 2500.0 to 0.0)
        val pts = drive(net, path, speed = 6.0, noise = 2.0)
        val m = RoadMatcher.match(pts, net)
        val parked = (0 until m.size).filter { Geo.distance(m.lat[it], m.lon[it], net.lat(80.0), m.lon[it]) < 10 && net.x(m.lon[it]) in 1050.0..1250.0 }
        assertTrue("car park points kept: ${parked.size}", parked.size > 30)
        assertTrue(parked.none { m.onRoad[it] })
        val (all, onRoad) = m.lengths()
        assertTrue(onRoad / all in 0.7..0.95)
    }

    @Test
    fun oneJump_isSmoothedAway() {
        val road = piece(0, doubleArrayOf(0.0, 2000.0), doubleArrayOf(0.0, 0.0))
        val net = net(road)
        val pts = drive(net, listOf(0.0 to 0.0, 1000.0 to 0.0), noise = 2.0).toMutableList()
        val k = 40
        pts[k] = MatchPoint(net.lat(32.0), pts[k].lon, pts[k].t, pts[k].v) // one fix 32 m off
        val m = RoadMatcher.match(pts, net)
        for (i in 0 until m.size) assertTrue(distToPiece(net, road, m.lat[i], m.lon[i]) < 0.5)
    }

    @Test
    fun realTile_decodesRoads_andMatchesADrive() {
        val bytes = javaClass.getResource("/roads/14-11724-7599.pbf")!!.readBytes()
        val key = TileKey(11724, 7599)
        val net = RoadNet.build(mapOf(key to bytes), TileKey.lat(key.y + 0.5), TileKey.lon(key.x + 0.5), bicycle = false)
        assertTrue("pieces ${net.pieces.size}", net.pieces.size > 500)
        // Drive along the longest main road in the tile.
        val road = net.pieces.filter { it.cls in setOf("primary", "trunk", "secondary") }.maxByOrNull { it.length }!!
        val path = road.x.indices.map { road.x[it] to road.y[it] }
        val pts = drive(net, path, speed = 10.0, noise = 4.0, seed = 3)
        val m = RoadMatcher.match(pts, net)
        val (all, onRoad) = m.lengths()
        assertTrue("on road ${onRoad / all}", onRoad / all > 0.9)
        assertEquals(road.length, all, road.length * 0.06)
        assertTrue(net.nameAt(path[path.size / 2].first, path[path.size / 2].second, road.cls) != null)
    }
}
