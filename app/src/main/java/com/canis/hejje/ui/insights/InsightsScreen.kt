package com.canis.hejje.ui.insights

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.FilterChip
import com.canis.hejje.ui.components.label
import com.canis.hejje.ui.components.VehicleIcon
import com.canis.hejje.domain.Garage
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.canis.hejje.AppContainer
import com.canis.hejje.R
import com.canis.hejje.data.SettingsData
import com.canis.hejje.data.db.TripWithTags
import com.canis.hejje.data.toPlace
import com.canis.hejje.domain.Formatter
import com.canis.hejje.domain.Insights
import com.canis.hejje.domain.Period
import com.canis.hejje.domain.PeriodInsights
import com.canis.hejje.domain.PeriodKind
import com.canis.hejje.domain.Periods
import com.canis.hejje.domain.Places
import com.canis.hejje.domain.Geo
import com.canis.hejje.domain.NamedPlace
import com.canis.hejje.domain.SegmentFinder
import com.canis.hejje.domain.Stretches
import com.canis.hejje.domain.TripSummary
import com.canis.hejje.obd.ObdStats
import com.canis.hejje.ui.ObdFormat
import com.canis.hejje.ui.components.BandBars
import com.canis.hejje.ui.components.EmptyState
import com.canis.hejje.ui.components.Heatmap
import com.canis.hejje.ui.components.HeatmapKey
import com.canis.hejje.ui.components.HejjeCard
import com.canis.hejje.ui.components.HejjeIcons
import com.canis.hejje.ui.components.HejjeTopBar
import com.canis.hejje.ui.components.InfoTitle
import com.canis.hejje.ui.components.ScreenPadding
import com.canis.hejje.ui.components.SectionTitle
import com.canis.hejje.ui.components.StatRow
import com.canis.hejje.ui.components.StatTile
import com.canis.hejje.ui.components.countUp
import com.canis.hejje.ui.components.rememberHaptics
import com.canis.hejje.ui.detail.cruisingText
import com.canis.hejje.ui.detail.twistLabel
import com.canis.hejje.ui.hejjeViewModel
import com.canis.hejje.ui.rememberFormatter
import com.canis.hejje.ui.theme.LocalPalette
import com.canis.hejje.ui.trips.TripCard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

data class InsightsState(
    val loading: Boolean = true,
    val summaries: List<TripSummary> = emptyList(),
    val trips: List<TripWithTags> = emptyList(),
    val settings: SettingsData = SettingsData(),
    val today: LocalDate = LocalDate.now(),
    val daily: Map<LocalDate, Double> = emptyMap(),
    /** RPM bands of each trip the OBD adapter saw. */
    val rpm: Map<Long, TripRpm> = emptyMap(),
    /** What the engine remembers of each drive the OBD adapter saw. */
    val engine: Map<Long, com.canis.hejje.engine.EngineTrip> = emptyMap(),
)

/** A trip's time in each RPM band, and the band edges (from its vehicle's highest RPM). */
class TripRpm(val edges: IntArray, val ms: LongArray)

internal const val WHO_MINE = "mine"
internal const val WHO_PASSENGER = "passenger"

/** Only the drives [who] picks: "mine" (not as a passenger), "passenger", or "v<id>" for one vehicle. */
internal fun InsightsState.only(who: String): InsightsState {
    val pick: (TripSummary) -> Boolean = when {
        who == WHO_PASSENGER -> { t -> t.passenger }
        who.startsWith("v") -> { t -> !t.passenger && t.vehicleId == who.drop(1).toLongOrNull() }
        else -> { t -> !t.passenger }
    }
    val kept = summaries.filter(pick)
    if (kept.size == summaries.size) return this
    val ids = kept.mapTo(HashSet()) { it.id }
    val zone = ZoneId.systemDefault()
    return copy(
        summaries = kept, trips = trips.filter { it.trip.id in ids },
        daily = kept.groupBy { Insights.dayOf(it.start, zone) }.mapValues { (_, l) -> l.sumOf { it.distanceM } },
    )
}

/** My vehicles · each vehicle · Passenger. Hidden while there is only one vehicle and no passenger trips. */
@Composable
private fun WhoChips(all: InsightsState, who: String, onPick: (String) -> Unit) {
    val used = all.summaries.filter { !it.passenger }.map { it.vehicleId }.toSet()
    val vehicles = all.settings.vehicles.filter { it.id in used || (!it.archived && all.settings.vehicles.count { v -> !v.archived } > 1) }
    val anyPassenger = all.summaries.any { it.passenger }
    val anyUnset = com.canis.hejje.domain.Vehicle.UNSET_ID in used
    if (vehicles.size <= 1 && !anyPassenger && !anyUnset) return
    val palette = LocalPalette.current
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = ScreenPadding).padding(top = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        @Composable
        fun chip(key: String, text: String, icon: (@Composable () -> Unit)?) = FilterChip(
            selected = who == key, onClick = { onPick(key) }, label = { Text(text) }, leadingIcon = icon,
            colors = FilterChipDefaults.filterChipColors(selectedContainerColor = palette.accent.copy(alpha = 0.16f)),
        )
        chip(WHO_MINE, stringResource(R.string.filter_my_vehicles), null)
        if (vehicles.size > 1) vehicles.forEach { v -> chip("v${v.id}", v.label()) { VehicleIcon(v.kind, size = 18.dp) } }
        if (anyUnset) chip("v${com.canis.hejje.domain.Vehicle.UNSET_ID}", stringResource(R.string.vehicle_not_set)) {
            Icon(HejjeIcons.Unknown, null, Modifier.size(18.dp), tint = palette.accent)
        }
        if (anyPassenger) chip(WHO_PASSENGER, stringResource(R.string.passenger)) { VehicleIcon(com.canis.hejje.domain.VehicleKind.CAR, passenger = true, size = 18.dp) }
    }
}

/** A saved segment and how long it usually takes. */
data class SavedSegment(val id: Long, val name: String, val drives: Int, val typicalMs: Long?, val bestMs: Long?)

/** A segment found in the drives, not saved yet: its two points, the places at its ends (if known) and its number. */
class FoundRow(val points: DoubleArray, val from: String?, val to: String?, val number: Int, val drives: Int, val typicalMs: Long, val bestMs: Long)

/** "Koramangala → Electronic City", "From Home", "To Office", "Around Koramangala" or "Segment 2". */
@Composable
fun FoundRow.title(): String = when {
    from != null && to != null -> if (from == to) stringResource(R.string.segment_around, from) else stringResource(R.string.segment_from_to, from, to)
    from != null -> stringResource(R.string.segment_from, from)
    to != null -> stringResource(R.string.segment_to, to)
    else -> stringResource(R.string.segment_untitled, number)
}

class InsightsViewModel(private val container: AppContainer) : ViewModel() {
    /** The one-time note that distances now follow the roads has been read. */
    fun roadsNoteSeen() { viewModelScope.launch { container.settings.update { it.copy(roadsNote = 2) } } }

    /** RPM bands of each trip that has OBD data, worked out from its stored segments once. */
    private val rpm = MutableStateFlow<Map<Long, TripRpm>>(emptyMap())
    private val engine = MutableStateFlow<Map<Long, com.canis.hejje.engine.EngineTrip>>(emptyMap())

    init {
        viewModelScope.launch(Dispatchers.Default) {
            // Each trip's RPM readings are checked against its own car's highest RPM; when one changes, all are worked out again.
            var limits: Map<Long, Pair<Float, Float>>? = null
            combine(container.trips.trips, container.settings.data) { trips, settings -> trips to settings }.collect { (trips, settings) ->
                val now = settings.vehicles.associate { it.id to settings.car(it.id).let { c -> c.rpmLimit to c.rpmTop } }
                if (now != limits) {
                    limits = now
                    rpm.value = emptyMap()
                    engine.value = emptyMap()
                }
                val done = rpm.value
                val doneEngine = engine.value
                val add = HashMap<Long, TripRpm>()
                val addEngine = HashMap<Long, com.canis.hejje.engine.EngineTrip>()
                for (t in trips) {
                    if ((t.trip.id in done && t.trip.id in doneEngine) || (t.trip.obdShare ?: 0.0) <= 0.0) continue
                    val car = settings.car(t.trip.vehicleId)
                    val edges = ObdStats.rpmEdges(car.rpmTop)
                    val segs = container.trips.segments(t.trip.id)
                    ObdStats.rpmBands(segs, car.rpmLimit, edges)?.let { add[t.trip.id] = TripRpm(edges, it) }
                    com.canis.hejje.engine.EngineTrip.of(segs, ObdStats.compute(segs, car.rpmLimit, car.rpmTop), car.maxRpm)?.let { addEngine[t.trip.id] = it }
                }
                if (add.isNotEmpty()) rpm.value = done + add
                if (addEngine.isNotEmpty()) engine.value = doneEngine + addEngine
            }
        }
    }

    val state: StateFlow<InsightsState> = combine(container.trips.trips, container.settings.data, container.db.zones().observe(), rpm, engine) { trips, settings, zones, rpmBands, engines ->
        val places = zones.map { it.toPlace() }
        val zone = ZoneId.systemDefault()
        val summaries = trips.map { t ->
            val e = t.trip
            TripSummary(
                e.id, e.startTime, e.endTime, e.distanceM, e.movingMs, e.maxSpeed,
                Places.placeAt(e.endLat, e.endLon, places)?.name ?: e.endPlace, t.tags.map { it.name }, e.circuity, e.twistiness,
                altMax = e.altMax, nightShare = e.nightShare, idleMs = e.idleMs,
                bandsMs = e.bands.split(',').map { it.trim().toLongOrNull() ?: 0L }, cruising = e.cruising, hardEvents = e.hardBrakes + e.hardAccels,
                vehicleId = Garage.of(settings.vehicles, e.vehicleId).id, kind = settings.vehicle(e.vehicleId).kind, passenger = e.passenger,
            )
        }
        InsightsState(
            false, summaries, trips, settings, LocalDate.now(zone),
            summaries.groupBy { Insights.dayOf(it.start, zone) }.mapValues { (_, l) -> l.sumOf { it.distanceM } }, rpmBands, engines,
        )
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), InsightsState())

    /** Saved segments, each with its usual and best time over every drive that went through it. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val segments: StateFlow<List<SavedSegment>> = combine(container.db.roadSegments().observe(), container.trips.trips) { saved, _ -> saved }
        .mapLatest { saved ->
            if (saved.isEmpty()) return@mapLatest emptyList()
            val tracks = container.trips.tracks()
            saved.map { s ->
                val summary = Stretches.summarize(Stretches.find(s.aLat, s.aLon, s.bLat, s.bLon, tracks))
                SavedSegment(s.id, s.name, summary?.passes?.size ?: 0, summary?.typicalMs, summary?.fastest?.durationMs)
            }
        }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** The stretches driven most, found on the phone: first named from saved places and names already known, then looked up. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val found: StateFlow<List<FoundRow>> = combine(container.db.roadSegments().observe(), container.trips.trips) { saved, _ -> saved }
        .transformLatest { saved ->
            val tracks = container.trips.tracks()
            val segments = SegmentFinder.find(tracks, saved.map { doubleArrayOf(it.aLat, it.aLon, it.bLat, it.bLon) })
            if (segments.isEmpty()) { emit(emptyList()); return@transformLatest }
            val places = container.db.zones().all().map { it.toPlace() }
            suspend fun rows(lookUp: Boolean) = segments.mapIndexed { i, s ->
                suspend fun name(lat: Double, lon: Double): String? = nearestPlace(lat, lon, places)
                    ?: runCatching { if (lookUp) container.places.name(lat, lon) else container.places.cached(lat, lon) }.getOrNull()?.substringBefore(", ")
                FoundRow(
                    doubleArrayOf(s.aLat, s.aLon, s.bLat, s.bLon), name(s.aLat, s.aLon), name(s.bLat, s.bLon), i + 1,
                    s.summary.passes.size, s.summary.typicalMs, s.summary.fastest.durationMs,
                )
            }
            emit(rows(lookUp = false))
            emit(rows(lookUp = true))
        }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** A saved place at or near this end (within [NAME_NEAR_M]), nearest first. */
    private fun nearestPlace(lat: Double, lon: Double, places: List<NamedPlace>): String? =
        places.map { it to Geo.distance(lat, lon, it.lat, it.lon) }
            .filter { (p, d) -> d <= maxOf(p.radiusM, NAME_NEAR_M) }
            .minByOrNull { it.second }?.first?.name
}

private const val NAME_NEAR_M = 500.0

@Composable
fun InsightsScreen(onTrip: (Long) -> Unit, onNewSegment: () -> Unit = {}, onSegment: (Long) -> Unit = {}, onFound: (points: DoubleArray, name: String) -> Unit = { _, _ -> }) {
    val vm = hejjeViewModel { InsightsViewModel(it) }
    val all by vm.state.collectAsStateWithLifecycle()
    // Whose drives: yours in every vehicle (the default), one vehicle, or the ones you were a passenger on.
    var who by rememberSaveable { mutableStateOf(WHO_MINE) }
    val state = remember(all, who) { all.only(who) }
    val segments by vm.segments.collectAsStateWithLifecycle()
    val found by vm.found.collectAsStateWithLifecycle()
    val f = rememberFormatter(state.settings.miles)
    val haptics = rememberHaptics()
    var kind by rememberSaveable { mutableStateOf(PeriodKind.WEEK) }
    var back by rememberSaveable { mutableIntStateOf(0) }
    // One list of trips open at a time: a bar, a calendar day, a place or a tag.
    var open by rememberSaveable { mutableStateOf<String?>(null) }

    Column(Modifier.fillMaxSize()) {
        HejjeTopBar(stringResource(R.string.tab_insights))
        if (all.summaries.isEmpty()) {
            if (!all.loading) EmptyState(stringResource(R.string.insights_empty))
            return@Column
        }
        val zone = ZoneId.systemDefault()
        val first = remember(state.daily) { state.daily.keys.minOrNull() }
        val period = Period.of(kind, state.today, back, first)
        val data = remember(state.summaries, period, state.today) { Periods.compute(state.summaries, period, state.today, zone) }
        val oldest = first ?: state.today
        val canGoBack = kind != PeriodKind.ALL && Period.of(kind, state.today, back + 1, first).to >= oldest
        fun tripsOf(ids: Collection<Long>) = state.trips.filter { it.trip.id in ids }
        fun toggle(key: String) { haptics.tick(); open = if (open == key) null else key }

        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
            item(key = "who") { WhoChips(all, who) { haptics.tick(); who = it; open = null } }
            item(key = "period") {
                PeriodPicker(
                    kind, period, state.today, canGoBack,
                    onKind = { haptics.tick(); kind = it; back = 0; open = null },
                    onBack = { haptics.tick(); back++; open = null },
                    onForward = { haptics.tick(); back--; open = null },
                )
            }
            if (state.settings.roadsNote == 1 && state.settings.followRoads) item(key = "roads-note") {
                Row(
                    Modifier.padding(horizontal = ScreenPadding).padding(bottom = 8.dp).fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(R.string.insights_roads_note), Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    IconButton(onClick = { haptics.tick(); vm.roadsNoteSeen() }) {
                        Icon(HejjeIcons.Close, stringResource(R.string.action_dismiss))
                    }
                }
            }
            item(key = "overview") {
                Column(Modifier.padding(horizontal = ScreenPadding)) {
                    HejjeCard(Modifier.fillMaxWidth()) {
                        Text(f.distanceValue(countUp(data.totals.distanceM.toFloat()).toDouble()) + " " + f.distanceUnit, style = MaterialTheme.typography.displaySmall)
                        compareLine(data, state.today)?.let {
                            Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        StatRow {
                            val small = MaterialTheme.typography.titleMedium
                            StatTile(stringResource(R.string.insights_trips), data.totals.trips.toString(), Modifier.weight(1f), small)
                            StatTile(stringResource(R.string.stat_moving), f.duration(data.totals.movingMs), Modifier.weight(1f), small)
                            StatTile(
                                stringResource(R.string.insights_per_trip), f.distance(if (data.totals.trips > 0) data.totals.distanceM / data.totals.trips else 0.0),
                                Modifier.weight(1f), small,
                            )
                        }
                        if (data.buckets.size > 1 && data.totals.trips > 0) {
                            val picked = open?.removePrefix("bar:")?.toIntOrNull()?.takeIf { open!!.startsWith("bar:") }
                            PeriodBars(data, picked, f) { toggle("bar:$it") }
                        }
                    }
                    val picked = open?.takeIf { it.startsWith("bar:") }?.removePrefix("bar:")?.toIntOrNull()
                    data.buckets.getOrNull(picked ?: -1)?.let { b ->
                        TripList(
                            bucketLabel(b.from, b.to, data, state.today, f) + "  ·  " + f.distance(b.distanceM),
                            state.trips.filter { Insights.dayOf(it.trip.startTime, zone).let { d -> d >= b.from && d <= b.to } }, f, onTrip,
                        )
                    }
                }
            }
            if (data.totals.trips > 0) {
                item(key = "highlights") {
                    Column(Modifier.padding(horizontal = ScreenPadding)) {
                        SectionTitle(stringResource(R.string.insights_records))
                        StatRow {
                            Highlight(stringResource(R.string.insights_longest_trip), data.longest?.let { f.distance(it.distanceM) }, data.longest?.id, onTrip, Modifier.weight(1f))
                            Highlight(stringResource(R.string.insights_top_speed), data.topSpeed?.let { f.speed(it.maxSpeed) }, data.topSpeed?.id, onTrip, Modifier.weight(1f))
                        }
                        StatRow {
                            Highlight(stringResource(R.string.stat_alt_max), data.highest?.altMax?.let { f.height(it) }, data.highest?.id, onTrip, Modifier.weight(1f))
                            val streak = pluralStringResource(R.plurals.day_count, data.longestStreak, data.longestStreak) +
                                if (data.currentStreak > 0) "  ·  " + stringResource(R.string.streak_now, data.currentStreak) else ""
                            StatTile(stringResource(R.string.insights_longest_streak), streak, Modifier.weight(1f).padding(vertical = 6.dp))
                        }
                    }
                }
            }
            item(key = "when") {
                Column {
                    InfoTitle(stringResource(R.string.insights_when), stringResource(R.string.when_note), Modifier.padding(horizontal = ScreenPadding))
                    val pickedDay = open?.takeIf { it.startsWith("day:") }?.removePrefix("day:")?.let(LocalDate::parse)
                    val none = stringResource(R.string.insights_day_none)
                    Heatmap(
                        state.daily, state.today, pickedDay,
                        onDay = { toggle("day:$it") },
                        dayDescription = { day, distance -> f.dayLabel(day, state.today) + ", " + if (distance > 0) f.distance(distance) else none },
                        range = period.from..period.to,
                    )
                    HeatmapKey(Modifier.padding(horizontal = ScreenPadding).padding(top = 8.dp))
                    if (pickedDay != null) {
                        val dayTrips = state.trips.filter { Insights.dayOf(it.trip.startTime, zone) == pickedDay }
                        Box(Modifier.padding(horizontal = ScreenPadding)) {
                            TripList(f.dayLabel(pickedDay, state.today) + "  ·  " + if (dayTrips.isEmpty()) none else f.distance(dayTrips.sumOf { it.trip.distanceM }), dayTrips, f, onTrip)
                        }
                    }
                    if (data.totals.trips > 0) {
                        StatRow(Modifier.padding(horizontal = ScreenPadding)) {
                            StatTile(stringResource(R.string.stat_night), stringResource(R.string.percent, (data.nightShare * 100).roundToInt()), Modifier.weight(1f))
                            StatTile(stringResource(R.string.stat_rush), stringResource(R.string.percent, (data.rushShare * 100).roundToInt()), Modifier.weight(1f))
                        }
                    }
                }
            }
            if (data.totals.trips > 0) {
                item(key = "how") {
                    Column(Modifier.padding(horizontal = ScreenPadding)) {
                        InfoTitle(stringResource(R.string.insights_how), stringResource(R.string.cruising_note))
                        StatRow {
                            StatTile(stringResource(R.string.stat_idle), f.duration(data.idleMs), Modifier.weight(1f))
                            StatTile(stringResource(R.string.stat_cruising), cruisingText(data.cruising, f), Modifier.weight(1f))
                        }
                        StatRow {
                            val per = if (f.miles) data.hardPer100Km * 1.609344f else data.hardPer100Km
                            StatTile(
                                stringResource(R.string.stat_hard_per_100, f.distanceUnit),
                                if (per.isNaN()) "–" else String.format(LocalConfiguration.current.locales[0], "%.1f", per), Modifier.weight(1f),
                            )
                            Spacer(Modifier.weight(1f))
                        }
                        Text(stringResource(R.string.detail_speed_bands), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 12.dp, bottom = 6.dp))
                        BandBars(data.bandsMs.toList(), f, label = { "${f.band(it, data.bandsKind)} ${f.speedUnit}" })
                        val ids = state.summaries.filter { Insights.dayOf(it.start, zone) in period }.map { it.id }
                        val rpms = ids.mapNotNull { state.rpm[it] }
                        if (rpms.isNotEmpty()) {
                            val sum = LongArray(ObdStats.RPM_BAND_COUNT) { i -> rpms.sumOf { it.ms[i] } }
                            // One vehicle's bands read in rpm; several vehicles' as shares of each one's highest RPM.
                            val edges = rpms.map { it.edges.toList() }.distinct().singleOrNull()?.toIntArray()
                            if (sum.sum() > 0) {
                                Text(stringResource(if (edges != null) R.string.insights_rpm_bands else R.string.insights_rpm_bands_share), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 16.dp, bottom = 6.dp))
                                BandBars(sum.toList(), f, label = { i -> if (edges != null) ObdFormat.rpmBand(i, edges) else ObdFormat.rpmShareBand(i) })
                            }
                        }
                    }
                }
                item(key = "where") {
                    Column(Modifier.padding(horizontal = ScreenPadding)) {
                        SectionTitle(stringResource(R.string.insights_where))
                        if (data.places.isNotEmpty()) {
                            Text(stringResource(R.string.insights_places), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 4.dp))
                            val top = data.places.maxOf { it.ids.size }
                            data.places.forEach { g ->
                                BarRow(g.name, pluralStringResource(R.plurals.trip_count, g.ids.size, g.ids.size), g.ids.size.toFloat() / top, open == "place:${g.name}") { toggle("place:${g.name}") }
                                if (open == "place:${g.name}") TripList(null, tripsOf(g.ids), f, onTrip)
                            }
                        }
                        if (data.tags.isNotEmpty()) {
                            Text(stringResource(R.string.insights_tags), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 16.dp, bottom = 4.dp))
                            val top = max(1.0, data.tags.maxOf { it.distanceM })
                            data.tags.forEach { g ->
                                BarRow(
                                    g.name, pluralStringResource(R.plurals.trip_count, g.ids.size, g.ids.size) + "  ·  " + f.distance(g.distanceM),
                                    (g.distanceM / top).toFloat(), open == "tag:${g.name}",
                                ) { toggle("tag:${g.name}") }
                                if (open == "tag:${g.name}") TripList(null, tripsOf(g.ids), f, onTrip)
                            }
                        }
                        if (data.circuity != null || data.mostWinding != null) {
                            StatRow(Modifier.padding(top = 8.dp)) {
                                StatTile(
                                    stringResource(R.string.stat_vs_straight),
                                    data.circuity?.let { stringResource(R.string.times_value, String.format(LocalConfiguration.current.locales[0], "%.1f", it)) } ?: "–",
                                    Modifier.weight(1f),
                                )
                                val winding = data.mostWinding?.twistiness?.let { stringResource(twistLabel(it)) }
                                if (winding != null) StatTile(stringResource(R.string.insights_most_winding), winding, Modifier.weight(1f)) else Spacer(Modifier.weight(1f))
                            }
                            val w = data.mostWinding?.let { m -> state.trips.firstOrNull { it.trip.id == m.id } }
                            if (w != null) TripCard(w, f, Modifier.padding(top = 4.dp)) { onTrip(w.trip.id) }
                        }
                    }
                }
            }
            item(key = "segments") {
                Column(Modifier.padding(horizontal = ScreenPadding)) {
                    SectionTitle(stringResource(R.string.segments_title))
                    if (segments.isEmpty() && found.isEmpty()) {
                        Text(stringResource(R.string.segments_empty), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    segments.forEach { s -> SegmentRow(s.name, s.drives, s.typicalMs, s.bestMs, f) { haptics.tick(); onSegment(s.id) } }
                    if (found.isNotEmpty()) {
                        Text(
                            stringResource(R.string.segments_found), style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = if (segments.isEmpty()) 0.dp else 12.dp, bottom = 2.dp),
                        )
                        found.forEach { s ->
                            val title = s.title()
                            SegmentRow(title, s.drives, s.typicalMs, s.bestMs, f) { haptics.tick(); onFound(s.points, title) }
                        }
                    }
                    OutlinedButton(onClick = { haptics.tick(); onNewSegment() }, modifier = Modifier.padding(top = 10.dp).heightIn(min = 48.dp)) {
                        Icon(HejjeIcons.Plus, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.segments_new))
                    }
                }
            }
            // The engine rests at the very end, only for periods it rode along in (OBD drives, not as a passenger).
            if (state.settings.showEngine && state.settings.obdEnabled && kind != PeriodKind.ALL) {
                fun seen(p: Period) = com.canis.hejje.engine.EnginePeriod.of(
                    state.summaries.filter { !it.passenger && Insights.dayOf(it.start, zone) in p }.mapNotNull { state.engine[it.id] },
                )
                val now = seen(period)
                if (now != null) item(key = "engine") {
                    val before = remember(state.summaries, state.engine, period) { seen(Period.of(kind, state.today, back + 1, first)) }
                    val context = androidx.compose.ui.platform.LocalContext.current
                    val lines = remember(now, before, f) { com.canis.hejje.engine.EngineVoice.period(context, now, before, f) }
                    val mood = com.canis.hejje.engine.Lane.entries.maxByOrNull { now.laneMs[it.ordinal] }?.takeIf { now.laneMs[it.ordinal] > 0 }
                    com.canis.hejje.ui.engine.EngineRest(mood, lines, Modifier.padding(horizontal = ScreenPadding), if (before != null && before.total > 0) R.string.engine_moods_period else R.string.engine_moods_now) {
                        com.canis.hejje.ui.engine.MoodShares(now, before)
                    }
                }
            }
        }
    }
}

/** Week / Month / Year / All, and ‹ › to step to earlier periods. */
@Composable
private fun PeriodPicker(
    kind: PeriodKind, period: Period, today: LocalDate, canGoBack: Boolean,
    onKind: (PeriodKind) -> Unit, onBack: () -> Unit, onForward: () -> Unit,
) {
    Column(Modifier.padding(horizontal = ScreenPadding)) {
        val labels = listOf(R.string.period_week, R.string.period_month, R.string.period_year, R.string.period_all)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            PeriodKind.entries.forEachIndexed { i, k ->
                SegmentedButton(
                    selected = k == kind, onClick = { onKind(k) }, shape = SegmentedButtonDefaults.itemShape(i, PeriodKind.entries.size),
                    colors = SegmentedButtonDefaults.colors(
                        activeContainerColor = MaterialTheme.colorScheme.primaryContainer, activeContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    ),
                    icon = {},
                ) { Text(stringResource(labels[i]), maxLines = 1) }
            }
        }
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            val stepper = kind != PeriodKind.ALL
            IconButton(onClick = onBack, enabled = stepper && canGoBack, modifier = Modifier.graphicsLayer { alpha = if (stepper) 1f else 0f }) {
                Icon(HejjeIcons.ChevronRight, stringResource(R.string.period_earlier), Modifier.graphicsLayer { rotationZ = 180f })
            }
            Text(
                periodLabel(period, today), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onForward, enabled = stepper && period.back > 0, modifier = Modifier.graphicsLayer { alpha = if (stepper) 1f else 0f }) {
                Icon(HejjeIcons.ChevronRight, stringResource(R.string.period_later))
            }
        }
    }
}

@Composable
private fun periodLabel(p: Period, today: LocalDate): String {
    val locale = LocalConfiguration.current.locales[0]
    return when (p.kind) {
        PeriodKind.WEEK -> when (p.back) {
            0 -> stringResource(R.string.this_week)
            1 -> stringResource(R.string.period_last_week)
            else -> range(p.from, p.to, locale)
        }
        PeriodKind.MONTH -> p.from.format(DateTimeFormatter.ofPattern(if (p.from.year == today.year) "LLLL" else "LLLL yyyy", locale))
        PeriodKind.YEAR -> p.from.year.toString()
        PeriodKind.ALL -> stringResource(R.string.period_since, p.from.format(DateTimeFormatter.ofPattern("MMM yyyy", locale)))
    }
}

private fun range(a: LocalDate, b: LocalDate, locale: java.util.Locale): String =
    if (a.month == b.month) "${a.dayOfMonth} – ${b.dayOfMonth} ${b.month.getDisplayName(TextStyle.SHORT, locale)}"
    else "${a.dayOfMonth} ${a.month.getDisplayName(TextStyle.SHORT, locale)} – ${b.dayOfMonth} ${b.month.getDisplayName(TextStyle.SHORT, locale)}"

/** "18% more than last week", fair while a period is still running: compared up to the same day. */
@Composable
private fun compareLine(d: PeriodInsights, today: LocalDate): String? {
    val prev = d.previous ?: return null
    if (prev.distanceM <= 0 || d.totals.distanceM <= 0) return null
    val locale = LocalConfiguration.current.locales[0]
    val running = today in d.period
    val before = when (d.period.kind) {
        PeriodKind.WEEK -> if (d.period.back == 0) stringResource(if (running) R.string.prev_week_so_far else R.string.prev_week) else stringResource(R.string.prev_week_before)
        PeriodKind.MONTH -> d.period.from.minusMonths(1).month.getDisplayName(TextStyle.FULL_STANDALONE, locale).let { if (running) stringResource(R.string.prev_so_far, it) else it }
        PeriodKind.YEAR -> (d.period.from.year - 1).toString().let { if (running) stringResource(R.string.prev_so_far, it) else it }
        PeriodKind.ALL -> return null
    }
    val change = (d.totals.distanceM - prev.distanceM) / prev.distanceM
    val pct = abs(change * 100).roundToInt()
    return when {
        pct < 5 -> stringResource(R.string.cmp_same, before)
        change > 0 -> stringResource(R.string.cmp_more, pct, before)
        else -> stringResource(R.string.cmp_less, pct, before)
    }
}

@Composable
private fun bucketLabel(from: LocalDate, to: LocalDate, d: PeriodInsights, today: LocalDate, f: Formatter): String {
    val locale = LocalConfiguration.current.locales[0]
    return when {
        from == to -> f.dayLabel(from, today)
        d.buckets.size <= 12 && from.year == to.year && from.dayOfMonth == 1 && to == from.plusMonths(1).minusDays(1) ->
            from.format(DateTimeFormatter.ofPattern("LLLL yyyy", locale))
        else -> from.year.toString()
    }
}

/** The period's distance as bars: days of a week or month, months of a year, years of all time. */
@Composable
private fun PeriodBars(d: PeriodInsights, picked: Int?, f: Formatter, onPick: (Int) -> Unit) {
    val palette = LocalPalette.current
    val track = MaterialTheme.colorScheme.surfaceContainerHigh
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val locale = LocalConfiguration.current.locales[0]
    val peak = d.buckets.maxOf { it.distanceM }.coerceAtLeast(1.0)
    val n = d.buckets.size
    val description = stringResource(R.string.insights_bars_description, f.distance(peak))
    Spacer(Modifier.height(8.dp))
    Canvas(
        Modifier.fillMaxWidth().height(96.dp).semantics { contentDescription = description }
            .pointerInput(n) { detectTapGestures { o -> onPick((o.x / size.width * n).toInt().coerceIn(0, n - 1)) } },
    ) {
        val slot = size.width / n
        val w = (slot * 0.62f).coerceAtMost(28.dp.toPx())
        d.buckets.forEachIndexed { i, b ->
            val x = slot * i + (slot - w) / 2
            val h = (size.height * (b.distanceM / peak)).toFloat().coerceAtLeast(if (b.distanceM > 0) 3.dp.toPx() else 0f)
            drawRoundRect(track, Offset(x, 0f), Size(w, size.height), CornerRadius(w / 4))
            if (h > 0) drawRoundRect(if (picked == null || picked == i) palette.accent else palette.accent.copy(alpha = 0.35f), Offset(x, size.height - h), Size(w, h), CornerRadius(w / 4))
        }
    }
    Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
        d.buckets.forEachIndexed { i, b ->
            val label = when {
                d.period.kind == PeriodKind.WEEK -> b.from.dayOfWeek.getDisplayName(TextStyle.SHORT, locale)
                d.period.kind == PeriodKind.MONTH -> if ((b.from.dayOfMonth - 1) % 7 == 0) b.from.dayOfMonth.toString() else ""
                b.from.year == b.to.year && b.to == b.from.plusYears(1).minusDays(1) -> if (n <= 6 || i % 2 == 0) b.from.year.toString() else ""
                else -> if (n <= 12) b.from.month.getDisplayName(TextStyle.SHORT, locale).take(3) else ""
            }
            Text(label, style = MaterialTheme.typography.labelSmall, color = muted, maxLines = 1, softWrap = false, textAlign = TextAlign.Center, modifier = Modifier.weight(1f))
        }
    }
}

@Composable
private fun Highlight(label: String, value: String?, tripId: Long?, onTrip: (Long) -> Unit, modifier: Modifier) {
    val m = if (tripId != null) modifier.clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button) { onTrip(tripId) } else modifier
    StatTile(label, value ?: "–", m.padding(vertical = 6.dp))
}

@Composable
private fun TripList(title: String?, trips: List<TripWithTags>, f: Formatter, onTrip: (Long) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 6.dp)) {
        if (title != null) Text(title, style = MaterialTheme.typography.titleSmall)
        trips.forEach { t -> TripCard(t, f, Modifier.padding(top = 8.dp)) { onTrip(t.trip.id) } }
    }
}

@Composable
private fun SegmentRow(name: String, drives: Int, typicalMs: Long?, bestMs: Long?, f: Formatter, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(onClick = onClick).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.bodyLarge, maxLines = 1)
            Text(
                pluralStringResource(R.plurals.stretch_drives, drives, drives) +
                    (typicalMs?.let { "  ·  " + stringResource(R.string.segment_usual, f.duration(it)) } ?: ""),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        bestMs?.let { Text(stringResource(R.string.segment_best, f.duration(it)), style = MaterialTheme.typography.labelMedium, color = LocalPalette.current.accentText) }
        Icon(HejjeIcons.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 8.dp))
    }
}

@Composable
private fun BarRow(title: String, value: String, share: Float, expanded: Boolean, onClick: () -> Unit) {
    val track = MaterialTheme.colorScheme.surfaceContainerHigh
    val color = LocalPalette.current.accentShade(0.3f + 0.7f * share)
    Column(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).padding(vertical = 8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f), maxLines = 1)
            Text(value, style = MaterialTheme.typography.bodyMedium, color = if (expanded) LocalPalette.current.accentText else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(
            Modifier.padding(top = 6.dp).fillMaxWidth().height(8.dp).drawBehind {
                val r = CornerRadius(size.height / 2)
                drawRoundRect(track, cornerRadius = r)
                drawRoundRect(color, size = Size(max(size.height, size.width * share.coerceIn(0f, 1f)), size.height), cornerRadius = r)
            },
        )
    }
}
