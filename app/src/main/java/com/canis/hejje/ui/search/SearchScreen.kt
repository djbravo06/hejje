package com.canis.hejje.ui.search

import com.canis.hejje.ui.components.label
import com.canis.hejje.ui.components.LocalGarage
import com.canis.hejje.domain.Garage
import com.canis.hejje.ui.components.TripVehicleIcon
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DateRangePicker
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDateRangePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.canis.hejje.R
import com.canis.hejje.domain.Formatter
import com.canis.hejje.domain.Insights
import com.canis.hejje.domain.TripNear
import com.canis.hejje.domain.TripSearch
import com.canis.hejje.ui.LocalPlaces
import com.canis.hejje.ui.components.HejjeCard
import com.canis.hejje.ui.components.HejjeIcons
import com.canis.hejje.ui.components.RouteThumb
import com.canis.hejje.ui.components.ScreenPadding
import com.canis.hejje.ui.hejjeViewModel
import com.canis.hejje.ui.map.MapCircle
import com.canis.hejje.ui.map.TripMap
import com.canis.hejje.ui.rememberFormatter
import com.canis.hejje.ui.trips.tripTitle
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.math.cos
import kotlin.math.roundToInt

/**
 * Full-screen trip search (Material 3 search view): the field is the top bar, filters sit under
 * it, recent searches and frequent places show before typing, and results are compact rows,
 * best match first. Keyboard Search also finds the text on the map.
 */
@Composable
fun SearchScreen(onBack: () -> Unit, onTrip: (Long) -> Unit) {
    val vm = hejjeViewModel { SearchViewModel(it) }
    val text by vm.text.collectAsState()
    val filters by vm.filters.collectAsState()
    val results by vm.results.collectAsState()
    val map by vm.mapSearch.collectAsState()
    val start by vm.start.collectAsState()
    val f = rememberFormatter(vm.miles)
    val focus = LocalFocusManager.current
    val field = remember { FocusRequester() }
    val inspection = LocalInspectionMode.current
    LaunchedEffect(Unit) { if (!inspection) runCatching { field.requestFocus() } }
    val search = { focus.clearFocus(); vm.searchMap() }

    Column(Modifier.fillMaxSize().statusBarsPadding().imePadding()) {
        SearchField(text, vm::type, onBack, search, field)
        FilterRow(filters, start.tags, vm, f)
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        val today = LocalDate.now()
        val rows = results
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            if (rows == null) {
                startItems(start, vm)
            } else {
                if (map == null && text.trim().length >= 2) item(key = "ask-map") {
                    Suggestion(HejjeIcons.Pin, stringResource(R.string.search_map_row, text.trim())) { search() }
                }
                map?.let { m -> item(key = "map") { MapFound(m, f, vm::pickPlace, vm::pickRadius) } }
                item(key = "count") {
                    Text(
                        if (rows.isEmpty()) stringResource(R.string.search_none) else pluralStringResource(R.plurals.trip_count, rows.size, rows.size),
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(horizontal = ScreenPadding).padding(top = 16.dp, bottom = 4.dp)
                            .semantics { heading(); liveRegion = LiveRegionMode.Polite },
                    )
                }
                val words = TripSearch.parse(text, today, f.miles).words.filter { it.length >= 2 && it !in TripSearch.JOINERS }
                items(rows, key = { it.trip.trip.id }) { row ->
                    ResultRow(row, words, map?.hit?.name.orEmpty(), f, today) { vm.remember(); onTrip(row.trip.trip.id) }
                }
            }
        }
    }
}

@Composable
private fun SearchField(text: String, onText: (String) -> Unit, onBack: () -> Unit, onSearch: () -> Unit, focus: FocusRequester) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp).height(56.dp).clip(RoundedCornerShape(28.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) { Icon(HejjeIcons.Back, stringResource(R.string.action_back)) }
        val hint = stringResource(R.string.trips_search_hint)
        BasicTextField(
            text, onText, singleLine = true,
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { onSearch() }),
            modifier = Modifier.weight(1f).focusRequester(focus).semantics { contentDescription = hint },
            decorationBox = { inner ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (text.isEmpty()) Text(hint, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    inner()
                }
            },
        )
        if (text.isNotEmpty()) IconButton(onClick = { onText("") }) { Icon(HejjeIcons.Close, stringResource(R.string.action_clear)) }
        else Spacer(Modifier.width(12.dp))
    }
}

@Composable
private fun FilterRow(filters: Filters, tags: List<String>, vm: SearchViewModel, f: Formatter) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = ScreenPadding).padding(bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        var picking by remember { mutableStateOf(false) }
        val dates = listOf(
            DateFilter.ANY to R.string.search_date_any, DateFilter.TODAY to R.string.search_date_today, DateFilter.WEEK to R.string.search_date_week,
            DateFilter.MONTH to R.string.search_date_month, DateFilter.LAST_MONTH to R.string.search_date_last_month, DateFilter.YEAR to R.string.search_date_year,
        )
        val dateLabel = when (filters.date) {
            DateFilter.CUSTOM -> listOfNotNull(filters.from, filters.to?.takeIf { it != filters.from }).joinToString(" – ") { it.format(java.time.format.DateTimeFormatter.ofPattern("d MMM")) }
            else -> stringResource(dates.first { it.first == filters.date }.second)
        }
        MenuChip(dateLabel, filters.date != DateFilter.ANY, dates.map { stringResource(it.second) } + stringResource(R.string.search_date_pick)) { i ->
            if (i < dates.size) vm.setDate(dates[i].first) else picking = true
        }
        if (picking) DatePick(onDismiss = { picking = false }) { from, to -> picking = false; vm.setDate(DateFilter.CUSTOM, from, to) }

        val s = vm.distanceSteps
        val n = { m: Double -> f.distanceValue(m).substringBefore('.') }
        val ranges = listOf(stringResource(R.string.search_dist_under, "${n(s[0])} ${f.distanceUnit}")) +
            (1 until s.size).map { "${n(s[it - 1])}–${n(s[it])} ${f.distanceUnit}" } +
            stringResource(R.string.search_dist_over, "${n(s.last())} ${f.distanceUnit}")
        MenuChip(
            if (filters.distance < 0) stringResource(R.string.search_dist_any) else ranges[filters.distance], filters.distance >= 0,
            listOf(stringResource(R.string.search_dist_any)) + ranges,
        ) { vm.setDistance(it - 1) }

        // Vehicle: only once the garage has more than one.
        val garage = Garage.active(LocalGarage.current, filters.vehicle)
        if (garage.size > 1) {
            val names = garage.map { it.label() }
            val passengerName = stringResource(R.string.passenger)
            val unsetName = stringResource(R.string.vehicle_not_set)
            val label = when {
                filters.passenger -> passengerName
                filters.vehicle == com.canis.hejje.domain.Vehicle.UNSET_ID -> unsetName
                filters.vehicle != null -> garage.firstOrNull { it.id == filters.vehicle }?.label() ?: names.first()
                else -> stringResource(R.string.filter_any_vehicle)
            }
            MenuChip(label, filters.vehicle != null || filters.passenger, listOf(stringResource(R.string.filter_any_vehicle)) + names + passengerName + unsetName) { i ->
                when (i) {
                    0 -> vm.setVehicle(null, false)
                    garage.size + 1 -> vm.setVehicle(null, true)
                    garage.size + 2 -> vm.setVehicle(com.canis.hejje.domain.Vehicle.UNSET_ID, false)
                    else -> vm.setVehicle(garage[i - 1].id, false)
                }
            }
        }
        if (tags.isNotEmpty()) {
            MenuChip(filters.tag ?: stringResource(R.string.search_tag_any), filters.tag != null, listOf(stringResource(R.string.search_tag_any)) + tags) {
                vm.setTag(if (it == 0) null else tags[it - 1])
            }
        }
    }
}

/** A filter chip that opens a short menu of choices. */
@Composable
private fun MenuChip(label: String, selected: Boolean, options: List<String>, onPick: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        FilterChip(
            selected = selected, onClick = { open = true }, label = { Text(label, maxLines = 1) },
            trailingIcon = { Icon(HejjeIcons.ChevronDown, null, Modifier.size(18.dp)) },
            colors = FilterChipDefaults.filterChipColors(
                selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                selectedTrailingIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
            ),
        )
        DropdownMenu(open, onDismissRequest = { open = false }) {
            options.forEachIndexed { i, o -> DropdownMenuItem(text = { Text(o) }, onClick = { open = false; onPick(i) }) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DatePick(onDismiss: () -> Unit, onPick: (LocalDate, LocalDate?) -> Unit) {
    val state = rememberDateRangePickerState()
    val day = { ms: Long? -> ms?.let { Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate() } }
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(enabled = state.selectedStartDateMillis != null, onClick = {
                day(state.selectedStartDateMillis)?.let { onPick(it, day(state.selectedEndDateMillis)) }
            }) { Text(stringResource(R.string.action_apply)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    ) { DateRangePicker(state, Modifier.weight(1f), title = null, headline = null, showModeToggle = false) }
}

/** Before anything is typed: recent searches, then the places driven to most. */
private fun LazyListScope.startItems(start: StartState, vm: SearchViewModel) {
    val pick = { t: String -> vm.type(t); vm.remember(t) }
    if (start.recent.isNotEmpty()) {
        item(key = "recent-head") {
            Row(Modifier.fillMaxWidth().padding(start = ScreenPadding, end = 8.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Header(stringResource(R.string.search_recent), Modifier.weight(1f))
                TextButton(onClick = vm::forgetRecent) { Text(stringResource(R.string.action_clear)) }
            }
        }
        items(start.recent, key = { "recent-$it" }) { Suggestion(HejjeIcons.History, it) { pick(it) } }
    }
    if (start.places.isNotEmpty()) {
        item(key = "places-head") { Header(stringResource(R.string.search_places), Modifier.padding(horizontal = ScreenPadding).padding(top = 16.dp, bottom = 4.dp)) }
        items(start.places, key = { "place-$it" }) { Suggestion(HejjeIcons.Pin, it) { pick(it) } }
    }
}

@Composable
private fun Header(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = modifier.semantics { heading() })
}

@Composable
private fun Suggestion(icon: ImageVector, text: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(onClick = onClick).padding(horizontal = ScreenPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(16.dp))
        Text(text, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun ResultRow(row: SearchRow, words: List<String>, place: String, f: Formatter, today: LocalDate, onClick: () -> Unit) {
    val trip = row.trip.trip
    val title = tripTitle(trip, f, LocalPlaces.current)
    // "To Nandi Hills" only when the title doesn't already say it (a saved place can stand in for the area's name).
    val why = row.why?.takeUnless { w -> (w.startsWith("To ") || w.startsWith("From ")) && title.contains(w.substringAfter(' '), ignoreCase = true) }
    val reason = row.near?.let { nearText(it, place, f) } ?: why
    val stats = listOf(f.distance(trip.distanceM), f.duration(trip.totalMs)).joinToString(" · ") { it.replace(' ', ' ') }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 72.dp).clickable(onClick = onClick).padding(horizontal = ScreenPadding, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RouteThumb(trip.thumb, Modifier.size(48.dp))
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TripVehicleIcon(trip.vehicleId, trip.passenger)
                Spacer(Modifier.width(6.dp))
                Text(bold(title, words), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(8.dp))
                Text(
                    f.dayLabel(Insights.dayOf(trip.startTime, ZoneId.systemDefault()), today),
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                )
            }
            Text(
                bold(listOfNotNull(reason, stats).joinToString(" · "), words), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** The typed words in bold where a word of [text] starts with them. */
internal fun bold(text: String, words: List<String>): AnnotatedString = buildAnnotatedString {
    val lower = TripSearch.normal(text)
    var i = 0
    while (i < text.length) {
        val atWord = i == 0 || !lower[i - 1].isLetterOrDigit()
        val w = if (atWord) words.firstOrNull { lower.startsWith(it, i) } else null
        if (w != null && i + w.length <= text.length) {
            withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(text, i, i + w.length) }
            i += w.length
        } else {
            append(text[i]); i++
        }
    }
}

@Composable
private fun nearText(n: TripNear.Near, place: String, f: Formatter): String = when {
    n.ended -> stringResource(R.string.search_ended_near, place)
    n.started -> stringResource(R.string.search_started_near, place)
    else -> stringResource(R.string.search_passed, metres(n.metres, f), place)
}

/** "120 m" up close, else the usual distance. */
internal fun metres(m: Double, f: Formatter): String =
    if (!f.miles && m < 1_000) "${((m / 10).roundToInt() * 10).coerceAtLeast(10)} m" else f.distance(m)

@Composable
private fun MapFound(m: MapSearch, f: Formatter, onPlace: (Int) -> Unit, onRadius: (Double) -> Unit) {
    HejjeCard(Modifier.fillMaxWidth().padding(horizontal = ScreenPadding).padding(top = 12.dp).semantics { liveRegion = LiveRegionMode.Polite }) {
        val muted = MaterialTheme.colorScheme.onSurfaceVariant
        Text(stringResource(R.string.search_on_map), style = MaterialTheme.typography.labelMedium, color = muted)
        when (m.status) {
            MapSearch.Status.SEARCHING -> {
                Text(stringResource(R.string.search_map_looking, m.query), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp))
                LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 10.dp))
            }
            MapSearch.Status.NOTHING -> Text(stringResource(R.string.search_map_nothing, m.query), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp))
            MapSearch.Status.LOOKUP_OFF -> Text(stringResource(R.string.search_map_off), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp))
            MapSearch.Status.OFFLINE -> Text(stringResource(R.string.search_map_offline), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp))
            MapSearch.Status.FOUND -> {
                val hit = m.hit!!
                // The place, its ring and the routes that came near, framed on the ring.
                val d = m.radius * 2.5
                val dLat = d / 111_320.0
                val dLon = d / (111_320.0 * cos(Math.toRadians(hit.lat)).coerceAtLeast(0.2))
                TripMap(
                    m.routes, Modifier.fillMaxWidth().height(160.dp).padding(top = 8.dp).clip(RoundedCornerShape(12.dp)),
                    bySpeed = false, circles = listOf(MapCircle(hit.lat, hit.lon, m.radius)), interactive = false,
                    description = hit.name,
                    focus = listOf(hit.lat - dLat to hit.lon - dLon, hit.lat + dLat to hit.lon + dLon),
                )
                Text(hit.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 10.dp))
                hit.area?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = muted) }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                    Chips(hit.radii.map { metres(it, f) }, hit.radii.indexOf(m.radius), Modifier.weight(1f)) { onRadius(hit.radii[it]) }
                    Text(
                        if (m.near.isEmpty()) stringResource(R.string.search_near_none_short)
                        else pluralStringResource(R.plurals.trip_count, m.near.size, m.near.size),
                        style = MaterialTheme.typography.labelLarge, color = muted, modifier = Modifier.padding(start = 8.dp),
                    )
                }
                if (m.hits.size > 1) {
                    Text(stringResource(R.string.search_other_places), style = MaterialTheme.typography.labelMedium, color = muted, modifier = Modifier.padding(top = 8.dp))
                    Chips(m.hits.map { h -> listOfNotNull(h.name, h.area?.substringBefore(", ")).joinToString(", ") }, m.picked, onClick = onPlace)
                }
            }
        }
    }
}

@Composable
private fun Chips(labels: List<String>, selected: Int, modifier: Modifier = Modifier, onClick: (Int) -> Unit) {
    Row(modifier.horizontalScroll(rememberScrollState()).padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        labels.forEachIndexed { i, label ->
            FilterChip(
                selected = i == selected, onClick = { onClick(i) }, label = { Text(label, maxLines = 1) },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                    selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ),
            )
        }
    }
}
