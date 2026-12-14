package com.canis.hejje.ui.stretch

import com.canis.hejje.data.db.RoadSegmentEntity
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.canis.hejje.AppContainer
import com.canis.hejje.R
import com.canis.hejje.domain.Geo
import com.canis.hejje.domain.PrivacyZones
import com.canis.hejje.domain.StretchSummary
import com.canis.hejje.domain.Stretches
import com.canis.hejje.domain.TripTrack
import com.canis.hejje.domain.Zone
import com.canis.hejje.ui.map.MapRoute
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class StretchState(
    val loading: Boolean = true,
    /** Every drive, drawn faintly so the roads you use show up. */
    val lines: List<MapRoute> = emptyList(),
    /** What the map frames first: the trip it was opened from, or the latest drives. */
    val frame: List<MapRoute> = emptyList(),
    val a: Pair<Double, Double>? = null,
    val b: Pair<Double, Double>? = null,
    val summary: StretchSummary? = null,
    val searching: Boolean = false,
    /** A short message for the last tap, e.g. that it was not on a road you drove. */
    val message: Int? = null,
    val fromTrip: Long? = null,
    /** Part of one trip: when the trip starts and ends (epoch ms), the range the part can be fine-tuned in. */
    val span: Pair<Long, Long>? = null,
    /** The range the fine-tune slider covers: the picked part with room either side, within the trip. */
    val window: Pair<Long, Long>? = null,
    /** A segment of one trip: every drive, of any trip, through the same two points. */
    val others: StretchSummary? = null,
    val othersSearching: Boolean = false,
    /** The saved segment these points belong to, if saved. */
    val savedId: Long? = null,
)

/**
 * Pick a start and an end on roads you drove; every drive from the first to the second is compared.
 * With [onlyTrip], only the trip [fromTrip] is used (choosing a part of one trip), and the two
 * points may be tapped in either order.
 */
class StretchViewModel(
    private val container: AppContainer, fromTrip: Long?, private val onlyTrip: Boolean = false, private val savedId: Long? = null,
    private val preset: DoubleArray? = null,
) : ViewModel() {
    private var tracks: List<TripTrack> = emptyList()
    /** Every trip, to compare a segment of one trip with all drives through it. */
    private var allTracks: List<TripTrack> = emptyList()
    private var othersJob: Job? = null
    private val _state = MutableStateFlow(StretchState(fromTrip = fromTrip))
    val state: StateFlow<StretchState> = _state

    init {
        viewModelScope.launch {
            val everything = container.trips.tracks()
            val loaded = if (onlyTrip) everything.filter { it.tripId == fromTrip } else everything
            val settings = container.settings.current
            val hidden = if (settings.zonesInApp) {
                container.db.zones().all().filter { it.hide }.map { Zone(it.lat, it.lon, it.radiusM) }
            } else emptyList()
            val (lines, frame) = withContext(Dispatchers.Default) {
                fun draw(t: TripTrack) = t.segments.flatMap { s -> PrivacyZones.trim(s.data.route, hidden).map(MapRoute::of) }.filter { it.size > 1 }
                val lines = loaded.flatMap(::draw)
                val focus = loaded.firstOrNull { it.tripId == fromTrip }
                lines to (focus?.let(::draw) ?: loaded.take(FRAME_TRIPS).flatMap(::draw))
            }
            tracks = loaded
            allTracks = everything
            val span = if (onlyTrip) loaded.firstOrNull()?.let(Stretches::span) else null
            _state.update { it.copy(loading = false, lines = lines, frame = frame, span = span) }
            // A saved segment opens with its two points set.
            val saved = savedId?.let { id -> container.db.roadSegments().all().firstOrNull { it.id == id } }
            if (saved != null) {
                _state.update { it.copy(a = saved.aLat to saved.aLon, b = saved.bLat to saved.bLon, savedId = saved.id) }
                search()
            } else if (preset != null && preset.size == 4) {
                // A segment found in the drives opens with its two points set.
                _state.update { it.copy(a = preset[0] to preset[1], b = preset[2] to preset[3]) }
                search()
            }
        }
    }

    /** A tap on the map; [reachM] is how far from a road a tap may land and still count. */
    fun tap(lat: Double, lon: Double, reachM: Double) {
        if (_state.value.loading) return
        val point = Stretches.snap(lat, lon, tracks, reachM)
        if (point == null) {
            _state.update { it.copy(message = R.string.stretch_not_on_road) }
            return
        }
        val s = _state.value
        when {
            s.a == null || s.b != null -> _state.update { it.copy(a = point, b = null, summary = null, message = null, others = null, savedId = null) }
            Geo.distance(s.a.first, s.a.second, point.first, point.second) < Stretches.MIN_GAP_M ->
                _state.update { it.copy(message = R.string.stretch_too_close) }
            else -> {
                _state.update { it.copy(b = point, message = null) }
                search()
            }
        }
    }

    /** Part of one trip: the part set exactly to [from]..[to] (epoch ms), e.g. while dragging its ends. */
    fun fineTune(from: Long, to: Long) {
        val track = tracks.singleOrNull()?.takeIf { onlyTrip } ?: return
        if (to - from < MIN_PART_MS) return
        val pass = Stretches.slice(track, from, to) ?: return
        val summary = Stretches.summarize(listOf(pass)) ?: return
        _state.update {
            it.copy(
                a = pass.lat.first() to pass.lon.first(), b = pass.lat.last() to pass.lon.last(),
                summary = summary, searching = false, message = null, savedId = null,
            )
        }
        compareAll()
    }

    fun swap() {
        val s = _state.value
        if (s.a == null || s.b == null) return
        _state.update { it.copy(a = s.b, b = s.a, summary = null, others = null, savedId = null) }
        search()
    }

    fun clear() = _state.update { it.copy(a = null, b = null, summary = null, message = null, searching = false, others = null, savedId = null) }

    /** Saves these two points as a segment, to follow it from Insights. */
    fun save(name: String) {
        val s = _state.value
        val a = s.a ?: return
        val b = s.b ?: return
        viewModelScope.launch {
            val id = container.db.roadSegments().upsert(RoadSegmentEntity(name = name.trim(), aLat = a.first, aLon = a.second, bLat = b.first, bLon = b.second, createdAt = System.currentTimeMillis()))
            _state.update { if (it.a == a && it.b == b) it.copy(savedId = id) else it }
        }
    }

    fun unsave() {
        val id = _state.value.savedId ?: return
        viewModelScope.launch {
            container.db.roadSegments().delete(id)
            _state.update { if (it.savedId == id) it.copy(savedId = null) else it }
        }
    }

    /** A segment of one trip: find every drive through the same points, a moment after they stop changing. */
    private fun compareAll() {
        if (!onlyTrip) return
        othersJob?.cancel()
        val s = _state.value
        val a = s.a ?: return
        val b = s.b ?: return
        _state.update { it.copy(othersSearching = true) }
        othersJob = viewModelScope.launch(Dispatchers.Default) {
            delay(400)
            // This drive always counts, even where it set off from the very first point.
            val own = s.summary?.passes?.singleOrNull()
            val summary = try {
                val found = Stretches.find(a.first, a.second, b.first, b.second, allTracks)
                Stretches.summarize(if (own != null && found.none { it.tripId == own.tripId }) found + own else found)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                own?.let { Stretches.summarize(listOf(it)) }
            }
            _state.update { if (it.a == a && it.b == b) it.copy(others = summary, othersSearching = false) else it }
        }
    }

    private fun search() {
        val s = _state.value
        val a = s.a ?: return
        val b = s.b ?: return
        _state.update { it.copy(searching = true) }
        viewModelScope.launch {
            val (passes, reversed) = withContext(Dispatchers.Default) {
                val forward = Stretches.find(a.first, a.second, b.first, b.second, tracks)
                if (forward.isNotEmpty() || !onlyTrip) return@withContext forward to false
                // Within one trip the order of the taps does not matter: use the order it was driven.
                val backward = Stretches.find(b.first, b.second, a.first, a.second, tracks)
                if (backward.isNotEmpty()) return@withContext backward to true
                // A trip recorded in pieces (the car switched off at a stop on the way): cut the part by time.
                val track = tracks.singleOrNull() ?: return@withContext forward to false
                val ta = Stretches.timeNear(track, a.first, a.second)
                val tb = Stretches.timeNear(track, b.first, b.second)
                if (ta == null || tb == null || kotlin.math.abs(tb - ta) < MIN_PART_MS) return@withContext forward to false
                listOfNotNull(Stretches.slice(track, minOf(ta, tb), maxOf(ta, tb))) to (ta > tb)
            }
            val summary = Stretches.summarize(passes)
            // Ignore a result for points that changed meanwhile.
            _state.update {
                if (it.a != a || it.b != b) it
                else if (reversed && summary != null) it.copy(a = b, b = a, summary = summary, searching = false, window = windowFor(summary, it.span))
                else it.copy(summary = summary, searching = false, window = windowFor(summary, it.span))
            }
            compareAll()
        }
    }

    /** Part of one trip: the slider covers the part and as long again (at least 5 min) either side. */
    private fun windowFor(summary: StretchSummary?, span: Pair<Long, Long>?): Pair<Long, Long>? {
        val p = summary?.passes?.singleOrNull() ?: return null
        val (t0, t1) = span ?: return null
        val pad = maxOf(p.durationMs, 5 * 60_000L)
        return maxOf(t0, p.start - pad) to minOf(t1, p.end + pad)
    }

    private companion object {
        const val FRAME_TRIPS = 15
        /** The shortest part that can be fine-tuned to. */
        const val MIN_PART_MS = 20_000L
    }
}
