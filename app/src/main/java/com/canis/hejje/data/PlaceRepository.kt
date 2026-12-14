package com.canis.hejje.data

import com.canis.hejje.data.db.PlaceDao
import com.canis.hejje.data.db.PlaceEntity
import com.canis.hejje.domain.MapHit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.Locale

/**
 * Place names from OpenStreetMap's Nominatim service, following its usage policy:
 * at most one request per second (we wait longer), an identifying User-Agent (set on the shared
 * HTTP client), every answer cached on the phone, and only a handful of lookups per trip.
 */
class PlaceRepository(
    private val dao: PlaceDao,
    private val http: OkHttpClient,
    private val trips: TripRepository,
    private val settings: SettingsStore,
    /** Where the names of places each route passed through are kept (made again if lost). */
    private val viaFile: java.io.File? = null,
) {
    private val gate = Mutex()
    private var lastRequest = 0L
    private var lastFailed = false

    fun key(lat: Double, lon: Double): String = keyOf(lat, lon)

    suspend fun cached(lat: Double, lon: Double): String? = dao.get(key(lat, lon))?.name?.takeIf { it.isNotEmpty() }

    /** Cached name, or a fresh lookup when allowed. Null when unknown or offline. */
    suspend fun name(lat: Double, lon: Double): String? {
        if (lat == 0.0 && lon == 0.0) return null
        val k = key(lat, lon)
        dao.get(k)?.let { hit ->
            if (hit.name.isNotEmpty()) return hit.name
            if (System.currentTimeMillis() - hit.fetchedAt < RETRY_EMPTY_MS) return null
        }
        if (!settings.current.placeLookup) return null
        return gate.withLock {
            val wait = lastRequest + MIN_INTERVAL_MS - System.currentTimeMillis()
            if (wait > 0) delay(wait)
            lastRequest = System.currentTimeMillis()
            val name = fetch(lat, lon)
            lastFailed = name == null
            if (name == null) return@withLock null
            dao.put(PlaceEntity(k, name, System.currentTimeMillis()))
            name.takeIf { it.isNotEmpty() }
        }
    }

    /** @return the name, "" when Nominatim knows nothing here, null when the request failed. */
    private suspend fun fetch(lat: Double, lon: Double): String? = withContext(Dispatchers.IO) {
        runCatching {
            val url = "https://nominatim.openstreetmap.org/reverse?format=jsonv2&zoom=16&addressdetails=1" +
                "&lat=${String.format(Locale.US, "%.5f", lat)}&lon=${String.format(Locale.US, "%.5f", lon)}"
            val request = Request.Builder().url(url).header("Accept-Language", Locale.getDefault().toLanguageTag()).build()
            http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                response.body?.string()?.let(::parse)
            }
        }.getOrNull()
    }

    private val searches = HashMap<String, List<MapHit>>()

    /**
     * Places and roads called [query] on the map, near the drives ([box]: west, north, east, south).
     * Only the typed text and that area are sent. Null when lookups are off or the request failed.
     */
    suspend fun search(query: String, box: DoubleArray?): List<MapHit>? {
        if (!settings.current.placeLookup) return null
        val key = query.trim().lowercase() + box?.joinToString(",") { String.format(Locale.US, "%.1f", it) }
        synchronized(searches) { searches[key] }?.let { return it }
        return gate.withLock {
            val wait = lastRequest + MIN_INTERVAL_MS - System.currentTimeMillis()
            if (wait > 0) delay(wait)
            lastRequest = System.currentTimeMillis()
            withContext(Dispatchers.IO) {
                runCatching {
                    val url = "https://nominatim.openstreetmap.org/search".toHttpUrl().newBuilder()
                        .addQueryParameter("format", "jsonv2").addQueryParameter("limit", "10")
                        .addQueryParameter("polygon_geojson", "1").addQueryParameter("polygon_threshold", "0.00005")
                        .addQueryParameter("addressdetails", "1")
                        .addQueryParameter("q", query.trim())
                        .apply {
                            if (box != null) {
                                addQueryParameter("viewbox", box.joinToString(",") { String.format(Locale.US, "%.3f", it) })
                                addQueryParameter("bounded", "1")
                            }
                        }.build()
                    val request = Request.Builder().url(url).header("Accept-Language", Locale.getDefault().toLanguageTag()).build()
                    http.newCall(request).execute().use { response ->
                        if (!response.isSuccessful) return@use null
                        response.body?.string()?.let(::parseSearch)
                    }
                }.getOrNull()
            }?.also { synchronized(searches) { searches[key] = it } }
        }
    }

    // ------------------------------------------------------------ places passed on the way

    private val _via = kotlinx.coroutines.flow.MutableStateFlow<Map<Long, List<String>>>(emptyMap())

    /** Areas each trip's route went through between its ends, by trip id; filled in slowly, while online. */
    val via: kotlinx.coroutines.flow.StateFlow<Map<Long, List<String>>> = _via
    private var viaLoaded = false

    private fun loadVia() {
        if (viaLoaded) return
        viaLoaded = true
        val file = viaFile ?: return
        _via.value = runCatching {
            Json.parseToJsonElement(file.readText()).jsonObject.mapNotNull { (k, v) ->
                k.toLongOrNull()?.let { id -> id to v.jsonArray.map { it.jsonPrimitive.content } }
            }.toMap()
        }.getOrDefault(emptyMap())
    }

    fun loadViaNames() = loadVia()

    private fun saveVia() {
        val file = viaFile ?: return
        runCatching {
            val obj = kotlinx.serialization.json.buildJsonObject {
                _via.value.forEach { (id, names) -> put(id.toString(), kotlinx.serialization.json.JsonArray(names.map { kotlinx.serialization.json.JsonPrimitive(it) })) }
            }
            val tmp = java.io.File(file.path + ".tmp")
            tmp.writeText(obj.toString())
            tmp.renameTo(file)
        }
    }

    /**
     * Names the areas along the routes of recent trips (a point every few km, at most [MAX_VIA] per
     * trip), for search. Uses the same cached, rate-limited lookups as the trip ends; stops at the
     * first failure and after [budget] lookups, and carries on next time.
     */
    suspend fun fillVia(budget: Int = 60) {
        if (!settings.current.placeLookup) return
        loadVia()
        lastFailed = false
        var left = budget
        val done = _via.value.keys
        for (track in trips.tracks()) {
            if (track.tripId in done) continue
            val points = viaPoints(track)
            val names = LinkedHashSet<String>()
            var complete = true
            for ((lat, lon) in points) {
                val cachedName = cached(lat, lon)
                val name = cachedName ?: run {
                    if (left <= 0) { complete = false; return@run null }
                    left--
                    name(lat, lon)
                }
                if (lastFailed) return
                name?.substringBefore(", ")?.trim()?.takeIf { it.isNotEmpty() }?.let { names += it }
            }
            if (!complete) return
            _via.value = _via.value + (track.tripId to names.toList())
            saveVia()
        }
    }

    /** Points every few km along a trip, leaving out the first and last km (its ends have names already). */
    private fun viaPoints(track: com.canis.hejje.domain.TripTrack): List<Pair<Double, Double>> {
        val routes = track.segments.map { it.data.route }.filter { it.size > 1 }
        var total = 0.0
        routes.forEach { r -> for (i in 1 until r.size) total += com.canis.hejje.domain.Geo.distance(r.lat[i - 1], r.lon[i - 1], r.lat[i], r.lon[i]) }
        if (total < 2_500) return emptyList()
        val every = maxOf(VIA_EVERY_M, total / MAX_VIA)
        val out = ArrayList<Pair<Double, Double>>()
        var walked = 0.0
        var next = 1_000.0
        for (r in routes) for (i in 1 until r.size) {
            val d = com.canis.hejje.domain.Geo.distance(r.lat[i - 1], r.lon[i - 1], r.lat[i], r.lon[i])
            while (next <= walked + d && next <= total - 1_000) {
                val u = if (d > 0) (next - walked) / d else 0.0
                out += (r.lat[i - 1] + u * (r.lat[i] - r.lat[i - 1])) to (r.lon[i - 1] + u * (r.lon[i] - r.lon[i - 1]))
                next += every
            }
            walked += d
        }
        return out
    }

    /** Forgets the via names of a trip whose route changed. */
    fun forgetVia(id: Long) {
        loadVia()
        if (id in _via.value) { _via.value = _via.value - id; saveVia() }
    }

    /** Fills in missing place names of recent trips. Stops at the first failure (probably offline). */
    suspend fun fillMissing(limit: Int = 20) {
        if (!settings.current.placeLookup) return
        lastFailed = false
        for (t in trips.withoutPlaces(limit)) {
            val start = t.startPlace ?: name(t.startLat, t.startLon)
            val end = t.endPlace ?: name(t.endLat, t.endLon)
            if (start != null || end != null) trips.setPlaces(t.id, start, end)
            if (lastFailed) return
        }
    }

    companion object {
        /** Places closer than about 100 m share a name. */
        fun keyOf(lat: Double, lon: Double): String = String.format(Locale.US, "%.3f,%.3f", lat, lon)

        private const val MIN_INTERVAL_MS = 1_500L
        private const val RETRY_EMPTY_MS = 7 * 86_400_000L

        private const val VIA_EVERY_M = 3_000.0
        private const val MAX_VIA = 25

        private val ROAD_TYPES = setOf(
            "motorway", "trunk", "primary", "secondary", "tertiary", "unclassified", "residential", "service", "living_street",
            "motorway_link", "trunk_link", "primary_link", "secondary_link", "tertiary_link", "road",
        )

        /** Places and roads from a Nominatim search answer; roads keep their lines (lat, lon, lat, lon…). */
        fun parseSearch(json: String): List<MapHit> {
            val list = runCatching { Json.parseToJsonElement(json).jsonArray }.getOrNull() ?: return emptyList()
            return list.mapNotNull { e ->
                val o = runCatching { e.jsonObject }.getOrNull() ?: return@mapNotNull null
                fun str(k: String) = o[k]?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }
                val lat = str("lat")?.toDoubleOrNull() ?: return@mapNotNull null
                val lon = str("lon")?.toDoubleOrNull() ?: return@mapNotNull null
                val category = str("category") ?: str("class")
                val type = str("type")
                val name = str("name")?.takeIf { it.isNotBlank() } ?: str("display_name")?.substringBefore(",") ?: return@mapNotNull null
                val lines = ArrayList<DoubleArray>()
                runCatching {
                    val geo = o["geojson"]?.jsonObject
                    val coords = geo?.get("coordinates")
                    fun line(arr: kotlinx.serialization.json.JsonArray) = DoubleArray(arr.size * 2) { i ->
                        val p = arr[i / 2].jsonArray
                        if (i % 2 == 0) p[1].jsonPrimitive.content.toDouble() else p[0].jsonPrimitive.content.toDouble()
                    }
                    when (geo?.get("type")?.jsonPrimitive?.content) {
                        "LineString" -> lines += line(coords!!.jsonArray)
                        "MultiLineString" -> coords!!.jsonArray.forEach { lines += line(it.jsonArray) }
                    }
                }
                val road = category == "highway" && type in ROAD_TYPES && lines.isNotEmpty()
                val address = runCatching { o["address"]?.jsonObject }.getOrNull()
                fun addr(vararg keys: String) = keys.firstNotNullOfOrNull { k -> address?.get(k)?.jsonPrimitive?.content?.takeIf { it.isNotBlank() && it != name } }
                val area = listOfNotNull(addr("suburb", "neighbourhood", "quarter", "village", "town"), addr("city", "town", "county", "state_district")).distinct().joinToString(", ").ifEmpty { null }
                val box = runCatching { o["boundingbox"]!!.jsonArray.map { it.jsonPrimitive.content.toDouble() } }.getOrNull()
                val size = box?.takeIf { it.size == 4 }?.let { MapHit.size(it[0], it[1], it[2], it[3]) } ?: 0.0
                MapHit(name, area, lat, lon, road, lines, size)
            }.let(::mergeRoads)
        }

        /** A road comes back in pieces with the same name: one result with all its lines. */
        private fun mergeRoads(hits: List<MapHit>): List<MapHit> {
            val out = ArrayList<MapHit>()
            for (h in hits) {
                val i = out.indexOfFirst { it.road && h.road && it.name.equals(h.name, true) }
                if (i < 0) out += h
                else out[i] = out[i].let { MapHit(it.name, it.area, it.lat, it.lon, true, it.lines + h.lines, maxOf(it.sizeM, h.sizeM)) }
            }
            return out
        }

        /** Builds a short name such as "Indiranagar, Bengaluru" from a Nominatim answer. */
        fun parse(json: String): String {
            val root = runCatching { Json.parseToJsonElement(json).jsonObject }.getOrNull() ?: return ""
            val address = root["address"]?.let { runCatching { it.jsonObject }.getOrNull() } ?: return ""
            fun pick(vararg keys: String) = keys.firstNotNullOfOrNull { k -> address[k]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() } }
            val local = pick("neighbourhood", "suburb", "quarter", "residential", "hamlet", "village", "road")
            val city = pick("city", "town", "municipality", "village", "county", "state_district", "state")
            return listOfNotNull(local, city).distinct().joinToString(", ")
        }
    }
}
