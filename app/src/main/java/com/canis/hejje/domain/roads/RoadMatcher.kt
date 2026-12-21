package com.canis.hejje.domain.roads

import com.canis.hejje.domain.Geo
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.min
import kotlin.math.sqrt

/** One position to match: [t] seconds, [v] m/s. */
class MatchPoint(val lat: Double, val lon: Double, val t: Double, val v: Float)

/**
 * The drive drawn along the roads. Per vertex: position, time, speed, and whether the line that
 * ends at it runs on a road ([onRoad]); off-road parts keep the GPS positions.
 */
class Matched(
    val lat: DoubleArray,
    val lon: DoubleArray,
    val t: DoubleArray,
    val v: FloatArray,
    val onRoad: BooleanArray,
    /** For each input point, the matched road piece, or -1 when off-road. */
    val pieceOf: IntArray,
    /** For each vertex, the input point it stands for, or -1 for a vertex of the road's own shape. */
    val src: IntArray,
) {
    val size: Int get() = lat.size

    /** Metres of line, all of it and the part on roads. */
    fun lengths(): Pair<Double, Double> {
        var all = 0.0
        var road = 0.0
        for (i in 1 until size) {
            val d = Geo.distance(lat[i - 1], lon[i - 1], lat[i], lon[i])
            all += d
            if (onRoad[i]) road += d
        }
        return all to road
    }
}

/**
 * Map matching: finds the most likely sequence of roads for a drive (a hidden Markov model,
 * solved with Viterbi). Each point may sit on one of the nearby roads or "off-road"; a road is
 * likely when it is close, runs the same way as the drive and the distance along it between
 * points agrees with the distance driven. When no road fits for a while (a car park, a campus,
 * a track not on the map), the drive keeps its real GPS path.
 */
object RoadMatcher {
    /** GPS spread around the road's centre line, metres. */
    private const val SIGMA = 7.0
    /** How far a road may be and still be matched, metres. */
    const val RADIUS = 25.0
    /** Tolerance for "distance along the road vs distance driven", metres. */
    private const val BETA = 6.0
    private const val SWITCH = 1.5
    private const val OFF_SWITCH = 2.5
    private const val MAX_CANDIDATES = 6
    /** A road part shorter than this between off-road parts is noise. */
    private const val MIN_ROAD_RUN = 30.0
    /** Off-road parts shorter than this between roads are wobble: drawn straight from road to road. */
    const val MIN_OFF_RUN = 50.0
    private const val GAP_S = 20.0
    private const val BACKSTEP = 12.0
    private const val GAP_M = 150.0

    private val OFF_COST = 0.5 * (RADIUS / SIGMA) * (RADIUS / SIGMA)

    fun match(points: List<MatchPoint>, net: RoadNet): Matched {
        val n = points.size
        val px = DoubleArray(n) { net.x(points[it].lon) }
        val py = DoubleArray(n) { net.y(points[it].lat) }
        val heading = DoubleArray(n) { Double.NaN }
        for (i in 0 until n) {
            if (points[i].v < 2.5f) continue
            val a = maxOf(0, i - 1); val b = min(n - 1, i + 1)
            val dx = px[b] - px[a]; val dy = py[b] - py[a]
            if (dx * dx + dy * dy >= 25.0) heading[i] = (Math.toDegrees(atan2(dx, dy)) + 360) % 360
        }
        val gc = DoubleArray(n) { if (it == 0) 0.0 else hyp(px[it] - px[it - 1], py[it] - py[it - 1]) }
        val state = arrayOfNulls<RoadNet.Hit>(n)
        // Independent chunks at GPS gaps (a tunnel): nothing is known about the road between.
        var start = 0
        for (i in 1..n) {
            val gap = i == n || (points[i].t - points[i - 1].t > GAP_S && gc[i] > GAP_M) || gc[i] > 4 * GAP_M
            if (!gap) continue
            viterbi(start, i, px, py, heading, gc, net, state)
            start = i
        }
        val keep = clean(state, gc, points)
        return build(points, px, py, gc, state, keep, net)
    }

    private fun viterbi(from: Int, to: Int, px: DoubleArray, py: DoubleArray, heading: DoubleArray, gc: DoubleArray, net: RoadNet, out: Array<RoadNet.Hit?>) {
        val m = to - from
        if (m <= 0) return
        val cands = Array(m) { k -> net.near(px[from + k], py[from + k], RADIUS).take(MAX_CANDIDATES) }
        // State s of step k: 0..cands[k].size-1 a road, cands[k].size: off-road.
        val cost = Array(m) { DoubleArray(cands[it].size + 1) }
        val back = Array(m) { IntArray(cands[it].size + 1) }
        for (k in 0 until m) {
            val i = from + k
            val c = cands[k]
            for (s in 0..c.size) {
                val emit = if (s == c.size) OFF_COST else emission(c[s], heading[i])
                if (k == 0) { cost[k][s] = emit; continue }
                val prev = cands[k - 1]
                var best = Double.MAX_VALUE
                var arg = 0
                for (q in 0..prev.size) {
                    val tr = when {
                        q == prev.size && s == c.size -> 0.0
                        q == prev.size || s == c.size -> OFF_SWITCH
                        else -> transition(prev[q], c[s], gc[i])
                    }
                    val v = cost[k - 1][q] + tr
                    if (v < best) { best = v; arg = q }
                }
                cost[k][s] = best + emit
                back[k][s] = arg
            }
        }
        var s = cost[m - 1].indices.minByOrNull { cost[m - 1][it] } ?: return
        for (k in m - 1 downTo 0) {
            out[from + k] = cands[k].getOrNull(s)
            if (k > 0) s = back[k][s]
        }
    }

    private fun emission(h: RoadNet.Hit, heading: Double): Double {
        var c = 0.5 * (h.d / SIGMA) * (h.d / SIGMA)
        if (!heading.isNaN()) {
            val diff = abs(((heading - h.bearing) % 360 + 540) % 360 - 180) // 0..180, 0 = along the line
            val ow = h.piece.oneway
            val d = when (ow) {
                0 -> min(diff, 180 - diff)
                1 -> diff
                else -> 180 - diff
            }
            c += min(6.0, 0.5 * (d / 30.0) * (d / 30.0))
            if (ow != 0 && d > 110) c += 4.0 // against a one-way road: most likely the other carriageway
        }
        return c
    }

    private fun transition(a: RoadNet.Hit, b: RoadNet.Hit, driven: Double): Double {
        if (a.piece.id == b.piece.id) {
            val ds = b.along - a.along
            var c = abs(abs(ds) - driven) / BETA
            val ow = a.piece.oneway
            if (ow != 0 && ds * ow < -3) c += 6.0
            return c
        }
        val straight = hyp(b.px - a.px, b.py - a.py)
        return abs(straight - driven) / BETA + if (a.piece.kind == b.piece.kind) 0.0 else SWITCH
    }

    /** 0: off-road (keep GPS), 1: on a road, 2: wobble between roads (drop, draw straight). */
    private fun clean(state: Array<RoadNet.Hit?>, gc: DoubleArray, points: List<MatchPoint>): IntArray {
        val n = state.size
        val keep = IntArray(n) { if (state[it] != null) 1 else 0 }
        fun runs(value: Int): List<IntRange> {
            val out = ArrayList<IntRange>()
            var i = 0
            while (i < n) {
                if (keep[i] != value) { i++; continue }
                var j = i
                while (j + 1 < n && keep[j + 1] == value) j++
                out += i..j
                i = j + 1
            }
            return out
        }
        fun length(r: IntRange): Double {
            var d = 0.0
            for (k in r.first + 1..r.last) d += gc[k]
            return d
        }
        // Short bits of road between off-road parts: noise.
        for (r in runs(1)) {
            val inside = r.first > 0 && r.last < n - 1
            if (inside && length(r) < MIN_ROAD_RUN) for (k in r) keep[k] = 0
        }
        // Short off-road parts between roads: wobble.
        for (r in runs(0)) {
            if (r.first == 0 || r.last == n - 1) continue
            val span = Geo.distance(points[r.first - 1].lat, points[r.first - 1].lon, points[r.last + 1].lat, points[r.last + 1].lon)
            val along = length(r.first - 1..r.last + 1)
            if (span < MIN_OFF_RUN && along < MIN_OFF_RUN * 1.5) for (k in r) keep[k] = 2
        }
        for (k in 0 until n) if (keep[k] != 1) state[k] = null
        return keep
    }

    private fun build(points: List<MatchPoint>, px: DoubleArray, py: DoubleArray, gc: DoubleArray, state: Array<RoadNet.Hit?>, keep: IntArray, net: RoadNet): Matched {
        val lat = ArrayList<Double>(); val lon = ArrayList<Double>(); val t = ArrayList<Double>()
        val v = ArrayList<Float>(); val road = ArrayList<Boolean>(); val src = ArrayList<Int>()
        fun add(x: Double, y: Double, time: Double, speed: Float, onRoad: Boolean, from: Int = -1) {
            lat += net.lat(y); lon += net.lon(x); t += time; v += speed; road += onRoad; src += from
        }
        var prev = -1 // last input point drawn
        var dir = 0 // which way along the current road the drive goes
        for (i in points.indices) {
            if (keep[i] == 2) continue
            var h = state[i]
            // A few metres backwards along the same road is GPS jitter at a stop, not a U-turn.
            val last = if (prev >= 0) state[prev] else null
            if (h != null && last != null && last.piece.id == h.piece.id) {
                val ds = h.along - last.along
                if (dir != 0 && ds * dir < 0 && abs(ds) < BACKSTEP) {
                    h = RoadNet.Hit(last.piece, last.seg, last.along, last.px, last.py, last.d, last.bearing)
                    state[i] = h
                } else if (abs(ds) >= 1.0) dir = if (ds > 0) 1 else -1
            } else dir = 0
            val p = points[i]
            if (prev < 0) {
                if (h != null) add(h.px, h.py, p.t, p.v, false, i) else add(px[i], py[i], p.t, p.v, false, i)
                prev = i
                continue
            }
            val a = state[prev]
            val bridged = (prev until i).drop(1).any { keep[it] == 2 }
            val gap = (prev + 1..i).any { gc[it] > 4 * GAP_M } || (p.t - points[prev].t > GAP_S && gc[i] > GAP_M)
            val onRoad = h != null && a != null && !gap
            if (h != null && a != null && a.piece.id == h.piece.id && !bridged && !gap) {
                // Follow the road's own shape between the two points.
                val piece = h.piece
                val (s0, s1) = a.along to h.along
                val up = s1 >= s0
                val idx = if (up) (a.seg + 1..h.seg) else (a.seg downTo h.seg + 1)
                val span = abs(s1 - s0)
                for (k in idx) {
                    val s = piece.s[k]
                    if (if (up) s <= s0 || s >= s1 else s >= s0 || s <= s1) continue
                    val f = if (span <= 0) 0.0 else abs(s - s0) / span
                    add(piece.x[k], piece.y[k], points[prev].t + f * (p.t - points[prev].t), points[prev].v + (p.v - points[prev].v) * f.toFloat(), true)
                }
            }
            if (h != null) add(h.px, h.py, p.t, p.v, onRoad || (bridged && a != null), i) else add(px[i], py[i], p.t, p.v, false, i)
            prev = i
        }
        val pieceOf = IntArray(points.size) { state[it]?.piece?.id ?: -1 }
        return Matched(lat.toDoubleArray(), lon.toDoubleArray(), t.toDoubleArray(), v.toFloatArray(), road.toBooleanArray(), pieceOf, src.toIntArray())
    }

    private fun hyp(a: Double, b: Double) = sqrt(a * a + b * b)
}
