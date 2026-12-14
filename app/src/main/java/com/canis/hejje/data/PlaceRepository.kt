package com.canis.hejje.data

import com.canis.hejje.data.db.PlaceDao
import com.canis.hejje.data.db.PlaceEntity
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

    private val searches = HashMap<String, List<com.canis.hejje.domain.ask.MapHit>>()

    /**
     * Places and roads called [query] on the map, near the drives ([box]: west, north, east, south).
     * Only the typed name and that area are sent. Null when lookups are off or the request failed.
     */
    suspend fun search(query: String, box: DoubleArray?): List<com.canis.hejje.domain.ask.MapHit>? {
        if (!settings.current.placeLookup) return null
        val key = query.trim().lowercase() + box?.joinToString(",") { String.format(Locale.US, "%.1f", it) }
        searches[key]?.let { return it }
        return gate.withLock {
            val wait = lastRequest + MIN_INTERVAL_MS - System.currentTimeMillis()
            if (wait > 0) delay(wait)
            lastRequest = System.currentTimeMillis()
            withContext(Dispatchers.IO) {
                runCatching {
                    val url = "https://nominatim.openstreetmap.org/search".toHttpUrl().newBuilder()
                        .addQueryParameter("format", "jsonv2").addQueryParameter("limit", "10")
                        .addQueryParameter("polygon_geojson", "1").addQueryParameter("polygon_threshold", "0.00005")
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
            }?.also { searches[key] = it }
        }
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

        private val ROAD_TYPES = setOf(
            "motorway", "trunk", "primary", "secondary", "tertiary", "unclassified", "residential", "service", "living_street",
            "motorway_link", "trunk_link", "primary_link", "secondary_link", "tertiary_link", "road",
        )

        /** Places and roads from a Nominatim search answer; roads keep their lines (lat, lon, lat, lon…). */
        fun parseSearch(json: String): List<com.canis.hejje.domain.ask.MapHit> {
            val list = runCatching { Json.parseToJsonElement(json).jsonArray }.getOrNull() ?: return emptyList()
            return list.mapNotNull { e ->
                val o = runCatching { e.jsonObject }.getOrNull() ?: return@mapNotNull null
                fun str(k: String) = o[k]?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }
                val lat = str("lat")?.toDoubleOrNull() ?: return@mapNotNull null
                val lon = str("lon")?.toDoubleOrNull() ?: return@mapNotNull null
                val category = str("category") ?: str("class")
                val type = str("type")
                val name = str("name")?.takeIf { it.isNotBlank() } ?: str("display_name")?.substringBefore(",") ?: return@mapNotNull null
                val road = category == "highway" && type in ROAD_TYPES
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
                val box = runCatching { o["boundingbox"]!!.jsonArray.map { it.jsonPrimitive.content.toDouble() } }.getOrNull()
                val size = box?.takeIf { it.size == 4 }?.let { com.canis.hejje.domain.ask.RoadMatch.size(it[0], it[1], it[2], it[3]) } ?: 0.0
                com.canis.hejje.domain.ask.MapHit(name, lat, lon, road && lines.isNotEmpty(), lines, size)
            }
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
