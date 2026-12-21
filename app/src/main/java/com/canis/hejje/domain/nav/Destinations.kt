package com.canis.hejje.domain.nav

import com.canis.hejje.domain.Geo
import java.net.URLDecoder

/**
 * "Navigate to X" from Google Assistant, Gemini or another app (a `geo:` address). Hejje has no
 * route planner: it finds a trip the user drove that ends at X (or starts there, to drive it the
 * other way) and follows that.
 */
object Destinations {
    /** Where to go: a point, a name to look up among the user's places and trips, or both. */
    data class Wanted(val lat: Double?, val lon: Double?, val query: String?)

    /** A place the user saved. */
    data class Place(val name: String, val lat: Double, val lon: Double, val radiusM: Double)

    /** A trip that can be followed. */
    data class Candidate(
        val id: Long, val startTime: Long,
        val startLat: Double, val startLon: Double, val endLat: Double, val endLon: Double,
        val startPlace: String?, val endPlace: String?,
    )

    data class Choice(val tripId: Long, val reversed: Boolean, val name: String?)

    /** How close a trip's end must be to the destination. */
    private const val NEAR_M = 300.0

    /** Reads `geo:lat,lon`, `geo:0,0?q=Home`, `geo:0,0?q=12.9,77.6(Office)` and the like. */
    fun parse(uri: String?): Wanted? {
        if (uri == null || !uri.startsWith("geo:", ignoreCase = true)) return null
        val body = uri.substring(4)
        val point = body.substringBefore('?').substringBefore(';')
        val q = body.substringAfter('?', "").split('&').firstOrNull { it.startsWith("q=") }?.substring(2)
            ?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }?.trim()
        var lat: Double? = null
        var lon: Double? = null
        coords(point)?.let { (a, b) -> if (a != 0.0 || b != 0.0) { lat = a; lon = b } }
        var query = q?.takeIf { it.isNotEmpty() }
        if (query != null) {
            // "12.9,77.6(Office)": a point with a label.
            val label = query.substringAfter('(', "").substringBefore(')').trim()
            coords(query.substringBefore('('))?.let { (a, b) ->
                lat = a; lon = b
                query = label.ifEmpty { null }
            }
        }
        if (lat == null && query == null) return null
        return Wanted(lat, lon, query)
    }

    private fun coords(s: String): Pair<Double, Double>? {
        val p = s.split(',')
        if (p.size < 2) return null
        val a = p[0].trim().toDoubleOrNull() ?: return null
        val b = p[1].trim().toDoubleOrNull() ?: return null
        if (a !in -90.0..90.0 || b !in -180.0..180.0) return null
        return a to b
    }

    /**
     * The trip to follow to [wanted]: one that ends there (or starts there, driven the other way),
     * preferring the one starting nearest to [here], then one driven that way, then the most recent. Null when no trip goes there.
     */
    fun pick(wanted: Wanted, places: List<Place>, trips: List<Candidate>, here: Pair<Double, Double>?): Choice? {
        val target = target(wanted, places, trips) ?: return null
        val (lat, lon, radius, name) = target
        val near = maxOf(NEAR_M, radius)
        data class Option(val trip: Candidate, val reversed: Boolean, val fromLat: Double, val fromLon: Double)
        val options = trips.flatMap { t ->
            buildList {
                if (Geo.distance(t.endLat, t.endLon, lat, lon) <= near) add(Option(t, false, t.startLat, t.startLon))
                if (Geo.distance(t.startLat, t.startLon, lat, lon) <= near) add(Option(t, true, t.endLat, t.endLon))
            }
        }
        if (options.isEmpty()) return null
        val best = options.minWithOrNull(
            compareBy<Option> { o -> here?.let { Geo.distance(it.first, it.second, o.fromLat, o.fromLon) / 500.0 }?.toInt() ?: 0 }
                // As driven before the other way: one-way streets make reversed trips less sure.
                .thenBy { it.reversed }
                .thenByDescending { it.trip.startTime },
        )!!
        return Choice(best.trip.id, best.reversed, name)
    }

    private data class Target(val lat: Double, val lon: Double, val radius: Double, val name: String?)

    private fun target(w: Wanted, places: List<Place>, trips: List<Candidate>): Target? {
        if (w.lat != null && w.lon != null) return Target(w.lat, w.lon, 0.0, w.query)
        val q = w.query?.let(::norm)?.takeIf { it.isNotEmpty() } ?: return null
        // A saved place by name ("Home", "office").
        places.firstOrNull { norm(it.name) == q }?.let { return Target(it.lat, it.lon, it.radiusM, it.name) }
        places.firstOrNull { norm(it.name).contains(q) || q.contains(norm(it.name)) }?.let { return Target(it.lat, it.lon, it.radiusM, it.name) }
        // A place a trip started or ended at ("Nandi Hills"), most recent first.
        for (t in trips.sortedByDescending { it.startTime }) {
            if (t.endPlace?.let { matches(it, q) } == true) return Target(t.endLat, t.endLon, 0.0, t.endPlace)
            if (t.startPlace?.let { matches(it, q) } == true) return Target(t.startLat, t.startLon, 0.0, t.startPlace)
        }
        return null
    }

    /** "Nandi Hills" matches "Nandi Hills, Chikkaballapur" and the other way round. */
    private fun matches(place: String, q: String): Boolean {
        val p = norm(place)
        val first = norm(place.substringBefore(','))
        return p == q || first == q || (q.length >= 4 && (p.contains(q) || q.contains(first)))
    }

    private fun norm(s: String) = s.lowercase().replace(Regex("[^\\p{L}\\p{N} ]"), " ").replace(Regex("\\s+"), " ").trim()
}
