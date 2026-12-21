package com.canis.hejje.auto

import com.canis.hejje.domain.Geo
import com.canis.hejje.domain.roads.MatchPoint
import com.canis.hejje.domain.roads.RoadMatcher
import com.canis.hejje.domain.roads.RoadNet
import com.canis.hejje.domain.roads.TileKey

/**
 * The drive so far on the car map, along the roads: the recent part is matched again with each
 * new position, older parts are kept as matched. Where no road fits (or before the road tiles
 * are on the phone) the GPS line is drawn.
 */
internal class LiveRoadLine {
    private var net: RoadNet? = null
    /** The tiles [net] was built from. */
    var keys: Set<TileKey> = emptySet()
        private set
    private val frozen = ArrayList<Pair<Double, Double>>()
    /** How many trace points [frozen] stands for. */
    private var frozenCount = 0
    private var firstLat = Double.NaN
    private var firstLon = Double.NaN
    private var lastSize = 0

    /** The line to draw, and where the vehicle is on the road (null: off-road or not known). */
    class Line(val points: List<Pair<Double, Double>>, val onRoad: Pair<Double, Double>?)

    /** The tiles around [lat], [lon] that the matching needs. */
    fun wanted(lat: Double, lon: Double): Set<TileKey> {
        val c = TileKey.of(lat, lon)
        return (-1..1).flatMap { dx -> (-1..1).map { dy -> TileKey(c.x + dx, c.y + dy) } }.toSet()
    }

    fun setNet(n: RoadNet, from: Set<TileKey>) {
        net = n
        keys = from
    }

    fun reset() {
        frozen.clear(); frozenCount = 0; firstLat = Double.NaN; firstLon = Double.NaN; lastSize = 0
    }

    /** The line for the trace [lat], [lon] (a point every few metres) ending at the vehicle [now]. */
    fun update(lat: DoubleArray, lon: DoubleArray, now: Pair<Double, Double>?): Line {
        val n = lat.size
        // The trace was thinned out (a long drive) or restarted: match it afresh.
        if (n < lastSize || (n > 0 && (lat[0] != firstLat || lon[0] != firstLon))) reset()
        if (n > 0) { firstLat = lat[0]; firstLon = lon[0] }
        lastSize = n
        val m = net
        val raw = ArrayList<Pair<Double, Double>>(n + 1)
        for (i in 0 until n) raw += lat[i] to lon[i]
        now?.let { raw += it }
        if (m == null || raw.size < 2) return Line(raw, null)

        // Freeze all but the last [WINDOW] points once the window is long.
        if (raw.size - frozenCount > WINDOW * 2) {
            val upto = raw.size - WINDOW
            val part = match(raw.subList(frozenCount, upto), m)
            val keep = part.first.let { if (frozen.isNotEmpty() && it.isNotEmpty()) it.drop(1) else it }
            frozen += keep
            frozenCount = upto - 1 // the last frozen point starts the next window
        }
        val (tail, onRoad) = match(raw.subList(frozenCount, raw.size), m)
        val out = ArrayList<Pair<Double, Double>>(frozen.size + tail.size)
        out += frozen
        out += if (frozen.isNotEmpty() && tail.isNotEmpty()) tail.drop(1) else tail
        return Line(out, onRoad)
    }

    private fun match(pts: List<Pair<Double, Double>>, net: RoadNet): Pair<List<Pair<Double, Double>>, Pair<Double, Double>?> {
        if (pts.size < 2) return pts to null
        // The trace has no times: a steady pace stands in (the matcher only needs their order and spacing).
        var t = 0.0
        val mp = ArrayList<MatchPoint>(pts.size)
        for (i in pts.indices) {
            if (i > 0) t += Geo.distance(pts[i - 1].first, pts[i - 1].second, pts[i].first, pts[i].second) / PACE
            mp += MatchPoint(pts[i].first, pts[i].second, t, PACE.toFloat())
        }
        val r = RoadMatcher.match(mp, net)
        val line = (0 until r.size).map { r.lat[it] to r.lon[it] }
        val last = r.size - 1
        val on = if (last >= 0 && r.pieceOf.last() >= 0 && r.src[last] == pts.size - 1) r.lat[last] to r.lon[last] else null
        return line to on
    }

    private companion object {
        /** Trace points matched again with each update (about 600 m). */
        const val WINDOW = 40
        const val PACE = 10.0
    }
}
