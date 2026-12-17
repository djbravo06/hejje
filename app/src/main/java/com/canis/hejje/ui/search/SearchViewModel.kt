package com.canis.hejje.ui.search

import com.canis.hejje.domain.Garage
import android.content.Context
import androidx.core.content.edit
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.canis.hejje.AppContainer
import com.canis.hejje.data.db.TripWithTags
import com.canis.hejje.domain.Insights
import com.canis.hejje.domain.MapHit
import com.canis.hejje.domain.Places
import com.canis.hejje.domain.SearchTrip
import com.canis.hejje.domain.TripNear
import com.canis.hejje.domain.TripSearch
import com.canis.hejje.domain.TripTrack
import com.canis.hejje.ui.map.MapRoute
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import com.canis.hejje.data.toPlace
import java.time.LocalDate
import java.time.ZoneId

/** One result: the trip, why it matched, and how near it came to the place found on the map. */
class SearchRow(val trip: TripWithTags, val why: String?, val near: TripNear.Near?)

/** Searching the map for the typed text (keyboard Search): what was found and how near counts. */
data class MapSearch(
    val query: String,
    val status: Status,
    val hits: List<MapHit> = emptyList(),
    val picked: Int = 0,
    val radius: Double = 0.0,
    val near: List<TripNear.Near> = emptyList(),
    /** The routes of the nearest trips, for the small map. */
    val routes: List<MapRoute> = emptyList(),
) {
    enum class Status { SEARCHING, FOUND, NOTHING, LOOKUP_OFF, OFFLINE }

    val hit: MapHit? get() = hits.getOrNull(picked)
}

/** The date filter chip. */
enum class DateFilter { ANY, TODAY, WEEK, MONTH, LAST_MONTH, YEAR, CUSTOM }

data class Filters(
    val date: DateFilter = DateFilter.ANY,
    /** The picked range when [date] is CUSTOM. */
    val from: LocalDate? = null,
    val to: LocalDate? = null,
    /** Index into [SearchViewModel.distanceSteps]' ranges, or -1 for any distance. */
    val distance: Int = -1,
    val tag: String? = null,
    /** A garage vehicle's id, or null for any; [passenger] keeps only trips you were a passenger on. */
    val vehicle: Long? = null,
    val passenger: Boolean = false,
) {
    val any: Boolean get() = date != DateFilter.ANY || distance >= 0 || tag != null || vehicle != null || passenger
}

/** What the screen shows before anything is typed. */
class StartState(val recent: List<String>, val places: List<String>, val tags: List<String>)

class SearchViewModel(private val container: AppContainer) : ViewModel() {
    private val query = MutableStateFlow("")
    val text: StateFlow<String> = query
    private val filtersFlow = MutableStateFlow(Filters())
    val filters: StateFlow<Filters> = filtersFlow
    private val map = MutableStateFlow<MapSearch?>(null)
    val mapSearch: StateFlow<MapSearch?> = map
    private var mapJob: Job? = null
    private var tracks: List<TripTrack>? = null

    val miles: Boolean = container.settings.current.miles

    private val prefs = container.app.getSharedPreferences("search", Context.MODE_PRIVATE)
    private val recent = MutableStateFlow(prefs.getString("recent", "").orEmpty().split('\n').filter { it.isNotBlank() })

    /** Distance chip boundaries in metres: under a, a–b, b–c, c–d, over d (km, or miles). */
    val distanceSteps: List<Double> = if (container.settings.current.miles) listOf(3.0, 10.0, 30.0, 60.0).map { it * 1609.344 }
    else listOf(5_000.0, 20_000.0, 50_000.0, 100_000.0)

    init {
        // Places passed on the way load from the phone at once; missing ones are named in the background when online.
        viewModelScope.launch(Dispatchers.IO) { container.places.loadViaNames() }
        com.canis.hejje.work.PlaceWorker.enqueue(container.app)
    }

    fun type(text: String) {
        query.value = text
        // The map answer is for the text it was asked with.
        if (map.value?.query?.trim()?.equals(text.trim(), true) == false) { mapJob?.cancel(); map.value = null }
    }

    fun setDate(date: DateFilter, from: LocalDate? = null, to: LocalDate? = null) = filtersFlow.update { it.copy(date = date, from = from, to = to) }
    fun setDistance(index: Int) = filtersFlow.update { it.copy(distance = index) }
    fun setTag(tag: String?) = filtersFlow.update { it.copy(tag = tag) }
    fun setVehicle(vehicle: Long?, passenger: Boolean) = filtersFlow.update { it.copy(vehicle = vehicle, passenger = passenger) }

    /** Remembers a search (most recent first, six kept). */
    fun remember(text: String = query.value) {
        val t = text.trim().takeIf { it.length >= 2 } ?: return
        recent.value = (listOf(t) + recent.value.filterNot { it.equals(t, true) }).take(6)
        prefs.edit { putString("recent", recent.value.joinToString("\n")) }
    }

    fun forgetRecent() {
        recent.value = emptyList()
        prefs.edit { remove("recent") }
    }

    val start: StateFlow<StartState> = combine(container.trips.trips, container.db.zones().observe(), recent) { trips, zones, rec ->
        val places = zones.map { it.toPlace() }
        // The places driven to most, saved places by their own names.
        val ends = trips.mapNotNull { t ->
            Places.placeAt(t.trip.endLat, t.trip.endLon, places)?.name ?: t.trip.endPlace?.substringBefore(", ")
        }
        StartState(
            rec,
            ends.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.map { it.key }.take(8),
            trips.flatMap { t -> t.tags.map { it.name } }.distinct().sorted(),
        )
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), StartState(emptyList(), emptyList(), emptyList()))

    /** Ranked matches, with trips near the place found on the map; null before anything is typed or filtered. */
    val results: StateFlow<List<SearchRow>?> = combine(
        combine(container.trips.trips, query, filtersFlow, ::Triple),
        container.db.zones().observe(), container.places.via, map,
    ) { (trips, q0, fl), zones, via, m ->
        if (q0.isBlank() && !fl.any && m == null) return@combine null
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val places = zones.map { it.toPlace() }
        val garage = container.settings.current.vehicles
        val range = dateRange(fl, today)
        val dist = distanceRange(fl.distance)
        val kept = trips.filter { t ->
            val day = Insights.dayOf(t.trip.startTime, zone)
            (fl.tag == null || t.tags.any { it.name == fl.tag }) &&
                (fl.vehicle == null || Garage.of(garage, t.trip.vehicleId).id == fl.vehicle) &&
                (!fl.passenger || t.trip.passenger) &&
                (range == null || day in range) &&
                (dist == null || t.trip.distanceM in dist)
        }
        val q = TripSearch.parse(q0, today, container.settings.current.miles)
        val items = kept.map { t ->
            val e = t.trip
            SearchTrip(
                e.id, e.startTime, e.distanceM,
                listOfNotNull(Places.placeAt(e.startLat, e.startLon, places)?.name, e.startPlace).joinToString(" · ").ifEmpty { null },
                listOfNotNull(Places.placeAt(e.endLat, e.endLon, places)?.name, e.endPlace).joinToString(" · ").ifEmpty { null },
                e.note, t.tags.map { it.name }, via[e.id].orEmpty(),
            )
        }
        val near = m?.near?.associateBy { it.id }.orEmpty()
        // With a map answer, the trips near the place lead, then text matches.
        val text = if (q0.isBlank() || near.isEmpty()) TripSearch.search(q, items, zone).associateBy { it.id } else
            TripSearch.search(q, items, zone).filter { it.score > 0 }.associateBy { it.id }
        val radius = m?.radius ?: 1.0
        val byId = kept.associateBy { it.trip.id }
        (text.keys + near.keys.filter { it in byId }).distinct().mapNotNull { id ->
            val t = byId[id] ?: return@mapNotNull null
            val score = (text[id]?.score ?: 0.0) + (near[id]?.let { 1.0 + 2.0 * (1 - it.metres / radius) } ?: 0.0)
            Triple(SearchRow(t, text[id]?.why, near[id]), score, t.trip.startTime)
        }.sortedWith(compareByDescending<Triple<SearchRow, Double, Long>> { it.second }.thenByDescending { it.third }).map { it.first }
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private fun distanceRange(index: Int): ClosedFloatingPointRange<Double>? {
        if (index < 0) return null
        val s = distanceSteps
        return when (index) {
            0 -> 0.0..s[0]
            s.size -> s.last()..Double.MAX_VALUE
            else -> s[index - 1]..s[index]
        }
    }

    private fun dateRange(f: Filters, today: LocalDate): ClosedRange<LocalDate>? = when (f.date) {
        DateFilter.ANY -> null
        DateFilter.TODAY -> today..today
        DateFilter.WEEK -> Insights.weekStart(today)..today
        DateFilter.MONTH -> today.withDayOfMonth(1)..today
        DateFilter.LAST_MONTH -> today.minusMonths(1).withDayOfMonth(1).let { it..it.withDayOfMonth(it.lengthOfMonth()) }
        DateFilter.YEAR -> today.withDayOfYear(1)..today
        DateFilter.CUSTOM -> if (f.from != null) f.from..(f.to ?: f.from) else null
    }

    /** Looks the typed text up on the map (only the text and the area of the drives are sent). */
    fun searchMap() {
        val text = query.value.trim()
        if (text.length < 2) return
        remember(text)
        mapJob?.cancel()
        map.value = MapSearch(text, MapSearch.Status.SEARCHING)
        tracks = null
        mapJob = viewModelScope.launch(Dispatchers.Default) {
            val trips = container.trips.trips.first()
            val lats = trips.flatMap { listOf(it.trip.startLat, it.trip.endLat) }.filter { it != 0.0 }
            val lons = trips.flatMap { listOf(it.trip.startLon, it.trip.endLon) }.filter { it != 0.0 }
            val box = if (lats.isEmpty()) null else doubleArrayOf(lons.min() - 0.3, lats.max() + 0.3, lons.max() + 0.3, lats.min() - 0.3)
            val hits = container.places.search(text, box)
            map.value = when {
                hits == null && !container.settings.current.placeLookup -> MapSearch(text, MapSearch.Status.LOOKUP_OFF)
                hits == null -> MapSearch(text, MapSearch.Status.OFFLINE)
                hits.isEmpty() -> MapSearch(text, MapSearch.Status.NOTHING)
                else -> measure(MapSearch(text, MapSearch.Status.FOUND, hits.take(4), 0, hits.first().radius))
            }
        }
    }

    fun pickPlace(index: Int) = remeasure { m -> m.hits.getOrNull(index)?.let { m.copy(picked = index, radius = it.radius) } }

    fun pickRadius(radius: Double) = remeasure { it.copy(radius = radius) }

    private fun remeasure(change: (MapSearch) -> MapSearch?) {
        val m = map.value?.takeIf { it.status == MapSearch.Status.FOUND } ?: return
        val next = change(m) ?: return
        mapJob?.cancel()
        map.value = next
        mapJob = viewModelScope.launch(Dispatchers.Default) { map.value = measure(next) }
    }

    private suspend fun measure(m: MapSearch): MapSearch {
        val hit = m.hit ?: return m
        val all = tracks ?: container.trips.tracks().also { tracks = it }
        val near = TripNear.find(hit.target, all, m.radius)
        val ids = near.take(MAP_ROUTES).map { it.id }.toSet()
        val routes = all.filter { it.tripId in ids }.flatMap { t ->
            t.segments.map { s -> s.data.route.let { r -> MapRoute(r.lat, r.lon, FloatArray(r.size)) } }
        }
        return m.copy(near = near, routes = routes)
    }

    private companion object {
        const val MAP_ROUTES = 12
    }
}
