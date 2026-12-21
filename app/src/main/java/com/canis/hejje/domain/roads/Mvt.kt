package com.canis.hejje.domain.roads

/**
 * A minimal reader for Mapbox Vector Tiles (protobuf): only what road matching needs — line
 * features, their tags and geometry, from the layers asked for. Geometry stays in tile units
 * (0..extent), y down.
 */
object Mvt {
    class Feature(val type: Int, val tags: Map<String, Any>, val lines: List<IntArray>)
    class Layer(val name: String, val extent: Int, val features: List<Feature>)

    const val LINESTRING = 2

    fun decode(bytes: ByteArray, layers: Set<String>): List<Layer> {
        val r = Reader(bytes, 0, bytes.size)
        val out = ArrayList<Layer>()
        while (r.more()) {
            val key = r.varint().toInt()
            if (key == (3 shl 3 or 2)) {
                val len = r.varint().toInt()
                val sub = Reader(bytes, r.pos, r.pos + len)
                r.pos += len
                layer(sub, layers)?.let { out += it }
            } else {
                r.skip(key and 7)
            }
        }
        return out
    }

    private fun layer(r: Reader, wanted: Set<String>): Layer? {
        var name = ""
        var extent = 4096
        val keys = ArrayList<String>()
        val values = ArrayList<Any>()
        val raw = ArrayList<Pair<Int, Int>>() // feature byte ranges
        while (r.more()) {
            val key = r.varint().toInt()
            when (key) {
                (1 shl 3 or 2) -> {
                    name = r.string()
                    if (name !in wanted) return null
                }
                (2 shl 3 or 2) -> { val len = r.varint().toInt(); raw += r.pos to r.pos + len; r.pos += len }
                (3 shl 3 or 2) -> keys += r.string()
                (4 shl 3 or 2) -> { val len = r.varint().toInt(); values += value(Reader(r.bytes, r.pos, r.pos + len)); r.pos += len }
                (5 shl 3 or 0) -> extent = r.varint().toInt()
                else -> r.skip(key and 7)
            }
        }
        if (name !in wanted) return null
        val features = raw.mapNotNull { (a, b) -> feature(Reader(r.bytes, a, b), keys, values) }
        return Layer(name, extent, features)
    }

    private fun value(r: Reader): Any {
        var v: Any = ""
        while (r.more()) {
            val key = r.varint().toInt()
            v = when (key) {
                (1 shl 3 or 2) -> r.string()
                (2 shl 3 or 5) -> java.lang.Float.intBitsToFloat(r.fixed32()).toDouble()
                (3 shl 3 or 1) -> java.lang.Double.longBitsToDouble(r.fixed64())
                (4 shl 3 or 0) -> r.varint()
                (5 shl 3 or 0) -> r.varint()
                (6 shl 3 or 0) -> r.varint().let { (it ushr 1) xor -(it and 1) }
                (7 shl 3 or 0) -> r.varint() != 0L
                else -> { r.skip(key and 7); v }
            }
        }
        return v
    }

    private fun feature(r: Reader, keys: List<String>, values: List<Any>): Feature? {
        var type = 0
        var tags = IntArray(0)
        var geom = IntArray(0)
        while (r.more()) {
            val key = r.varint().toInt()
            when (key) {
                (2 shl 3 or 2) -> tags = r.packed()
                (3 shl 3 or 0) -> type = r.varint().toInt()
                (4 shl 3 or 2) -> geom = r.packed()
                else -> r.skip(key and 7)
            }
        }
        if (type != LINESTRING) return null
        val map = HashMap<String, Any>(tags.size / 2)
        var i = 0
        while (i + 1 < tags.size) {
            val k = keys.getOrNull(tags[i]); val v = values.getOrNull(tags[i + 1])
            if (k != null && v != null) map[k] = v
            i += 2
        }
        return Feature(type, map, lines(geom))
    }

    /** Decodes line geometry commands into lines of x,y pairs. */
    private fun lines(g: IntArray): List<IntArray> {
        val out = ArrayList<IntArray>()
        var x = 0
        var y = 0
        var cur: ArrayList<Int>? = null
        var i = 0
        while (i < g.size) {
            val cmd = g[i] and 7
            val count = g[i] ushr 3
            i++
            when (cmd) {
                1 -> repeat(count) { // MoveTo
                    if (i + 1 >= g.size) return out
                    x += zig(g[i]); y += zig(g[i + 1]); i += 2
                    cur?.takeIf { it.size >= 4 }?.let { out += it.toIntArray() }
                    cur = arrayListOf(x, y)
                }
                2 -> repeat(count) { // LineTo
                    if (i + 1 >= g.size) return out
                    x += zig(g[i]); y += zig(g[i + 1]); i += 2
                    cur?.add(x); cur?.add(y)
                }
                7 -> Unit // ClosePath
                else -> return out
            }
        }
        cur?.takeIf { it.size >= 4 }?.let { out += it.toIntArray() }
        return out
    }

    private fun zig(n: Int): Int = (n ushr 1) xor -(n and 1)

    private class Reader(val bytes: ByteArray, var pos: Int, val end: Int) {
        fun more() = pos < end
        fun varint(): Long {
            var shift = 0
            var result = 0L
            while (pos < end) {
                val b = bytes[pos++].toInt()
                result = result or ((b and 0x7F).toLong() shl shift)
                if (b and 0x80 == 0) return result
                shift += 7
                if (shift > 63) break
            }
            return result
        }
        fun fixed32(): Int {
            var v = 0
            for (k in 0 until 4) v = v or ((bytes[pos + k].toInt() and 0xFF) shl (8 * k))
            pos += 4
            return v
        }
        fun fixed64(): Long {
            var v = 0L
            for (k in 0 until 8) v = v or ((bytes[pos + k].toLong() and 0xFF) shl (8 * k))
            pos += 8
            return v
        }
        fun string(): String {
            val len = varint().toInt()
            val s = String(bytes, pos, len, Charsets.UTF_8)
            pos += len
            return s
        }
        fun packed(): IntArray {
            val len = varint().toInt()
            val stop = pos + len
            val out = ArrayList<Int>()
            while (pos < stop) out += varint().toInt()
            pos = stop
            return out.toIntArray()
        }
        fun skip(wire: Int) {
            when (wire) {
                0 -> varint()
                1 -> pos += 8
                2 -> { val len = varint().toInt(); pos += len }
                5 -> pos += 4
                else -> pos = end
            }
        }
    }
}
