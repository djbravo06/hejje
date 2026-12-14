package com.canis.hejje.ui.trips

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.canis.hejje.R
import com.canis.hejje.domain.Formatter
import com.canis.hejje.domain.Insights
import com.canis.hejje.domain.TripNear
import com.canis.hejje.ui.components.HejjeCard
import com.canis.hejje.ui.components.ScreenPadding
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.roundToInt

/** The search results: what the map found (after keyboard Search), how many trips, then the trips, best match first. */
internal fun LazyListScope.searchResults(
    rows: List<SearchRow>,
    map: MapSearch?,
    f: Formatter,
    today: LocalDate,
    fuelUnit: String?,
    vm: TripsViewModel,
    onTrip: (Long) -> Unit,
) {
    if (map != null) item(key = "search-map") { MapFound(map, f, vm::pickPlace, vm::pickRadius) }
    item(key = "search-count") {
        val text = if (rows.isEmpty()) stringResource(R.string.search_none) else pluralStringResource(R.plurals.trip_count, rows.size, rows.size)
        Text(
            text, style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.padding(horizontal = ScreenPadding).padding(top = 12.dp, bottom = 4.dp).semantics { heading(); liveRegion = LiveRegionMode.Polite },
        )
    }
    items(rows, key = { "search-${it.trip.trip.id}" }) { row ->
        val zone = ZoneId.systemDefault()
        Column(Modifier.padding(horizontal = ScreenPadding, vertical = 6.dp).animateItem()) {
            val reason = listOfNotNull(
                f.dayLabel(Insights.dayOf(row.trip.trip.startTime, zone), today),
                row.near?.let { nearText(it, map?.hit?.name.orEmpty(), f) },
                row.why,
            ).joinToString("  ·  ")
            Text(reason, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, modifier = Modifier.padding(start = 4.dp, bottom = 4.dp))
            TripCard(row.trip, f, fuelUnit = fuelUnit) { onTrip(row.trip.trip.id) }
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
    HejjeCard(Modifier.fillMaxWidth().padding(horizontal = ScreenPadding).padding(top = 4.dp).semantics { liveRegion = LiveRegionMode.Polite }) {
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
                Text(hit.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 2.dp))
                hit.area?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = muted) }
                Text(
                    if (m.near.isEmpty()) stringResource(R.string.search_near_none, metres(m.radius, f))
                    else pluralStringResource(R.plurals.search_near_count, m.near.size, m.near.size, metres(m.radius, f)),
                    style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 6.dp),
                )
                Chips(hit.radii.map { metres(it, f) }, hit.radii.indexOf(m.radius)) { onRadius(hit.radii[it]) }
                if (m.hits.size > 1) {
                    Text(stringResource(R.string.search_other_places), style = MaterialTheme.typography.labelMedium, color = muted, modifier = Modifier.padding(top = 8.dp))
                    Chips(m.hits.map { h -> listOfNotNull(h.name, h.area?.substringBefore(", ")).joinToString(", ") }, m.picked, onPlace)
                }
            }
        }
    }
}

@Composable
private fun Chips(labels: List<String>, selected: Int, onClick: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
