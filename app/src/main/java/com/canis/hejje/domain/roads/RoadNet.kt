package com.canis.hejje.domain.roads

import com.canis.hejje.domain.Geo
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.sinh
import kotlin.math.sqrt
import kotlin.math.tan

/** A z14 map tile. */
data class TileKey(val x: Int, val y: Int) {
    companion object {
        const val Z = 14
        private const val N = 1 shl Z

        fun of(lat: Double, lon: Double): TileKey {
            val x = floor((lon + 180.0) / 360.0 * N).toInt().coerceIn(0, N - 1)
            val r = Math.toRadians(lat.coerceIn(-85.0, 85.0))
            val y = floor((1 - ln(tan(r) + 1 / cos(r)) / PI) / 2 * N).toInt().coerceIn(0, N - 1)
            return TileKey(x, y)
        }

        fun lon(x: Double): Double = x / N * 360.0 - 180.0
        fun lat(y: Double): Double = Math.toDegrees(atan(sinh(PI * (1 - 2 * y / N))))
    }
}

/**
 * The roads around a drive, from map tiles, in a flat local frame (metres east and north of
 * [lat0], [lon0]) with a grid index for "which roads are near this point".
 */
class RoadNet(val lat0: Double, val lon0: Double, val pieces: List<Piece>, private val names: List<NameLine>) {
    /** One road line from one tile. [kind] says which pieces are the same road (tile borders cut roads into pieces). */
    class Piece(
        val id: Int,
        val kind: String,
        val cls: String,
        /** 1: one way along the line, -1: against it, 0: both ways. */
        val oneway: Int,
        val bridge: Boolean,
        val x: DoubleArray,
        val y: DoubleArray,
    ) {
        /** Metres along the line at each vertex. */
        val s: DoubleArray = DoubleArray(x.size).also { s ->
            for (i in 1 until x.size) s[i] = s[i - 1] + hypot(x[i] - x[i - 1], y[i] - y[i - 1])
        }
        val length: Double get() = s.last()
    }

    class NameLine(val name: String, val cls: String, val x: DoubleArray, val y: DoubleArray)

    /** A point on a road: [piece], [seg] (vertex index of the segment), [along] metres along the piece, [d] metres away. */
    class Hit(val piece: Piece, val seg: Int, val along: Double, val px: Double, val py: Double, val d: Double, val bearing: Double)

    private val kx = 111_320.0 * cos(Math.toRadians(lat0))
    private val ky = 110_540.0

    fun x(lon: Double) = (lon - lon0) * kx
    fun y(lat: Double) = (lat - lat0) * ky
    fun lon(x: Double) = lon0 + x / kx
    fun lat(y: Double) = lat0 + y / ky

    private val cells = HashMap<Long, MutableList<Long>>()
    private val nameCells = HashMap<Long, MutableList<Long>>()

    init {
        for (p in pieces) for (i in 0 until p.x.size - 1) addSegment(cells, p.id, i, p.x[i], p.y[i], p.x[i + 1], p.y[i + 1])
        names.forEachIndexed { n, l -> for (i in 0 until l.x.size - 1) addSegment(nameCells, n, i, l.x[i], l.y[i], l.x[i + 1], l.y[i + 1]) }
    }

    private fun cell(cx: Int, cy: Int) = (cx.toLong() shl 32) xor (cy.toLong() and 0xFFFFFFFFL)

    private fun addSegment(into: HashMap<Long, MutableList<Long>>, owner: Int, i: Int, ax: Double, ay: Double, bx: Double, by: Double) {
        val x0 = floor(minOf(ax, bx) / CELL).toInt(); val x1 = floor(maxOf(ax, bx) / CELL).toInt()
        val y0 = floor(minOf(ay, by) / CELL).toInt(); val y1 = floor(maxOf(ay, by) / CELL).toInt()
        if ((x1 - x0 + 1).toLong() * (y1 - y0 + 1) > 400) return // absurdly long segment: skip
        val ref = (owner.toLong() shl 32) or i.toLong()
        for (cx in x0..x1) for (cy in y0..y1) into.getOrPut(cell(cx, cy)) { ArrayList(4) } += ref
    }

    /** The nearest point of every road piece within [radius] metres, nearest first. */
    fun near(px: Double, py: Double, radius: Double): List<Hit> {
        val best = HashMap<Int, Hit>()
        val r = (radius / CELL).toInt() + 1
        val cx = floor(px / CELL).toInt(); val cy = floor(py / CELL).toInt()
        for (gx in cx - r..cx + r) for (gy in cy - r..cy + r) {
            val list = cells[cell(gx, gy)] ?: continue
            for (ref in list) {
                val p = pieces[(ref ushr 32).toInt()]
                val i = (ref and 0xFFFFFFFFL).toInt()
                val h = project(p, i, px, py)
                if (h.d <= radius && (best[p.id]?.d ?: Double.MAX_VALUE) > h.d) best[p.id] = h
            }
        }
        return best.values.sortedBy { it.d }
    }

    private fun project(p: Piece, i: Int, px: Double, py: Double): Hit {
        val ax = p.x[i]; val ay = p.y[i]; val bx = p.x[i + 1]; val by = p.y[i + 1]
        val dx = bx - ax; val dy = by - ay
        val l2 = dx * dx + dy * dy
        val f = if (l2 <= 0) 0.0 else (((px - ax) * dx + (py - ay) * dy) / l2).coerceIn(0.0, 1.0)
        val qx = ax + f * dx; val qy = ay + f * dy
        val bearing = (Math.toDegrees(atan2(dx, dy)) + 360) % 360
        return Hit(p, i, p.s[i] + f * (p.s[i + 1] - p.s[i]), qx, qy, hypot(px - qx, py - qy), bearing)
    }

    /** The point [along] metres along [p]. */
    fun pointAt(p: Piece, along: Double): Pair<Double, Double> {
        val a = along.coerceIn(0.0, p.length)
        var i = p.s.binarySearch(a).let { if (it >= 0) it else -it - 2 }.coerceIn(0, p.x.size - 2)
        while (i < p.x.size - 2 && p.s[i + 1] < a) i++
        val span = p.s[i + 1] - p.s[i]
        val f = if (span <= 0) 0.0 else (a - p.s[i]) / span
        return (p.x[i] + f * (p.x[i + 1] - p.x[i])) to (p.y[i] + f * (p.y[i + 1] - p.y[i]))
    }

    /** The name of the road at this point (nearest named line of [cls] within 15 m, else any class); null when unnamed. */
    fun nameAt(px: Double, py: Double, cls: String?): String? {
        var best: String? = null
        var bestD = Double.MAX_VALUE
        val cx = floor(px / CELL).toInt(); val cy = floor(py / CELL).toInt()
        for (gx in cx - 1..cx + 1) for (gy in cy - 1..cy + 1) {
            val list = nameCells[cell(gx, gy)] ?: continue
            for (ref in list) {
                val l = names[(ref ushr 32).toInt()]
                val i = (ref and 0xFFFFFFFFL).toInt()
                val d = com.canis.hejje.domain.Simplifier.segmentDistance(px, py, l.x[i], l.y[i], l.x[i + 1], l.y[i + 1]) + if (cls != null && l.cls != cls) 6.0 else 0.0
                if (d < bestD && d < 15.0 + 6.0) { bestD = d; best = l.name }
            }
        }
        return best
    }

    companion object {
        const val CELL = 40.0

        /** Road classes a car or motorbike drives on (OpenMapTiles "transportation" classes). */
        private val ROADS = setOf("motorway", "trunk", "primary", "secondary", "tertiary", "minor", "service", "track", "raceway", "busway")

        /**
         * Builds the road network from decoded tiles. [bicycle] adds paths and cycleways.
         * Every tile keeps a little of its neighbours' roads at the edges; that overlap is harmless.
         */
        fun build(tiles: Map<TileKey, ByteArray>, lat0: Double, lon0: Double, bicycle: Boolean): RoadNet {
            val kx = 111_320.0 * cos(Math.toRadians(lat0))
            val ky = 110_540.0
            val pieces = ArrayList<Piece>()
            val names = ArrayList<NameLine>()
            for ((key, bytes) in tiles) {
                val layers = try { Mvt.decode(bytes, setOf("transportation", "transportation_name")) } catch (_: Exception) { continue }
                for (layer in layers) {
                    val ext = layer.extent.toDouble()
                    for (f in layer.features) {
                        val cls = f.tags["class"] as? String ?: continue
                        val base = cls.removeSuffix("_construction")
                        if (cls.endsWith("_construction")) continue
                        val road = base in ROADS || (bicycle && base == "path")
                        if (!road) continue
                        for (line in f.lines) {
                            val n = line.size / 2
                            if (n < 2) continue
                            val xs = DoubleArray(n) { (TileKey.lon(key.x + line[2 * it] / ext) - lon0) * kx }
                            val ys = DoubleArray(n) { (TileKey.lat(key.y + line[2 * it + 1] / ext) - lat0) * ky }
                            if (layer.name == "transportation") {
                                val oneway = (f.tags["oneway"] as? Long)?.toInt()?.coerceIn(-1, 1) ?: 0
                                val bridge = f.tags["brunnel"] == "bridge"
                                val kind = "$base|${f.tags["subclass"] ?: ""}|${f.tags["brunnel"] ?: ""}|$oneway|${f.tags["ramp"] ?: ""}|${f.tags["layer"] ?: ""}"
                                pieces += Piece(pieces.size, kind, base, oneway, bridge, xs, ys)
                            } else {
                                val name = (f.tags["name"] as? String)?.takeIf { it.isNotBlank() }
                                    ?: (f.tags["ref"] as? String)?.takeIf { it.isNotBlank() } ?: continue
                                names += NameLine(name, base, xs, ys)
                            }
                        }
                    }
                }
            }
            return RoadNet(lat0, lon0, pieces, names)
        }

        /** The tiles a drive passes through, with their neighbours when it runs within [margin] metres of an edge. */
        fun tilesFor(lat: DoubleArray, lon: DoubleArray, margin: Double = 60.0): Set<TileKey> {
            val out = LinkedHashSet<TileKey>()
            for (i in lat.indices) {
                val dLat = margin / 110_540.0
                val dLon = margin / (111_320.0 * cos(Math.toRadians(lat[i])))
                for (a in -1..1) for (b in -1..1) out += TileKey.of(lat[i] + a * dLat, lon[i] + b * dLon)
                if (i > 0) { // long straight stretches: also the tiles between points
                    val d = Geo.distance(lat[i - 1], lon[i - 1], lat[i], lon[i])
                    val steps = (d / 500.0).toInt()
                    for (k in 1..steps) {
                        val f = k.toDouble() / (steps + 1)
                        out += TileKey.of(lat[i - 1] + f * (lat[i] - lat[i - 1]), lon[i - 1] + f * (lon[i] - lon[i - 1]))
                    }
                }
            }
            return out
        }
    }
}

private fun hypot(a: Double, b: Double) = sqrt(a * a + b * b)
