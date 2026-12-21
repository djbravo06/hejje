package com.canis.hejje.ui.trips

import com.canis.hejje.ui.components.TripVehicleIcon
import com.canis.hejje.ui.components.VehicleChooser
import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.canis.hejje.R
import com.canis.hejje.data.SettingsData
import com.canis.hejje.data.db.TripEntity
import com.canis.hejje.data.db.TripWithTags
import com.canis.hejje.domain.Formatter
import com.canis.hejje.domain.NamedPlace
import com.canis.hejje.domain.Places
import com.canis.hejje.domain.Totals
import com.canis.hejje.recording.LiveState
import com.canis.hejje.ui.LocalPlaces
import com.canis.hejje.ui.components.CardShape
import com.canis.hejje.ui.components.EmptyState
import com.canis.hejje.ui.components.HejjeCard
import com.canis.hejje.ui.components.HejjeIcons
import com.canis.hejje.ui.ObdFormat
import com.canis.hejje.ui.components.LocalContainer
import com.canis.hejje.ui.components.LocalUndo
import com.canis.hejje.ui.components.PulsingDot
import com.canis.hejje.ui.components.RouteThumb
import com.canis.hejje.ui.components.ScreenPadding
import com.canis.hejje.ui.components.rememberHaptics
import com.canis.hejje.ui.hejjeViewModel
import com.canis.hejje.ui.rememberFormatter
import com.canis.hejje.ui.theme.LocalPalette
import kotlinx.coroutines.delay
import java.time.DayOfWeek
import java.time.LocalDate

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TripsScreen(onTrip: (Long) -> Unit, onParked: () -> Unit, onSearch: () -> Unit) {
    val container = LocalContainer.current
    val vm = hejjeViewModel { TripsViewModel(it) }
    val state by vm.state.collectAsStateWithLifecycle()
    // Collected separately: it changes with every GPS fix and must not redraw the whole list.
    val live by vm.live.collectAsStateWithLifecycle()
    var choosingVehicle by remember { mutableStateOf(false) }
    live?.takeIf { choosingVehicle }?.let { l ->
        VehicleChooser(
            state.settings.vehicles, l.vehicleId, l.passenger,
            onDone = { id, passenger -> choosingVehicle = false; vm.setLiveVehicle(id, passenger) },
            onDismiss = { choosingVehicle = false },
        )
    }
    val next by vm.next.collectAsStateWithLifecycle()
    val obd by container.obd.live.collectAsStateWithLifecycle()
    val f = rememberFormatter(state.settings.miles)
    val haptics = rememberHaptics()
    val undo = LocalUndo.current
    val context = LocalContext.current
    val needPermission = stringResource(R.string.trips_need_location)
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (result[Manifest.permission.ACCESS_FINE_LOCATION] == true) vm.startRecording() else undo.show(needPermission)
    }
    val start = {
        haptics.confirm()
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            vm.startRecording()
        } else {
            permission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        }
    }

    Column(Modifier.fillMaxSize()) {
        // Actions only; the wordmark sits next to the summary card below.
        Row(
            Modifier.fillMaxWidth().statusBarsPadding().height(56.dp).padding(start = ScreenPadding, end = ScreenPadding - 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.End,
        ) {
            run {
                if (live != null) PulsingDot(Modifier.padding(end = 4.dp))
                IconButton(onClick = onSearch) {
                    Icon(HejjeIcons.Search, stringResource(R.string.action_search))
                }
            }
        }
        val today = LocalDate.now()
        // A plain snapshot of the state for the list: built from a State read, the list's items could
        // change in the middle of laying out one frame.
        val ui = state
        // The tag marks a fully loaded list, so screen tests can wait for it before moving on.
        LazyColumn(
            Modifier.fillMaxSize().then(if (ui.loading) Modifier else Modifier.testTag(TRIPS_READY)),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            item(key = "summary") {
                InstrumentCluster(
                    week = ui.week, settings = ui.settings, live = live, f = f, parkedPlace = ui.parkedPlace,
                    onParked = onParked, onStart = start, onStop = { haptics.confirm(); vm.stopRecording() }, next = next,
                    onVehicle = { haptics.tick(); choosingVehicle = true },
                    obd = obd.takeIf { ui.settings.obdEnabled && it.status != com.canis.hejje.obd.ObdStatus.OFF },
                    // Same side margins as the trip cards; the vertical space lets the shadow fade out.
                    modifier = Modifier.padding(horizontal = ScreenPadding).padding(top = 8.dp, bottom = 12.dp),
                )
            }
            if (ui.tags.isNotEmpty()) {
                item(key = "tags") {
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = ScreenPadding).padding(top = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ui.tags.forEach { tag ->
                            FilterChip(
                                selected = tag == ui.selectedTag, onClick = { haptics.tick(); vm.selectTag(tag) }, label = { Text(tag) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                    selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                ),
                            )
                        }
                    }
                }
            }
            if (!ui.loading && ui.groups.isEmpty()) {
                item(key = "empty") {
                    EmptyState(stringResource(if (ui.totalTrips == 0) R.string.trips_empty else R.string.trips_no_match))
                }
            }
            ui.groups.forEachIndexed { index, group ->
                stickyHeader(key = "day-${group.day}") {
                    Row(
                        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background)
                            .padding(horizontal = ScreenPadding).padding(top = if (index == 0) 12.dp else 24.dp, bottom = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            f.dayLabel(group.day, today), style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.semantics { heading() },
                        )
                        Text(f.distance(group.distanceM), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                items(group.trips, key = { it.trip.id }) { item ->
                    TripCard(item, f, Modifier.padding(horizontal = ScreenPadding, vertical = 6.dp).animateItem(), fuelUnit = ui.settings.fuelUnit(item.trip.vehicleId)) { onTrip(item.trip.id) }
                }
            }
        }
    }
}

/** "Indiranagar, Bengaluru" next to a named place reads better as just "Indiranagar". */
private fun short(name: String): String = name.substringBefore(", ")

/**
 * "Indiranagar → MG Road": when both ends are in the same city the city is left out, so most
 * titles fit on one line. Until a place has a name: "From Home", "To MG Road", or just "Drive".
 */
fun tripTitle(trip: TripEntity, f: Formatter, places: List<NamedPlace> = emptyList()): String {
    val mineFrom = Places.placeAt(trip.startLat, trip.startLon, places)?.name
    val mineTo = Places.placeAt(trip.endLat, trip.endLon, places)?.name
    fun oneEnd(from: String?, to: String?): String? = when {
        from == null && to == null -> f.labels.tripUntitled
        to == null -> String.format(f.labels.tripFrom, from)
        from == null -> String.format(f.labels.tripTo, to)
        else -> null
    }
    if (mineFrom != null || mineTo != null) {
        // Next to a named place, a street name reads better without its city ("Indiranagar").
        val from = mineFrom ?: trip.startPlace?.let(::short)
        val to = mineTo ?: trip.endPlace?.let(::short)
        oneEnd(from, to)?.let { return it }
        return if (from == to) from!! else "$from \u2192 $to"
    }
    oneEnd(trip.startPlace, trip.endPlace)?.let { return it }
    val from = trip.startPlace!!
    val to = trip.endPlace!!
    if (from == to) return from
    val a = trip.startPlace?.split(", ")
    val b = trip.endPlace?.split(", ")
    if (a != null && b != null && a.size > 1 && b.size > 1 && a.last() == b.last()) {
        val x = a.dropLast(1).joinToString(", ")
        val y = b.dropLast(1).joinToString(", ")
        if (x != y) return "$x → $y"
    }
    return "$from → $to"
}

@Composable
fun TripCard(item: TripWithTags, f: Formatter, modifier: Modifier = Modifier, fuelUnit: String? = null, onClick: () -> Unit) {
    val trip = item.trip
    val title = tripTitle(trip, f, LocalPlaces.current)
    val time = "${f.time(trip.startTime)} – ${f.time(trip.endTime)}"
    // No-break spaces keep "69 km/h" together when the line wraps.
    // Fuel (with OBD on: [fuelUnit] set) only for trips the adapter saw for most of their time.
    val fuel = fuelUnit?.let { unit -> trip.fuel?.takeIf { (trip.obdShare ?: 0.0) >= 0.5 }?.let { ObdFormat.fuel(it.toFloat(), unit) } }
    val stats = (listOf(f.distance(trip.distanceM), f.duration(trip.totalMs), f.speed(trip.avgMovingSpeed)) + listOfNotNull(fuel))
        .joinToString("  ·  ") { it.replace(' ', '\u00A0') }
    HejjeCard(modifier, onClick = onClick, padding = PaddingValues(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            RouteThumb(trip.thumb, Modifier.size(64.dp))
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TripVehicleIcon(trip.vehicleId, trip.passenger)
                    Spacer(Modifier.width(6.dp))
                    Text(time, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                val driverLabel = driverBadge(trip.driverName, trip.driverDevice)
                if (driverLabel != null) {
                    Text(
                        driverLabel,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(stats, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
                if (item.tags.isNotEmpty()) {
                    Text(
                        item.tags.joinToString("  ") { it.name }, style = MaterialTheme.typography.labelMedium,
                        color = LocalPalette.current.accentText, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
        }
    }
}

/** Formats "Dad · Dad's S24", or whichever is present; null when no driver/phone is recorded. */
internal fun driverBadge(driverName: String?, driverDevice: String?): String? {
    val d = driverName?.trim().orEmpty()
    val p = driverDevice?.trim().orEmpty()
    return when {
        d.isNotEmpty() && p.isNotEmpty() && !d.equals(p, ignoreCase = true) -> "$d · $p"
        d.isNotEmpty() -> d
        p.isNotEmpty() -> p
        else -> null
    }
}

/** Test tag on the trip list once it has loaded. */
internal const val TRIPS_READY = "trips-ready"
