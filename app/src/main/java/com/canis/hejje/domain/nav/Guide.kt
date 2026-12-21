package com.canis.hejje.domain.nav

import com.canis.hejje.domain.Geo
import com.canis.hejje.domain.Segment
import com.canis.hejje.domain.Simplifier
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** A turn along an old trip. */
enum class Turn { SLIGHT_LEFT, LEFT, SHARP_LEFT, SLIGHT_RIGHT, RIGHT, SHARP_RIGHT, U_TURN_LEFT, U_TURN_RIGHT, ARRIVE }

/** A turn [s] metres along the route, onto [road] when the map names it. */
class Maneuver(val s: Double, val turn: Turn, val road: String?, val lat: Double, val lon: Double)

/**
 * An old trip as a route to follow: its line, metres along it, and the time it took to each point
 * (stops left out, so a coffee break then does not make the estimate later).
 */
class GuideRoute(val lat: DoubleArray, val lon: DoubleArray, private val tSec: DoubleArray) {
    val size: Int get() = lat.size
    private val lat0 = lat.average()
    private val kx = 111_320.0 * cos(Math.toRadians(lat0))
    private val ky = 110_540.0
    private val lon0 = lon.average()
    val x = DoubleArray(size) { (lon[it] - lon0) * kx }
    val y = DoubleArray(size) { (lat[it] - lat0) * ky }
    val s = DoubleArray(size).also { s -> for (i in 1 until size) s[i] = s[i - 1] + hyp(x[i] - x[i - 1], y[i] - y[i - 1]) }
    /** Moving time to each point, seconds. */
    val t = DoubleArray(size).also { t ->
        for (i in 1 until size) {
            val d = s[i] - s[i - 1]
            val dt = (tSec[i] - tSec[i - 1]).coerceAtLeast(0.0)
            t[i] = t[i - 1] + min(dt, d / 2.0 + 5.0) // standing still counts little
        }
    }
    val length: Double get() = if (size == 0) 0.0 else s[size - 1]

    fun toX(lon: Double) = (lon - lon0) * kx
    fun toY(lat: Double) = (lat - lat0) * ky

    /** Index of the segment containing [along]. */
    fun segAt(along: Double): Int {
        var i = s.binarySearch(along).let { if (it >= 0) it else -it - 2 }
        i = i.coerceIn(0, max(0, size - 2))
        return i
    }

    fun pointAt(along: Double): DoubleArray {
        if (size == 1) return doubleArrayOf(x[0], y[0])
        val i = segAt(along)
        val span = s[i + 1] - s[i]
        val f = if (span <= 0) 0.0 else ((along - s[i]) / span).coerceIn(0.0, 1.0)
        return doubleArrayOf(x[i] + f * (x[i + 1] - x[i]), y[i] + f * (y[i + 1] - y[i]))
    }

    fun latLonAt(along: Double): Pair<Double, Double> {
        val p = pointAt(along)
        return (lat0 + p[1] / ky) to (lon0 + p[0] / kx)
    }

    fun timeAt(along: Double): Double {
        if (size < 2) return 0.0
        val i = segAt(along)
        val span = s[i + 1] - s[i]
        val f = if (span <= 0) 0.0 else ((along - s[i]) / span).coerceIn(0.0, 1.0)
        return t[i] + f * (t[i + 1] - t[i])
    }

    /** Direction of travel from [a] to [b] metres along, degrees clockwise from north. */
    fun bearing(a: Double, b: Double): Double {
        val p = pointAt(a.coerceIn(0.0, length)); val q = pointAt(b.coerceIn(0.0, length))
        return (Math.toDegrees(atan2(q[0] - p[0], q[1] - p[1])) + 360) % 360
    }

    fun reversed(): GuideRoute {
        val n = size
        val total = if (n == 0) 0.0 else tSec[n - 1]
        return GuideRoute(DoubleArray(n) { lat[n - 1 - it] }, DoubleArray(n) { lon[n - 1 - it] }, DoubleArray(n) { total - tSec[n - 1 - it] })
    }

    companion object {
        /** An old trip's segments as one route (the gaps between segments are joined straight). */
        fun of(segments: List<Segment>, reversed: Boolean = false): GuideRoute? {
            val lat = ArrayList<Double>(); val lon = ArrayList<Double>(); val t = ArrayList<Double>()
            val start = segments.firstOrNull()?.start ?: return null
            for (seg in segments) {
                val r = seg.data.route
                val off = (seg.start - start) / 1000.0
                for (i in 0 until r.size) {
                    if (lat.isNotEmpty() && lat.last() == r.lat[i] && lon.last() == r.lon[i]) continue
                    lat += r.lat[i]; lon += r.lon[i]; t += off + r.t[i]
                }
            }
            if (lat.size < 2) return null
            val g = GuideRoute(lat.toDoubleArray(), lon.toDoubleArray(), t.toDoubleArray())
            return if (reversed) g.reversed() else g
        }
    }
}

/** Finds the turns along a route from the shape of the line, and the roads they lead onto. */
object Maneuvers {
    private const val STEP = 5.0
    /** Smaller changes of direction are the road bending, not a turn. */
    private const val MIN_TURN = 30.0
    /** A bend spread over more than this is the road's own curve. */
    private const val MAX_TURN_LENGTH = 120.0

    fun find(r: GuideRoute, nameAt: (lat: Double, lon: Double) -> String? = { _, _ -> null }): List<Maneuver> {
        val out = ArrayList<Maneuver>()
        if (r.length < 60) return listOf(arrive(r))
        val n = (r.length / STEP).toInt()
        val angle = DoubleArray(n + 1) { k ->
            val sk = k * STEP
            if (sk < 30 || sk > r.length - 30) 0.0 else diff(r.bearing(sk - 30, sk - 8), r.bearing(sk + 8, sk + 30))
        }
        var k = 0
        while (k <= n) {
            if (abs(angle[k]) < MIN_TURN) { k++; continue }
            val sign = if (angle[k] > 0) 1 else -1
            var e = k
            while (e + 1 <= n && abs(angle[e + 1]) >= MIN_TURN && (angle[e + 1] > 0) == (sign > 0)) e++
            val s0 = k * STEP; val s1 = e * STEP
            k = e + 1
            val total = diff(r.bearing(s0 - 40, s0 - 10), r.bearing(s1 + 10, s1 + 40))
            if (abs(total) < MIN_TURN) continue
            // The sharpest point of the bend is where the turn is.
            var at = s0
            var best = 0.0
            for (q in (s0 / STEP).toInt()..(s1 / STEP).toInt()) if (abs(angle[q]) > best) { best = abs(angle[q]); at = q * STEP }
            val (bLat, bLon) = r.latLonAt((at - 40).coerceAtLeast(0.0))
            val (aLat, aLon) = r.latLonAt((at + 40).coerceAtMost(r.length))
            val before = nameAt(bLat, bLon)
            val after = nameAt(aLat, aLon)
            val curve = s1 - s0 > MAX_TURN_LENGTH
            val sameRoad = before != null && before == after
            if ((sameRoad && abs(total) < 75) || (curve && (before == null || sameRoad))) continue
            val (lat, lon) = r.latLonAt(at)
            val m = Maneuver(at, classify(total), after, lat, lon)
            if (out.isNotEmpty() && at - out.last().s < 25) out[out.size - 1] = m else out += m
        }
        out += arrive(r)
        return out
    }

    private fun arrive(r: GuideRoute): Maneuver {
        val (lat, lon) = r.latLonAt(r.length)
        return Maneuver(r.length, Turn.ARRIVE, null, lat, lon)
    }

    /** Turn from [a] to [b] in degrees: positive right, negative left. */
    fun diff(a: Double, b: Double): Double = ((b - a) % 360 + 540) % 360 - 180

    fun classify(angle: Double): Turn {
        val a = abs(angle)
        val right = angle > 0
        return when {
            a >= 150 -> if (right) Turn.U_TURN_RIGHT else Turn.U_TURN_LEFT
            a >= 130 -> if (right) Turn.SHARP_RIGHT else Turn.SHARP_LEFT
            a >= 50 -> if (right) Turn.RIGHT else Turn.LEFT
            else -> if (right) Turn.SLIGHT_RIGHT else Turn.SLIGHT_LEFT
        }
    }
}

/** Where the vehicle is on the route being followed. */
class Progress(
    val along: Double,
    /** Metres from the route. */
    val away: Double,
    val offRoute: Boolean,
    val next: Maneuver?,
    val toNext: Double,
    val remaining: Double,
    /** Seconds left, as long as the old trip took for the rest (stops left out). */
    val timeLeft: Double,
    /** Off the route: which way (degrees) and how far to its nearest point ahead. */
    val rejoinBearing: Double,
    val rejoinM: Double,
    val arrived: Boolean,
)

/**
 * Follows the vehicle along an old trip: how far along it is, the next turn, and whether it left
 * the route (more than [OFF_M] metres away twice in a row; back on within [BACK_M]).
 */
class Guide(val route: GuideRoute, val maneuvers: List<Maneuver>) {
    private var along = 0.0
    private var offCount = 0
    private var off = false
    private var started = false

    fun update(lat: Double, lon: Double): Progress {
        val px = route.toX(lon); val py = route.toY(lat)
        // Nearest point of the route, looking near where the vehicle last was first (so a route
        // that passes the same place twice is followed in order).
        var best = nearest(px, py, along - 300, along + 2000)
        if (!started || best.second > OFF_M) {
            val all = nearest(px, py, 0.0, route.length)
            if (!started || all.second < best.second - 30) best = all
        }
        started = true
        val (s, d) = best
        if (d > OFF_M) offCount++ else offCount = 0
        if (!off && offCount >= 2) off = true
        if (off && d < BACK_M) off = false
        if (!off && d <= OFF_M) along = s
        val next = maneuvers.firstOrNull { it.s > along + 3 } ?: maneuvers.lastOrNull()
        val remaining = (route.length - along).coerceAtLeast(0.0)
        // To rejoin: the nearest point a little ahead of where the vehicle left the route.
        val target = route.pointAt(if (off) min(route.length, max(along, s)) else along)
        val bearing = (Math.toDegrees(atan2(target[0] - px, target[1] - py)) + 360) % 360
        return Progress(
            along = along, away = d, offRoute = off, next = next,
            toNext = ((next?.s ?: route.length) - along).coerceAtLeast(0.0),
            remaining = remaining,
            timeLeft = (route.timeAt(route.length) - route.timeAt(along)).coerceAtLeast(0.0),
            rejoinBearing = bearing, rejoinM = hyp(target[0] - px, target[1] - py),
            arrived = !off && remaining < ARRIVE_M,
        )
    }

    private fun nearest(px: Double, py: Double, from: Double, to: Double): Pair<Double, Double> {
        var bestS = along
        var bestD = Double.MAX_VALUE
        val i0 = route.segAt(from.coerceAtLeast(0.0)); val i1 = route.segAt(to.coerceAtMost(route.length))
        for (i in i0..i1) {
            if (i + 1 >= route.size) break
            val ax = route.x[i]; val ay = route.y[i]; val bx = route.x[i + 1]; val by = route.y[i + 1]
            val d = Simplifier.segmentDistance(px, py, ax, ay, bx, by)
            if (d < bestD) {
                val dx = bx - ax; val dy = by - ay
                val l2 = dx * dx + dy * dy
                val f = if (l2 <= 0) 0.0 else (((px - ax) * dx + (py - ay) * dy) / l2).coerceIn(0.0, 1.0)
                bestD = d; bestS = route.s[i] + f * (route.s[i + 1] - route.s[i])
            }
        }
        return bestS to bestD
    }

    companion object {
        const val OFF_M = 50.0
        const val BACK_M = 30.0
        const val ARRIVE_M = 40.0
    }
}

private fun hyp(a: Double, b: Double) = sqrt(a * a + b * b)
