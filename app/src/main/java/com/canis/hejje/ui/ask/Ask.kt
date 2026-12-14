package com.canis.hejje.ui.ask

import android.content.Context
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.canis.hejje.AppContainer
import com.canis.hejje.R
import com.canis.hejje.data.db.TripWithTags
import com.canis.hejje.data.toPlace
import com.canis.hejje.domain.Formatter
import com.canis.hejje.domain.ask.Answer
import com.canis.hejje.domain.ask.AskData
import com.canis.hejje.domain.ask.AskEngine
import com.canis.hejje.domain.ask.AskTrip
import com.canis.hejje.domain.ask.SavedRoad
import com.canis.hejje.ui.components.HejjeCard
import com.canis.hejje.ui.components.HejjeIcons
import com.canis.hejje.ui.components.ScreenPadding
import com.canis.hejje.ui.hejjeViewModel
import com.canis.hejje.ui.map.MapRoute
import com.canis.hejje.ui.map.TripMap
import com.canis.hejje.ui.theme.LocalPalette
import com.canis.hejje.ui.trips.TripCard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId

data class AskState(
    val busy: Boolean = false,
    val answer: Answer? = null,
    val routes: List<MapRoute> = emptyList(),
    val recent: List<String> = emptyList(),
)

/** Answers questions about the drives, on the phone. Recent questions are kept on the phone too. */
class AskViewModel(private val container: AppContainer) : ViewModel() {
    private val prefs = container.app.getSharedPreferences("ask", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(AskState(recent = prefs.getString(KEY_RECENT, "").orEmpty().split('\n').filter { it.isNotBlank() }))
    val state: StateFlow<AskState> = _state
    private var job: Job? = null

    fun ask(text: String, f: Formatter) {
        val question = text.trim()
        if (question.isEmpty()) return
        job?.cancel()
        _state.value = _state.value.copy(busy = true)
        job = viewModelScope.launch(Dispatchers.Default) {
            val answer = try {
                engine(f).answer(question)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                Answer(question, "Couldn't work that out", note = "Try asking another way.", understood = false)
            }
            val routes = if (answer.map) answer.tripIds.flatMap { id -> container.trips.segments(id).map { MapRoute.of(it.data.route) } } else emptyList()
            val recent = if (answer.understood) (listOf(question) + _state.value.recent.filter { !it.equals(question, true) }).take(MAX_RECENT) else _state.value.recent
            prefs.edit { putString(KEY_RECENT, recent.joinToString("\n")) }
            _state.value = AskState(false, answer, routes, recent)
        }
    }

    fun close() {
        job?.cancel()
        _state.value = _state.value.copy(busy = false, answer = null, routes = emptyList())
    }

    fun examples(f: Formatter, onDone: (List<String>) -> Unit) {
        viewModelScope.launch(Dispatchers.Default) {
            val list = runCatching { engine(f).examples() }.getOrDefault(emptyList())
            withContext(Dispatchers.Main) { onDone(list) }
        }
    }

    private suspend fun engine(f: Formatter): AskEngine {
        val trips = container.trips.trips.first()
        val settings = container.settings.current
        return AskEngine(
            AskData(
                trips = trips.map(::toAsk),
                places = container.db.zones().all().map { it.toPlace() },
                segments = container.db.roadSegments().all().map { SavedRoad(it.id, it.name, doubleArrayOf(it.aLat, it.aLon, it.bLat, it.bLon)) },
                today = LocalDate.now(),
                zone = ZoneId.systemDefault(),
                f = f,
                fuelUnit = settings.fuelUnit,
                lookup = settings.placeLookup,
                tracks = { container.trips.tracks() },
                search = { name, box -> container.places.search(name, box) },
            ),
        )
    }

    private fun toAsk(t: TripWithTags): AskTrip {
        val e = t.trip
        return AskTrip(
            e.id, e.startTime, e.endTime, e.distanceM, e.movingMs, e.maxSpeed, e.startLat, e.startLon, e.endLat, e.endLon,
            e.startPlace, e.endPlace, t.tags.map { it.name }, e.idleMs, e.elevGain, e.altMax, e.hardBrakes, e.hardAccels, e.smoothness,
            e.stopCount, e.stopMs, e.nightShare, e.bands.split(',').map { it.trim().toLongOrNull() ?: 0L }, e.cruising, e.fuel,
            e.circuity, e.twistiness,
        )
    }

    private companion object {
        const val KEY_RECENT = "recent"
        const val MAX_RECENT = 5
    }
}

/**
 * The Ask field: type a question about your drives and get one answer card. Example and recent
 * questions show as chips while the field is in use.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AskBox(
    f: Formatter,
    trips: List<TripWithTags>,
    onTrip: (Long) -> Unit,
    onSegment: (points: DoubleArray, name: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val vm = hejjeViewModel { AskViewModel(it) }
    val state by vm.state.collectAsStateWithLifecycle()
    var text by rememberSaveable { mutableStateOf("") }
    var focused by remember { mutableStateOf(false) }
    var examples by remember { mutableStateOf<List<String>>(emptyList()) }
    val focus = LocalFocusManager.current
    fun submit(q: String = text) {
        text = q
        focus.clearFocus()
        vm.ask(q, f)
    }

    Column(modifier.padding(horizontal = ScreenPadding)) {
        OutlinedTextField(
            value = text, onValueChange = { text = it }, singleLine = true,
            placeholder = { Text(stringResource(R.string.ask_hint)) },
            leadingIcon = { Icon(HejjeIcons.Search, null) },
            trailingIcon = if (text.isNotEmpty() || state.answer != null) {
                { IconButton(onClick = { text = ""; vm.close() }) { Icon(HejjeIcons.Close, stringResource(R.string.ask_clear)) } }
            } else null,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { submit() }),
            shape = RoundedCornerShape(28.dp),
            modifier = Modifier.fillMaxWidth().onFocusChanged {
                focused = it.isFocused
                if (it.isFocused && examples.isEmpty()) vm.examples(f) { list -> examples = list }
            },
        )
        if (focused && text.isBlank()) {
            val chips = (state.recent + examples).distinctBy { it.lowercase() }.take(5)
            if (chips.isNotEmpty()) Chips(chips, Modifier.padding(top = 4.dp)) { submit(it) }
        }
        if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
        state.answer?.takeIf { !state.busy }?.let { a ->
            AnswerCard(a, state.routes, trips, f, onTrip, onSegment, onAsk = { submit(it) }, onClose = { text = ""; vm.close() }, modifier = Modifier.padding(top = 10.dp))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Chips(items: List<String>, modifier: Modifier = Modifier, onClick: (String) -> Unit) {
    FlowRow(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items.forEach { q ->
            SuggestionChip(onClick = { onClick(q) }, label = { Text(q, maxLines = 1, overflow = TextOverflow.Ellipsis) })
        }
    }
}

@Composable
private fun AnswerCard(
    a: Answer,
    routes: List<MapRoute>,
    trips: List<TripWithTags>,
    f: Formatter,
    onTrip: (Long) -> Unit,
    onSegment: (DoubleArray, String) -> Unit,
    onAsk: (String) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    var showTrips by rememberSaveable(a.title, a.headline) { mutableStateOf(false) }
    HejjeCard(modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }, padding = androidx.compose.foundation.layout.PaddingValues(start = 18.dp, end = 6.dp, top = 6.dp, bottom = 14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(a.title, style = MaterialTheme.typography.labelLarge, color = muted, modifier = Modifier.weight(1f).semantics { heading() })
            IconButton(onClick = onClose) { Icon(HejjeIcons.Close, stringResource(R.string.ask_close)) }
        }
        Column(Modifier.padding(end = 12.dp)) {
            a.headline?.let { Text(it, style = if (it.length <= 24) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.titleLarge) }
            a.sub?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = muted) }
            if (a.facts.isNotEmpty()) Column(Modifier.padding(top = 10.dp)) {
                a.facts.forEach { fact ->
                    val click = fact.tripId?.let { id -> Modifier.clickable(role = Role.Button) { onTrip(id) } } ?: Modifier
                    Row(
                        click.fillMaxWidth().heightIn(min = if (fact.tripId != null) 48.dp else 32.dp).padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(fact.label, style = MaterialTheme.typography.bodyMedium, color = muted, modifier = Modifier.weight(1f).padding(end = 12.dp))
                        Text(fact.value, style = MaterialTheme.typography.bodyMedium, color = if (fact.tripId != null) LocalPalette.current.accentText else MaterialTheme.colorScheme.onSurface)
                    }
                }
            }
            if (a.bars.isNotEmpty()) Bars(a.bars, Modifier.padding(top = 12.dp))
            if (routes.isNotEmpty()) {
                TripMap(routes, Modifier.fillMaxWidth().height(240.dp).padding(top = 12.dp), bySpeed = false, description = a.title)
            }
            a.note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = muted, modifier = Modifier.padding(top = 10.dp)) }
            if (a.suggestions.isNotEmpty()) {
                Text(stringResource(if (a.understood) R.string.ask_did_you_mean else R.string.ask_try), style = MaterialTheme.typography.labelMedium, color = muted, modifier = Modifier.padding(top = 12.dp))
                Chips(a.suggestions, Modifier.padding(top = 2.dp), onAsk)
            }
            val listed = a.tripIds.mapNotNull { id -> trips.firstOrNull { it.trip.id == id } }
            val single = listed.size == 1 && a.facts.any { it.tripId == listed[0].trip.id }
            Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                a.segment?.let { seg -> OutlinedButton(onClick = { onSegment(seg, a.segmentName.orEmpty()) }) { Text(stringResource(R.string.ask_open_segment)) } }
                if (listed.isNotEmpty() && !single) {
                    TextButton(onClick = { showTrips = !showTrips }) {
                        Text(if (showTrips) stringResource(R.string.ask_hide_drives) else stringResource(R.string.ask_show_drives, listed.size))
                    }
                }
            }
            if (showTrips) listed.forEach { t -> TripCard(t, f, Modifier.padding(top = 8.dp)) { onTrip(t.trip.id) } }
        }
    }
}

@Composable
private fun Bars(bars: List<com.canis.hejje.domain.ask.Bar>, modifier: Modifier = Modifier) {
    val max = bars.maxOf { it.value }.coerceAtLeast(1e-9)
    val accent = LocalPalette.current.accent
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        bars.forEach { b ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(b.label, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.width(72.dp))
                Box(Modifier.weight(1f).height(10.dp).background(track, RoundedCornerShape(5.dp))) {
                    Box(Modifier.fillMaxWidth((b.value / max).toFloat().coerceIn(0f, 1f)).height(10.dp).background(accent, RoundedCornerShape(5.dp)))
                }
                Text(b.text, style = MaterialTheme.typography.bodySmall, modifier = Modifier.width(76.dp).padding(start = 8.dp), maxLines = 1)
            }
        }
    }
}
