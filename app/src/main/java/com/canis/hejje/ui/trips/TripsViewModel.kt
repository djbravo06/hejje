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
        val shown = trips.filter { t -> f.tag == null || t.tags.any { it.name == f.tag } }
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

    fun startRecording() = container.controller.manualStart()

    fun stopRecording() = container.controller.manualStop()

    /** The vehicle of the drive being recorded, and whether you are a passenger. */
    fun setLiveVehicle(vehicleId: Long, passenger: Boolean) {
        container.controller.setTripVehicle(vehicleId)
        container.controller.setTripPassenger(passenger)
    }
}

/** The newest drive's end, named, if the parked car is still within [PARKED_NEAR_M] of it. */
internal fun parkedPlace(newest: com.canis.hejje.data.db.TripEntity?, settings: SettingsData): String? {
    val lat = settings.parkedLat ?: return null
    val lon = settings.parkedLon ?: return null
    if (newest == null || Geo.distance(newest.endLat, newest.endLon, lat, lon) > PARKED_NEAR_M) return null
    return newest.endPlace?.substringBefore(", ")
}

private const val PARKED_NEAR_M = 300.0
