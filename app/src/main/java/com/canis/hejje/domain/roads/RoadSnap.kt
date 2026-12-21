package com.canis.hejje.domain.roads

import com.canis.hejje.domain.Geo
import com.canis.hejje.domain.Profile
import com.canis.hejje.domain.RoadFit
import com.canis.hejje.domain.Route
import com.canis.hejje.domain.Segment
import com.canis.hejje.domain.Simplifier
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Puts a recorded segment on the roads: its line follows the roads it drove and its distance is
 * measured along them. Parts where no road fits keep the GPS line and distance. What the GPS
 * recorded is kept in [com.canis.hejje.domain.SegmentData.roads], so it can always be undone.
 */
object RoadSnap {
    /** Bump to match every trip again after the matching improved. */
    const val VER = 1
    private const val DENSE_M = 20.0
    /** A whole segment whose distance would change more than this is left as recorded (likely a bad match). */
    private val TRUSTED = 0.85..1.2

    fun needs(s: Segment): Boolean = (s.data.roads?.ver ?: 0) < VER

    /** The segment as the GPS recorded it. */
    fun gps(s: Segment): Segment {
        val fit = s.data.roads ?: return s
        val p = s.data.profile
        val profile = fit.gpsDist?.takeIf { it.size == p.size }?.let { withDist(p, it) } ?: p
        return Segment(s.start, s.end, s.data.copy(route = fit.gpsRoute ?: s.data.route, profile = profile, roads = null))
    }

    /** The tiles needed to match [s]. */
    fun tiles(s: Segment): Set<TileKey> = gps(s).data.route.let { RoadNet.tilesFor(it.lat, it.lon) }

    fun apply(segment: Segment, net: RoadNet): Segment {
        val s = gps(segment)
        val r = s.data.route
        val p = s.data.profile
        if (r.size < 2 || p.size == 0) return mark(s, 0f)

        // Points every ~20 m along the recorded line (it was simplified), with their time and speed.
        val pts = ArrayList<MatchPoint>()
        val origin = IntArray(r.size)
        for (j in 0 until r.size) {
            origin[j] = pts.size
            pts += MatchPoint(r.lat[j], r.lon[j], r.t[j].toDouble(), r.v[j])
            if (j == r.size - 1) break
            val d = Geo.distance(r.lat[j], r.lon[j], r.lat[j + 1], r.lon[j + 1])
            val dt = r.t[j + 1] - r.t[j]
            if (dt > 20 && d > 150) continue // a GPS gap: nothing to fill in
            val steps = (d / DENSE_M).toInt()
            for (k in 1..steps) {
                val f = k.toDouble() / (steps + 1)
                pts += MatchPoint(
                    r.lat[j] + f * (r.lat[j + 1] - r.lat[j]), r.lon[j] + f * (r.lon[j + 1] - r.lon[j]),
                    r.t[j] + f * dt, r.v[j] + (r.v[j + 1] - r.v[j]) * f.toFloat(),
                )
            }
        }
        val m = RoadMatcher.match(pts, net)
        if (m.size < 2) return mark(s, 0f)
        val (all, onRoad) = m.lengths()
        val share = if (all > 0) (onRoad / all).toFloat() else 0f
        if (share < 0.05f) return mark(s, share)

        // Metres along the new line up to each of its vertices, by time.
        val cum = DoubleArray(m.size)
        val cumRoad = DoubleArray(m.size)
        for (i in 1 until m.size) {
            val d = Geo.distance(m.lat[i - 1], m.lon[i - 1], m.lat[i], m.lon[i])
            cum[i] = cum[i - 1] + d
            cumRoad[i] = cumRoad[i - 1] + if (m.onRoad[i]) d else 0.0
        }
        fun at(arr: DoubleArray, t: Double): Double {
            if (t <= m.t[0]) return arr[0]
            if (t >= m.t[m.size - 1]) return arr[m.size - 1]
            var lo = 0; var hi = m.size - 1
            while (hi - lo > 1) { val mid = (lo + hi) / 2; if (m.t[mid] <= t) lo = mid else hi = mid }
            val span = m.t[hi] - m.t[lo]
            val f = if (span <= 0) 1.0 else (t - m.t[lo]) / span
            return arr[lo] + f * (arr[hi] - arr[lo])
        }

        // Each window's distance, scaled per stretch between recorded points by "along the road ÷ recorded".
        val stepS = p.stepMs / 1000.0
        val ratio = DoubleArray(p.size)
        val weight = DoubleArray(p.size)
        for (j in 0 until r.size - 1) {
            val t0 = r.t[j].toDouble(); val t1 = r.t[j + 1].toDouble()
            if (t1 <= t0) continue
            val old = recorded(p, t0, t1)
            val new = at(cum, t1) - at(cum, t0)
            val road = at(cumRoad, t1) - at(cumRoad, t0)
            val k = if (old >= 3.0 && new > 0 && road >= 0.5 * new) (new / old).coerceIn(0.7, 1.4) else 1.0
            val w0 = (t0 / stepS).toInt(); val w1 = min(p.size - 1, ((t1 - 1e-9) / stepS).toInt())
            for (w in max(0, w0)..w1) {
                val overlap = min(t1, (w + 1) * stepS) - max(t0, w * stepS)
                if (overlap <= 0) continue
                ratio[w] += k * overlap; weight[w] += overlap
            }
        }
        val dist = FloatArray(p.size) { w -> (p.dist[w] * if (weight[w] > 0) ratio[w] / weight[w] else 1.0).toFloat() }
        val oldTotal = p.dist.sum().toDouble()
        val newTotal = dist.sum().toDouble()
        if (oldTotal > 0 && newTotal / oldTotal !in TRUSTED) return mark(s, 0f)

        // The new line, thinned where it is straight.
        val xs = DoubleArray(m.size) { Geo.x(m.lon[it], m.lon[0], m.lat[0]) }
        val ys = DoubleArray(m.size) { Geo.y(m.lat[it], m.lat[0]) }
        // Recorded points stay (stops and speed changes are on them); road-shape vertices only where they bend.
        val anchors = HashSet<Int>().apply { origin.forEach { add(it) } }
        val keep = Simplifier.simplify(xs, ys, 1.5, BooleanArray(m.size) { m.src[it] in anchors })
        val route = Route(
            DoubleArray(keep.size) { Geo.round6(m.lat[keep[it]]) },
            DoubleArray(keep.size) { Geo.round6(m.lon[keep[it]]) },
            IntArray(keep.size) { m.t[keep[it]].roundToInt() },
            FloatArray(keep.size) { (m.v[keep[it]] * 10).roundToInt() / 10f },
        )
        return Segment(s.start, s.end, s.data.copy(route = route, profile = withDist(p, dist), roads = RoadFit(VER, share, r, p.dist)))
    }

    /** Matching found nothing to change: remembered so it is not tried again. */
    private fun mark(s: Segment, share: Float) = Segment(s.start, s.end, s.data.copy(roads = RoadFit(VER, share)))

    /** Metres the profile recorded between [t0] and [t1] seconds (spread evenly over each window). */
    private fun recorded(p: Profile, t0: Double, t1: Double): Double {
        val stepS = p.stepMs / 1000.0
        var sum = 0.0
        val w0 = max(0, (t0 / stepS).toInt()); val w1 = min(p.size - 1, (t1 / stepS).toInt())
        for (w in w0..w1) {
            val overlap = min(t1, (w + 1) * stepS) - max(t0, w * stepS)
            if (overlap > 0) sum += p.dist[w] * overlap / stepS
        }
        return sum
    }

    private fun withDist(p: Profile, dist: FloatArray) = Profile(p.stepMs, dist, p.moving, p.vmax, p.alt, p.a2, p.sensorMs, p.sacc, p.lat)
}
