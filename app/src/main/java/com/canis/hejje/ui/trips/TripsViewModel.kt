package com.canis.hejje.ui.trips

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.canis.hejje.AppContainer
import com.canis.hejje.data.SettingsData
import com.canis.hejje.data.db.TripWithTags
import com.canis.hejje.data.toPlace
import com.canis.hejje.domain.Geo
import com.canis.hejje.domain.Insights
import com.canis.hejje.domain.Totals
import com.canis.hejje.food.NextStop
import com.canis.hejje.recording.LiveState
import com.canis.hejje.recording.TraceState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

data class DayGroup(val day: LocalDate, val trips: List<TripWithTags>) {
    val distanceM: Double get() = trips.sumOf { it.trip.distanceM }
}

data class TripsState(
    val loading: Boolean = true,
    val groups: List<DayGroup> = emptyList(),
    val totalTrips: Int = 0,
    val tags: List<String> = emptyList(),
    val selectedTag: String? = null,
    val query: String = "",
    val week: Totals = Totals(),
    val settings: SettingsData = SettingsData(),
    /** Name of the place where the newest drive ended, when the car is still parked there. */
    val parkedPlace: String? = null,
)

/** One search result: the trip, and why it matched when its title doesn't show it. */
class SearchRow(val trip: TripWithTags, val why: String?, val near: com.canis.hejje.domain.TripNear.Near?)

/** Searching the map for the typed text (keyboard Search): what was found and how near counts. */
data class MapSearch(
    val query: String,
    val status: Status,
    val hits: List<com.canis.hejje.domain.MapHit> = emptyList(),
    val picked: Int = 0,
    val radius: Double = 0.0,
    val near: List<com.canis.hejje.domain.TripNear.Near> = emptyList(),
) {
    enum class Status { SEARCHING, FOUND, NOTHING, LOOKUP_OFF, OFFLINE }
    val hit: com.canis.hejje.domain.MapHit? get() = hits.getOrNull(picked)
}

class TripsViewModel(private val container: AppContainer) : ViewModel() {
    private data class Filter(val tag: String? = null, val query: String = "")

    private val filter = MutableStateFlow(Filter())

    val live: StateFlow<LiveState?> = container.controller.live

    /** The line driven so far and the next saved stop ahead, for the live cluster. */
    val trace: StateFlow<TraceState> = container.controller.trace.state
    val next: StateFlow<NextStop?> = container.food.next

    /** Today's date, which changes at midnight, so the week total and "Today" move on while the app is open. */
    private val today = flow {
        while (true) {
            val zone = ZoneId.systemDefault()
            val now = ZonedDateTime.now(zone)
            emit(now.toLocalDate())
            delay(Duration.between(now, now.toLocalDate().plusDays(1).atStartOfDay(zone)).toMillis() + 1_000)
        }
    }.distinctUntilChanged()

    val state: StateFlow<TripsState> = combine(container.trips.trips, container.settings.data, filter, today) { trips, settings, f, day ->
        val zone = ZoneId.systemDefault()
        val monday = Insights.weekStart(day)
        val week = trips.filter { Insights.dayOf(it.trip.startTime, zone) >= monday }
        val q = f.query.trim().lowercase()
        val shown = trips.filter { t ->
            (f.tag == null || t.tags.any { it.name == f.tag }) && (
                q.isEmpty() || listOfNotNull(t.trip.startPlace, t.trip.endPlace, t.trip.note).any { it.lowercase().contains(q) } ||
                    t.tags.any { it.name.lowercase().contains(q) }
                )
        }
        TripsState(
            loading = false,
            groups = shown.groupBy { Insights.dayOf(it.trip.startTime, zone) }.map { DayGroup(it.key, it.value) }.sortedByDescending { it.day },
            totalTrips = trips.size,
            // Only tags that are in use are offered as filters.
            tags = trips.flatMap { t -> t.tags.map { it.name } }.distinct().sorted(),
            selectedTag = f.tag,
            query = f.query,
            week = Totals(week.size, week.sumOf { it.trip.distanceM }, week.sumOf { it.trip.movingMs }, week.sumOf { it.trip.totalMs }),
            settings = settings,
            parkedPlace = parkedPlace(trips.maxByOrNull { it.trip.endTime }?.trip, settings),
        )
    }.flowOn(Dispatchers.Default) // filtering and grouping every trip stays off the main thread
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), TripsState())

    fun selectTag(tag: String?) = filter.update { it.copy(tag = if (it.tag == tag) null else tag) }

    private var namesAsked = false

    fun search(query: String) {
        filter.update { it.copy(query = query) }
        // Searching uses the names of places on the way; fill in any that are missing (when online).
        if (!namesAsked && query.isNotBlank()) { namesAsked = true; com.canis.hejje.work.PlaceWorker.enqueue(container.app) }
        // The map answer is for the text it was asked with.
        if (map.value?.query?.trim()?.equals(query.trim(), true) == false) { mapJob?.cancel(); map.value = null }
    }

    private val map = MutableStateFlow<MapSearch?>(null)
    val mapSearch: StateFlow<MapSearch?> = map
    private var mapJob: kotlinx.coroutines.Job? = null

    init {
        // Places passed on the way load from the phone at once, and more are named in the background.
        viewModelScope.launch(Dispatchers.IO) { container.places.loadViaNames() }
    }

    /** Ranked matches for the typed text, with trips near the place found on the map; null while not searching. */
    val results: StateFlow<List<SearchRow>?> = combine(
        container.trips.trips, filter, container.db.zones().observe(), container.places.via, map,
    ) { trips, f, zones, via, m ->
        if (f.query.isBlank()) return@combine null
        val zone = ZoneId.systemDefault()
        val places = zones.map { it.toPlace() }
        val tagged = trips.filter { f.tag == null || it.tags.any { t -> t.name == f.tag } }
        val q = com.canis.hejje.domain.TripSearch.parse(f.query, LocalDate.now(zone), container.settings.current.miles)
        val items = tagged.map { t ->
            val e = t.trip
            com.canis.hejje.domain.SearchTrip(
                e.id, e.startTime, e.distanceM,
                listOfNotNull(com.canis.hejje.domain.Places.placeAt(e.startLat, e.startLon, places)?.name, e.startPlace).joinToString(" · ").ifEmpty { null },
                listOfNotNull(com.canis.hejje.domain.Places.placeAt(e.endLat, e.endLon, places)?.name, e.endPlace).joinToString(" · ").ifEmpty { null },
                e.note, t.tags.map { it.name }, via[e.id].orEmpty(),
            )
        }
        val text = com.canis.hejje.domain.TripSearch.search(q, items, zone).associateBy { it.id }
        val near = m?.near?.associateBy { it.id }.orEmpty()
        val radius = m?.radius ?: 1.0
        val byId = tagged.associateBy { it.trip.id }
        (text.keys + near.keys.filter { it in byId }).distinct().mapNotNull { id ->
            val t = byId[id] ?: return@mapNotNull null
            val score = (text[id]?.score ?: 0.0) + (near[id]?.let { 1.0 + 2.0 * (1 - it.metres / radius) } ?: 0.0)
            Triple(SearchRow(t, text[id]?.why, near[id]), score, t.trip.startTime)
        }.sortedWith(compareByDescending<Triple<SearchRow, Double, Long>> { it.second }.thenByDescending { it.third }).map { it.first }
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private var tracks: List<com.canis.hejje.domain.TripTrack>? = null

    /** Looks the typed text up on the map (only the text and the area of the drives are sent). */
    fun searchMap() {
        val text = filter.value.query.trim()
        if (text.length < 2) return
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
        return m.copy(near = com.canis.hejje.domain.TripNear.find(hit.target, all, m.radius))
    }

    fun startRecording() = container.controller.manualStart()

    fun stopRecording() = container.controller.manualStop()
}

/** The newest drive's end, named, if the parked car is still within [PARKED_NEAR_M] of it. */
internal fun parkedPlace(newest: com.canis.hejje.data.db.TripEntity?, settings: SettingsData): String? {
    val lat = settings.parkedLat ?: return null
    val lon = settings.parkedLon ?: return null
    if (newest == null || Geo.distance(newest.endLat, newest.endLon, lat, lon) > PARKED_NEAR_M) return null
    return newest.endPlace?.substringBefore(", ")
}

private const val PARKED_NEAR_M = 300.0
