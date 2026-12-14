package com.canis.hejje.domain.ask

import com.canis.hejje.domain.Geo
import com.canis.hejje.domain.Stretches
import com.canis.hejje.domain.TripTrack
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sqrt

/** A place or road found on the map: its name, centre, size, and for a road its lines (lat, lon, lat, lon…). */
class MapHit(
    val name: String,
    val lat: Double,
    val lon: Double,
    val road: Boolean,
    val lines: List<DoubleArray> = emptyList(),
    /** Half the diagonal of its outline, metres: about how big the place is. */
    val sizeM: Double = 0.0,
)

/** A segment along a road: its two ends (aLat, aLon, bLat, bLon) in the direction driven most. */
class RoadSegment(val points: DoubleArray, val lengthM: Double)

/**
 * Finds the part of a road (from the map) that the drives used: the stretches of each route within
 * [NEAR_M] of the road's line, then the one of them the most drives went all the way along.
 */
object RoadMatch {
    const val NEAR_M = 25.0
    private const val STEP_M = 12.0
    private const val CELL_M = 30.0
    private const val MAX_GAP = 4
    private const val CANDIDATES = 12

    fun segment(lines: List<DoubleArray>, tracks: List<TripTrack>): RoadSegment? {
        val road = Road(lines)
        if (road.size == 0) return null
        val minRun = minOf(300.0, road.lengthM * 0.5).coerceAtLeast(60.0)
        class Run(val aLat: Double, val aLon: Double, val bLat: Double, val bLon: Double, val m: Double)
        val runs = ArrayList<Run>()
        for (track in tracks) for (seg in track.segments) {
            val r = seg.data.route
            var startLat = 0.0; var startLon = 0.0; var lastLat = 0.0; var lastLon = 0.0
            var length = 0.0; var gap = 0; var on = false; var pending = 0.0
            fun close() {
                if (on && length >= minRun) runs += Run(startLat, startLon, lastLat, lastLon, length)
                on = false; length = 0.0; gap = 0; pending = 0.0
            }
            for (e in 0 until r.size - 1) {
                val d = Geo.distance(r.lat[e], r.lon[e], r.lat[e + 1], r.lon[e + 1])
                val n = maxOf(1, (d / STEP_M).toInt())
                for (k in 0 until n) {
                    val u = k.toDouble() / n
                    val lat = r.lat[e] + u * (r.lat[e + 1] - r.lat[e])
                    val lon = r.lon[e] + u * (r.lon[e + 1] - r.lon[e])
                    val step = d / n
                    if (road.near(lat, lon)) {
                        if (!on) { on = true; startLat = lat; startLon = lon; length = 0.0 } else length += pending + step
                        pending = 0.0; gap = 0; lastLat = lat; lastLon = lon
                    } else if (on) {
                        gap++; pending += step
                        if (gap > MAX_GAP) close()
                    }
                }
            }
            close()
        }
        if (runs.isEmpty()) return null
        // The longest different runs, then the one the most drives went along all the way.
        val picked = ArrayList<Run>()
        for (run in runs.sortedByDescending { it.m }) {
            if (picked.any { Geo.distance(it.aLat, it.aLon, run.aLat, run.aLon) < 100 && Geo.distance(it.bLat, it.bLon, run.bLat, run.bLon) < 100 }) continue
            picked += run
            if (picked.size >= CANDIDATES) break
        }
        val best = picked.maxByOrNull { run -> Stretches.find(run.aLat, run.aLon, run.bLat, run.bLon, tracks).size * run.m } ?: return null
        return RoadSegment(doubleArrayOf(best.aLat, best.aLon, best.bLat, best.bLon), best.m)
    }

    /** A road's points every few metres, in a grid for quick "is this near the road" checks. */
    private class Road(lines: List<DoubleArray>) {
        private val lat = ArrayList<Double>()
        private val lon = ArrayList<Double>()
        private val grid = HashMap<Long, MutableList<Int>>()
        var lengthM = 0.0
        private val k: Double

        init {
            val first = lines.firstOrNull { it.size >= 2 }
            k = cos(Math.toRadians(first?.get(0) ?: 0.0)) * 111_320.0
            for (line in lines) {
                if (line.size < 2) continue
                if (line.size == 2) { add(line[0], line[1]); continue }
                for (p in 0 until line.size / 2 - 1) {
                    val (aLat, aLon, bLat, bLon) = listOf(line[2 * p], line[2 * p + 1], line[2 * p + 2], line[2 * p + 3])
                    val d = Geo.distance(aLat, aLon, bLat, bLon)
                    lengthM += d
                    val n = maxOf(1, (d / 8.0).toInt())
                    for (s in 0 until n) add(aLat + (bLat - aLat) * s / n, aLon + (bLon - aLon) * s / n)
                }
                add(line[line.size - 2], line[line.size - 1])
            }
        }

        val size: Int get() = lat.size

        private fun cell(x: Int, y: Int) = (x.toLong() shl 32) xor (y.toLong() and 0xffffffffL)
        private fun xOf(lo: Double) = floor(lo * k / CELL_M).toInt()
        private fun yOf(la: Double) = floor(la * 111_320.0 / CELL_M).toInt()

        private fun add(la: Double, lo: Double) {
            lat += la; lon += lo
            grid.getOrPut(cell(xOf(lo), yOf(la))) { ArrayList() } += lat.size - 1
        }

        fun near(la: Double, lo: Double): Boolean {
            val x = xOf(lo); val y = yOf(la)
            for (dx in -1..1) for (dy in -1..1) {
                val list = grid[cell(x + dx, y + dy)] ?: continue
                for (i in list) {
                    val ex = (lon[i] - lo) * k
                    val ey = (lat[i] - la) * 111_320.0
                    if (hypot(ex, ey) <= NEAR_M) return true
                }
            }
            return false
        }
    }

    /** About how big an outline is: half its diagonal, metres. */
    fun size(south: Double, north: Double, west: Double, east: Double): Double {
        val h = (north - south) * 111_320.0
        val w = (east - west) * cos(Math.toRadians((north + south) / 2)) * 111_320.0
        return sqrt(h * h + w * w) / 2
    }
}
