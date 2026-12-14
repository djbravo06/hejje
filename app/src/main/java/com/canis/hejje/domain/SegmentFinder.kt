package com.canis.hejje.domain

import java.util.BitSet
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max

/** A stretch of road driven again and again in the same direction, found in the stored routes. */
class FoundSegment(val aLat: Double, val aLon: Double, val bLat: Double, val bLon: Double, val summary: StretchSummary)

/**
 * Finds the stretches of road you drive most, all on the phone. Every route is walked in 50 m
 * steps; each step is a 100 m map cell plus one of eight directions, and remembers which trips
 * passed it. Following one trip, a stretch goes on while at least [MIN_DRIVES] trips (and most of
 * those it started with) go the same way, and ends where they part. Each stretch is then checked
 * with [Stretches.find], so its drives and times are exactly those the segment page shows.
 */
object SegmentFinder {
    const val MIN_DRIVES = 3
    const val MIN_LENGTH_M = 1_000.0
    const val MAX_SHOWN = 6
    private const val STEP_M = 50.0
    private const val CELL_M = 100.0
    /** A stretch ends where fewer than this share of the drives it started with still follow it. */
    private const val KEEP = 0.75
    /** Two stretches whose ends are this close are the same one. */
    private const val SAME_END_M = 300.0
    /** A drive is on the road at a point when its route passes this close (under [Stretches.MATCH_M]). */
    private const val NEAR_M = 30.0
    /** A stretch lying on a longer one (within this) with no more drives adds nothing. */
    private const val ON_ROUTE_M = 60.0
    private const val MAX_CHECKED = 24
    private const val M_PER_DEG = 111_320.0
    private const val OFFSET = 1 shl 22

    private class Walk(
        val track: Int, val lat: DoubleArray, val lon: DoubleArray, val cx: IntArray, val cy: IntArray,
        val dir: IntArray, val key: LongArray, val along: DoubleArray,
    )

    private class Candidate(val aLat: Double, val aLon: Double, val bLat: Double, val bLon: Double, val drives: Int, val lengthM: Double)

    /** The most driven stretches, best first, leaving out those near a [skip] segment (aLat, aLon, bLat, bLon). */
    fun find(tracks: List<TripTrack>, skip: List<DoubleArray> = emptyList(), limit: Int = MAX_SHOWN): List<FoundSegment> {
        if (tracks.size < MIN_DRIVES) return emptyList()
        val ref = tracks.firstNotNullOfOrNull { t -> t.segments.firstOrNull { it.data.route.size > 0 }?.data?.route?.lat?.get(0) } ?: return emptyList()
        val kx = cos(Math.toRadians(ref)) * M_PER_DEG / CELL_M
        val ky = M_PER_DEG / CELL_M
        val walks = ArrayList<Walk>()
        tracks.forEachIndexed { ti, t -> t.segments.forEach { s -> walk(ti, s.data.route, kx, ky)?.let(walks::add) } }

        val seen = HashMap<Long, BitSet>()
        for (w in walks) for (k in w.key) seen.getOrPut(k) { BitSet() }.set(w.track)
        // Every step by cell (any direction), to measure how far other drives really are.
        val steps = HashMap<Long, MutableList<Long>>()
        walks.forEachIndexed { wi, w -> for (i in w.key.indices) steps.getOrPut(key(w.cx[i], w.cy[i], 0)) { ArrayList() } += (wi.toLong() shl 32) or i.toLong() }
        // How many drives of [group] pass within NEAR_M of this step.
        fun near(w: Walk, i: Int, group: BitSet): Int {
            val hit = BitSet()
            for (dx in -1..1) for (dy in -1..1) steps[key(w.cx[i] + dx, w.cy[i] + dy, 0)]?.forEach { code ->
                val o = walks[(code ushr 32).toInt()]
                val j = code.toInt()
                if (group.get(o.track) && !hit.get(o.track) && Geo.distance(w.lat[i], w.lon[i], o.lat[j], o.lon[j]) <= NEAR_M) hit.set(o.track)
            }
            return hit.cardinality()
        }
        // Trips that passed this cell or one next to it, in this direction or one next to it.
        fun around(w: Walk, i: Int): BitSet {
            val out = BitSet()
            for (dx in -1..1) for (dy in -1..1) for (ds in -1..1) {
                seen[key(w.cx[i] + dx, w.cy[i] + dy, (w.dir[i] + ds + 8) % 8)]?.let(out::or)
            }
            return out
        }

        val candidates = ArrayList<Candidate>()
        // Cells are coarse: move the ends in to where the drives are really on the same road.
        fun close(w: Walk, start: Int, end: Int, group: BitSet) {
            if (group.cardinality() < MIN_DRIVES || w.along[end] - w.along[start] < MIN_LENGTH_M) return
            var from = start
            while (from < end && near(w, from, group) < MIN_DRIVES) from++
            val need = max(MIN_DRIVES, ceil(KEEP * near(w, from, group)).toInt())
            var to = end
            while (to > from && near(w, to, group) < need) to--
            val length = w.along[to] - w.along[from]
            if (length >= MIN_LENGTH_M) candidates += Candidate(w.lat[from], w.lon[from], w.lat[to], w.lon[to], near(w, to, group), length)
        }
        for (w in walks) {
            var from = 0
            var together = around(w, 0)
            var started = together.cardinality()
            for (i in 1 until w.key.size) {
                if (w.key[i] == w.key[i - 1]) continue
                val next = around(w, i).apply { and(together) }
                if (next.cardinality() < max(MIN_DRIVES, ceil(KEEP * started).toInt())) {
                    close(w, from, i - 1, together)
                    from = i
                    together = around(w, i)
                    started = together.cardinality()
                } else {
                    together = next
                }
            }
            close(w, from, w.key.size - 1, together)
        }

        // The same stretch is found once per trip on it: keep one, then check the best few.
        candidates.sortByDescending { it.drives * it.lengthM }
        val picked = ArrayList<Candidate>()
        for (c in candidates) {
            if (picked.size >= MAX_CHECKED) break
            if (picked.any { sameEnds(it.aLat, it.aLon, it.bLat, it.bLon, c) }) continue
            if (skip.any { sameEnds(it[0], it[1], it[2], it[3], c) }) continue
            picked += c
        }
        val found = picked.mapNotNull { c ->
            val passes = Stretches.find(c.aLat, c.aLon, c.bLat, c.bLon, tracks)
            if (passes.distinctBy { it.tripId }.size < MIN_DRIVES) return@mapNotNull null
            val summary = Stretches.summarize(passes) ?: return@mapNotNull null
            if (summary.distanceM < MIN_LENGTH_M) null else FoundSegment(c.aLat, c.aLon, c.bLat, c.bLon, summary)
        }.sortedByDescending { it.summary.passes.size * it.summary.distanceM }

        val kept = ArrayList<FoundSegment>()
        for (s in found) {
            val covered = kept.any { k ->
                k.summary.passes.size >= s.summary.passes.size && onRoute(k, s.aLat, s.aLon) && onRoute(k, s.bLat, s.bLon)
            }
            if (covered) continue
            kept += s
            if (kept.size >= limit) break
        }
        return kept
    }

    /** One recording's route in [STEP_M] steps, each with its cell and direction. */
    private fun walk(track: Int, r: Route, kx: Double, ky: Double): Walk? {
        if (r.size < 2) return null
        val lat = ArrayList<Double>()
        val lon = ArrayList<Double>()
        for (i in 0 until r.size - 1) {
            val d = Geo.distance(r.lat[i], r.lon[i], r.lat[i + 1], r.lon[i + 1])
            if (d <= 0.0) continue
            val n = max(1, ceil(d / STEP_M).toInt())
            for (k in 0 until n) {
                val u = k.toDouble() / n
                lat += r.lat[i] + (r.lat[i + 1] - r.lat[i]) * u
                lon += r.lon[i] + (r.lon[i + 1] - r.lon[i]) * u
            }
        }
        lat += r.lat[r.size - 1]
        lon += r.lon[r.size - 1]
        val n = lat.size
        if (n < 2) return null
        val cx = IntArray(n)
        val cy = IntArray(n)
        val dir = IntArray(n)
        val key = LongArray(n)
        val along = DoubleArray(n)
        for (i in 0 until n) {
            cx[i] = floor(lon[i] * kx).toInt()
            cy[i] = floor(lat[i] * ky).toInt()
            val j = if (i < n - 1) i + 1 else i
            val h = if (i < n - 1) i else i - 1
            // Compass direction of travel (0 = north), in eight sectors.
            val bearing = Math.toDegrees(atan2((lon[j] - lon[h]) * kx, (lat[j] - lat[h]) * ky))
            dir[i] = floor(((bearing + 360.0 + 22.5) % 360.0) / 45.0).toInt() % 8
            key[i] = key(cx[i], cy[i], dir[i])
            if (i > 0) along[i] = along[i - 1] + Geo.distance(lat[i - 1], lon[i - 1], lat[i], lon[i])
        }
        return Walk(track, lat.toDoubleArray(), lon.toDoubleArray(), cx, cy, dir, key, along)
    }

    private fun key(cx: Int, cy: Int, dir: Int): Long =
        ((cx + OFFSET).toLong() shl 26) or ((cy + OFFSET).toLong() shl 3) or dir.toLong()

    private fun sameEnds(aLat: Double, aLon: Double, bLat: Double, bLon: Double, c: Candidate) =
        Geo.distance(aLat, aLon, c.aLat, c.aLon) <= SAME_END_M && Geo.distance(bLat, bLon, c.bLat, c.bLon) <= SAME_END_M

    /** True when the point lies on [s]'s fastest drive. */
    private fun onRoute(s: FoundSegment, lat: Double, lon: Double): Boolean {
        val p = s.summary.fastest
        if (p.lat.isEmpty()) return false
        if (p.lat.size == 1) return Geo.distance(lat, lon, p.lat[0], p.lon[0]) <= ON_ROUTE_M
        val k = cos(Math.toRadians(lat)) * M_PER_DEG
        for (i in 0 until p.lat.size - 1) {
            val ax = (p.lon[i] - lon) * k
            val ay = (p.lat[i] - lat) * M_PER_DEG
            val bx = (p.lon[i + 1] - lon) * k
            val by = (p.lat[i + 1] - lat) * M_PER_DEG
            val dx = bx - ax
            val dy = by - ay
            val len = dx * dx + dy * dy
            val u = if (len == 0.0) 0.0 else (-(ax * dx + ay * dy) / len).coerceIn(0.0, 1.0)
            if (hypot(ax + u * dx, ay + u * dy) <= ON_ROUTE_M) return true
        }
        return false
    }
}
