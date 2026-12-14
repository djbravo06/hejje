package com.canis.hejje.ui.detail

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.canis.hejje.R
import com.canis.hejje.domain.Formatter
import com.canis.hejje.domain.Insights
import com.canis.hejje.domain.PrivacyZones
import com.canis.hejje.domain.RouteShape
import com.canis.hejje.domain.StatsCalculator
import com.canis.hejje.domain.TimelineEntry
import com.canis.hejje.domain.TripStats
import com.canis.hejje.ui.components.BandBars
import com.canis.hejje.ui.components.HejjeIcons
import com.canis.hejje.ui.components.LocalUndo
import com.canis.hejje.ui.components.ScreenPadding
import com.canis.hejje.ui.components.SectionTitle
import com.canis.hejje.ui.components.SeriesChart
import com.canis.hejje.ui.ObdFormat
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.foundation.shape.RoundedCornerShape
import com.canis.hejje.ui.components.SpeedChart
import com.canis.hejje.ui.components.StatRow
import com.canis.hejje.ui.components.StatTile
import com.canis.hejje.ui.components.countUp
import com.canis.hejje.ui.components.rememberHaptics
import com.canis.hejje.ui.hejjeViewModel
import com.canis.hejje.ui.map.TripMap
import com.canis.hejje.ui.rememberFormatter
import com.canis.hejje.ui.share.ShareCard
import com.canis.hejje.ui.theme.LocalPalette
import com.canis.hejje.domain.HardEvent
import com.canis.hejje.domain.HardEvents
import com.canis.hejje.ui.trips.tripTitle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

private enum class EditMode { TRIM, SPLIT }

/** Slightly longer than the 300 ms screen transition. */
private const val MAP_AFTER_TRANSITION_MS = 320L

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun TripDetailScreen(
    tripId: Long,
    onBack: () -> Unit,
    onStretch: () -> Unit = {},
    onPart: () -> Unit = {},
    onReplay: () -> Unit = {},
) {
    val vm = hejjeViewModel(key = "trip-$tripId") { TripDetailViewModel(it, tripId) }
    val state by vm.state.collectAsStateWithLifecycle()
    val f = rememberFormatter(state.settings.miles)
    val undo = LocalUndo.current
    val haptics = rememberHaptics()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val palette = LocalPalette.current
    // How the route is coloured: fuel economy needs the trip's OBD fuel figures; otherwise speed or plain.
    val hasFuel = state.obd?.fuel != null && state.routes.any { it.fuel != null }
    val byFuel = hasFuel && state.settings.routeByFuel
    val bySpeed = !byFuel && state.settings.routeBySpeed
    val colors = MaterialTheme.colorScheme
    val density = LocalDensity.current

    LaunchedEffect(state.missing) { if (state.missing) onBack() }

    var selected by rememberSaveable { mutableIntStateOf(-1) }
    var menu by remember { mutableStateOf(false) }
    var edit by remember { mutableStateOf<EditMode?>(null) }
    var newTag by remember { mutableStateOf(false) }
    var editPoint by remember { mutableIntStateOf(-1) }

    val msgDeleted = stringResource(R.string.detail_deleted)
    val msgTrimmed = stringResource(R.string.detail_trimmed)
    val msgSplit = stringResource(R.string.detail_split_done)
    val msgMerged = stringResource(R.string.detail_merged)
    val msgFailed = stringResource(R.string.detail_edit_failed)
    val msgGpxSaved = stringResource(R.string.detail_gpx_saved)
    val shareTitle = stringResource(R.string.action_share)
    val labelDistance = stringResource(R.string.stat_distance)
    val labelDuration = stringResource(R.string.stat_duration)
    val labelAvg = stringResource(R.string.stat_avg_speed)
    val labelShareAvg = stringResource(R.string.share_avg_speed)
    val labelTop = stringResource(R.string.stat_max_speed)
    val labelFluidity = stringResource(R.string.stat_smoothness)

    val gpx = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/gpx+xml")) { uri ->
        if (uri != null) vm.exportGpx(uri) { ok -> undo.show(if (ok) msgGpxSaved else msgFailed) }
    }

    // The map keeps a fixed height (about 40% of the screen) while the stats scroll below it.
    val windowHeight = with(density) { LocalWindowInfo.current.containerSize.height.toDp() }
    val mapHeight = (windowHeight * 0.4f).coerceIn(240.dp, 420.dp)

    val item = state.item
    val trip = item?.trip
    val places = com.canis.hejje.ui.LocalPlaces.current
    val title = trip?.let { tripTitle(it, f, places) }.orEmpty()
    // A stop or leg tapped in the timeline: where the map flies to, and the stop's spot.
    var focus by remember { mutableStateOf<List<Pair<Double, Double>>?>(null) }
    // Naming a parked stop from the timeline.
    var naming by remember { mutableStateOf<TimelineEntry.Point?>(null) }
    var spot by remember { mutableStateOf<Pair<Double, Double>?>(null) }
    val highlightIndex = if (edit != null) editPoint else selected
    val highlight = spot ?: state.chart.takeIf { highlightIndex in 0 until it.size }?.let { it.lat[highlightIndex] to it.lon[highlightIndex] }

    Box(Modifier.fillMaxSize().background(colors.background)) {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxWidth().height(mapHeight).clipToBounds().background(palette.mapBackground)) {
                // The map is heavy to create, so it waits until the screen has finished sliding in
                // (no stutter during the transition), then fades in and draws the route.
                var mapReady by rememberSaveable { mutableStateOf(false) }
                LaunchedEffect(Unit) {
                    if (!mapReady) {
                        delay(MAP_AFTER_TRANSITION_MS)
                        mapReady = true
                    }
                }
                androidx.compose.animation.AnimatedVisibility(
                    visible = mapReady && state.routes.isNotEmpty(),
                    enter = androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(220)),
                    exit = androidx.compose.animation.ExitTransition.None,
                ) {
                    TripMap(
                        routes = state.routes, modifier = Modifier.fillMaxSize(),
                        bySpeed = bySpeed, byFuel = byFuel, markers = state.markers, highlight = highlight,
                        animate = true, description = stringResource(R.string.detail_map_description, title), focus = focus,
                    )
                }
                // The route's colour: speed, then fuel economy (trips with OBD fuel figures), then plain;
                // a small legend beside the chip shows the colour scale.
                Row(
                    Modifier.align(Alignment.BottomStart).padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Surface(
                        onClick = {
                            haptics.tick()
                            when {
                                byFuel -> vm.setRouteColour(bySpeed = false, byFuel = false)
                                bySpeed && hasFuel -> vm.setRouteColour(bySpeed = true, byFuel = true)
                                bySpeed -> vm.setRouteColour(bySpeed = false, byFuel = false)
                                else -> vm.setRouteColour(bySpeed = true, byFuel = false)
                            }
                        },
                        shape = CircleShape, color = colors.surfaceContainerLow.copy(alpha = 0.94f),
                    ) {
                        Text(
                            stringResource(
                                when { byFuel -> R.string.detail_colour_fuel; bySpeed -> R.string.detail_colour_speed; else -> R.string.detail_colour_plain },
                            ),
                            style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        )
                    }
                    if (byFuel || bySpeed) {
                        val scale = state.fuelScale
                        val (from, to) = if (byFuel) ObdFormat.scaleEnds(scale.frugal, scale.thirsty, state.obd?.fuelUnit ?: "L", f.miles)
                        // The speed scale is fixed at 0 to 120 km/h (75 mph).
                        else "0" to f.speed(120f / 3.6f)
                        val colours = if (byFuel) palette.fuelRamp else palette.speedRamp
                        // A learned fuel scale says so: its ends are this car's, not the fixed ones.
                        val yours = byFuel && scale.learned
                        val legend = when {
                            yours -> stringResource(R.string.detail_fuel_legend_yours, from, to)
                            byFuel -> stringResource(R.string.detail_fuel_legend, from, to)
                            else -> stringResource(R.string.detail_speed_legend, from, to)
                        }
                        Surface(shape = CircleShape, color = colors.surfaceContainerLow.copy(alpha = 0.94f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp).semantics(mergeDescendants = true) { contentDescription = legend },
                            ) {
                                if (yours) {
                                    Text(
                                        stringResource(R.string.detail_fuel_yours), style = MaterialTheme.typography.labelSmall,
                                        color = colors.onSurface, modifier = Modifier.padding(end = 6.dp),
                                    )
                                }
                                Text(from, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                                Box(
                                    Modifier.padding(horizontal = 5.dp).width(32.dp).height(4.dp).clip(RoundedCornerShape(2.dp))
                                        .background(Brush.horizontalGradient(colours)),
                                )
                                Text(to, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = ScreenPadding, end = ScreenPadding, top = 20.dp,
                    bottom = 32.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding(),
                ),
            ) {
                if (trip == null) return@LazyColumn
                item(key = "head") {
                    Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
                    Spacer(Modifier.height(4.dp))
                    val zone = ZoneId.systemDefault()
                    Text(
                        f.dayLabel(Insights.dayOf(trip.startTime, zone), LocalDate.now(zone)) + "  ·  " +
                            f.time(trip.startTime) + " – " + f.time(trip.endTime),
                        style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(14.dp))
                    StatRow {
                        val small = MaterialTheme.typography.titleMedium
                        StatTile(labelDistance, f.distanceValue(countUp(trip.distanceM.toFloat()).toDouble()) + " " + f.distanceUnit, Modifier.weight(1f), small)
                        StatTile(stringResource(R.string.stat_total_time), f.duration(countUp(trip.totalMs.toFloat()).toLong()), Modifier.weight(1f), small)
                        StatTile(stringResource(R.string.stat_moving), f.duration(countUp(trip.movingMs.toFloat()).toLong()), Modifier.weight(1f), small)
                    }
                    StatRow {
                        StatTile(labelAvg, f.speed(countUp(trip.avgMovingSpeed)), Modifier.weight(1f))
                        StatTile(stringResource(R.string.stat_max_speed), f.speed(trip.maxSpeed), Modifier.weight(1f))
                    }
                }
                // The car's figures, only with OBD on and for trips the adapter saw.
                val obdStats = if (state.settings.obdEnabled) state.obd else null
                if (obdStats != null) item(key = "obd") { ObdSections(obdStats, f) }
                item(key = "tags") {
                    SectionTitle(stringResource(R.string.detail_tags))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        state.allTags.forEach { tag ->
                            val on = item.tags.any { it.id == tag.id }
                            FilterChip(
                                selected = on, onClick = { haptics.tick(); vm.setTag(tag.name, !on) }, label = { Text(tag.name) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = colors.primaryContainer, selectedLabelColor = colors.onPrimaryContainer,
                                ),
                            )
                        }
                        FilterChip(
                            selected = false, onClick = { newTag = true }, label = { Text(stringResource(R.string.detail_new_tag)) },
                            leadingIcon = { Icon(HejjeIcons.Plus, null, Modifier.size(16.dp)) },
                        )
                    }
                }
                item(key = "note") {
                    var note by rememberSaveable(trip.id) { mutableStateOf(trip.note) }
                    LaunchedEffect(note) {
                        if (note != trip.note) {
                            delay(600)
                            vm.setNote(note)
                        }
                    }
                    // Leaving the trip (or scrolling the note away) before the pause above: save now.
                    val typed by rememberUpdatedState(note)
                    val saved by rememberUpdatedState(trip.note)
                    DisposableEffect(trip.id) {
                        onDispose { if (typed != saved) vm.setNote(typed) }
                    }
                    OutlinedTextField(
                        value = note, onValueChange = { note = it }, modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                        placeholder = { Text(stringResource(R.string.detail_note_hint)) }, minLines = 1, maxLines = 6,
                    )
                }
                val stats = state.stats
                if (stats != null) {
                    item(key = "chart") {
                        SectionTitle(stringResource(R.string.detail_speed_over_time))
                        SpeedChart(
                            state.chart.speeds, selected, onSelect = { if (it != selected) haptics.tick(); selected = it; spot = null }, formatter = f,
                            description = stringResource(R.string.detail_chart_description, f.speed(trip.avgMovingSpeed), f.speed(trip.maxSpeed)),
                        )
                        Text(
                            if (selected in 0 until state.chart.size) f.time(state.chart.times[selected]) else stringResource(R.string.detail_chart_hint),
                            style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp),
                        )
                    }
                    // Elevation under the speed: at least 20 m tall, so a flat road's GPS noise does not look like hills.
                    val known = state.elevation.filter { !it.isNaN() }
                    if (known.size >= 2) {
                        item(key = "elevation") {
                            val lo = known.min()
                            val hi = known.max()
                            val mid = (lo + hi) / 2f
                            val span = maxOf(20f, hi - lo)
                            val low = kotlin.math.floor((mid - span / 2f) / 10f) * 10f
                            val high = kotlin.math.ceil((mid + span / 2f) / 10f) * 10f
                            SectionTitle(stringResource(R.string.detail_elevation_over_time))
                            SeriesChart(
                                state.elevation, low, high, f.height(high), f.height(low),
                                stringResource(R.string.detail_elevation_chart_description, f.height(lo), f.height(hi)),
                            )
                        }
                    }
                    if (state.timeline.size > 2) {
                        item(key = "timeline") {
                            val names by vm.timelineNames.names.collectAsStateWithLifecycle()
                            val lookups = timelineLookups(state.timeline, trip.startPlace, trip.endPlace)
                            LaunchedEffect(lookups) { vm.timelineNames.lookUp(lookups) }
                            SectionTitle(stringResource(R.string.detail_timeline))
                            TripTimeline(
                                state.timeline, names, trip.startPlace, trip.endPlace, f,
                                onName = { naming = it }, onRemind = { haptics.tick(); vm.setRemind(it.id, it.rating < 0) },
                            ) { points, at ->
                                haptics.tick()
                                focus = points
                                spot = at
                            }
                        }
                    }
                    item(key = "stats") {
                        val events = remember(state.segments) { HardEvents.of(state.segments) }
                        StatsSections(stats, trip.baro, f, events) { e ->
                            // Show where it happened on the map.
                            spot = e?.let { it.lat to it.lon }
                            focus = e?.let { listOf(it.lat to it.lon) }
                        }
                    }
                }
            }
        }

        // Floating buttons over the map.
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 8.dp, vertical = 6.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            OverlayButton(HejjeIcons.Back, stringResource(R.string.action_back), onBack)
            Row {
                OverlayButton(HejjeIcons.Share, shareTitle) {
                    val t = trip ?: return@OverlayButton
                    haptics.confirm()
                    scope.launch {
                        val zones = vm.zones()
                        val bitmap = withContext(Dispatchers.Default) {
                            ShareCard.render(
                                context, state.segments.flatMap { PrivacyZones.trim(it.data.route, zones) },
                                // Place names could reveal a hidden place, so the card shows only the date and time.
                                date = Insights.dayOf(t.startTime, ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("EEE · d MMM yyyy")),
                                time = "${f.time(t.startTime)} – ${f.time(t.endTime)}",
                                distance = t.distanceM / if (f.miles) 1609.344 else 1000.0,
                                unit = f.distanceUnit.uppercase(),
                                stats = listOf(
                                    ShareCard.Stat(labelDuration, f.duration(t.totalMs)), ShareCard.Stat(labelShareAvg, f.speed(t.avgMovingSpeed)),
                                    ShareCard.Stat(labelTop, f.speed(t.maxSpeed)), ShareCard.Stat(labelFluidity, "${t.smoothness}/100"),
                                ),
                            )
                        }
                        runCatching { ShareCard.share(context, bitmap, shareTitle) }
                    }
                }
                Spacer(Modifier.width(8.dp))
                Box {
                    OverlayButton(HejjeIcons.More, stringResource(R.string.action_more)) { menu = true }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        @Composable
                        fun entry(text: Int, enabled: Boolean = true, action: () -> Unit) = DropdownMenuItem(
                            text = { Text(stringResource(text)) }, enabled = enabled, onClick = { menu = false; action() },
                        )
                        entry(R.string.detail_trim, state.chart.size > 2) { editPoint = 0; edit = EditMode.TRIM }
                        entry(R.string.detail_split, state.chart.size > 2) { editPoint = state.chart.size / 2; edit = EditMode.SPLIT }
                        state.previous?.let { p -> entry(R.string.detail_merge_previous) { vm.merge(p.id) { u -> haptics.confirm(); undo.show(if (u != null) msgMerged else msgFailed, u) } } }
                        state.next?.let { n -> entry(R.string.detail_merge_next) { vm.merge(n.id) { u -> haptics.confirm(); undo.show(if (u != null) msgMerged else msgFailed, u) } } }
                        entry(R.string.detail_part_stats, state.routes.isNotEmpty()) { onPart() }
                        entry(R.string.detail_measure_stretch, state.routes.isNotEmpty()) { onStretch() }
                        entry(R.string.replay_menu, state.routes.isNotEmpty()) { onReplay() }
                        entry(R.string.detail_export_gpx) {
                            val day = trip?.let { Insights.dayOf(it.startTime, ZoneId.systemDefault()) } ?: LocalDate.now()
                            gpx.launch("hejje-$day-${trip?.let { f.time(it.startTime).replace(":", "") }}.gpx")
                        }
                        entry(R.string.action_delete) { vm.delete { u -> haptics.confirm(); undo.show(if (u != null) msgDeleted else msgFailed, u) } }
                    }
                }
            }
        }
    }

    naming?.let { p ->
        StopNameSheet(onDismiss = { naming = null }) { purpose, name ->
            haptics.confirm()
            vm.nameStop(p, purpose, name)
            naming = null
        }
    }

    if (newTag) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { newTag = false },
            title = { Text(stringResource(R.string.detail_new_tag)) },
            text = { OutlinedTextField(name, { name = it.take(24) }, singleLine = true, placeholder = { Text(stringResource(R.string.detail_tag_name)) }) },
            confirmButton = {
                TextButton(enabled = name.isNotBlank(), onClick = { vm.setTag(name, true); newTag = false }) {
                    Text(stringResource(R.string.action_add), color = palette.accentText)
                }
            },
            dismissButton = { TextButton(onClick = { newTag = false }) { Text(stringResource(R.string.action_cancel), color = colors.onSurfaceVariant) } },
        )
    }

    val mode = edit
    if (mode != null && state.chart.size > 2) {
        val last = (state.chart.size - 1).toFloat()
        var range by remember(mode) { mutableStateOf(0f..last) }
        var cut by remember(mode) { mutableFloatStateOf(last / 2) }
        val sliderColors = SliderDefaults.colors(thumbColor = palette.accent, activeTrackColor = palette.accent)
        ModalBottomSheet(onDismissRequest = { edit = null }, containerColor = colors.surfaceContainerLow) {
            Column(Modifier.padding(horizontal = ScreenPadding).padding(bottom = 24.dp)) {
                Text(stringResource(if (mode == EditMode.TRIM) R.string.detail_trim else R.string.detail_split), style = MaterialTheme.typography.titleMedium)
                Text(
                    stringResource(if (mode == EditMode.TRIM) R.string.detail_trim_hint else R.string.detail_split_hint),
                    style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp, bottom = 16.dp),
                )
                if (mode == EditMode.TRIM) {
                    RangeSlider(
                        value = range, valueRange = 0f..last, colors = sliderColors,
                        onValueChange = {
                            editPoint = (if (it.start != range.start) it.start else it.endInclusive).roundToInt()
                            range = it
                        },
                    )
                    Text(
                        f.time(state.chart.times[range.start.roundToInt()]) + " – " + f.time(state.chart.times[range.endInclusive.roundToInt()]),
                        style = MaterialTheme.typography.titleMedium,
                    )
                } else {
                    Slider(value = cut, valueRange = 1f..(last - 1).coerceAtLeast(1f), colors = sliderColors, onValueChange = { cut = it; editPoint = it.roundToInt() })
                    Text(f.time(state.chart.times[cut.roundToInt()]), style = MaterialTheme.typography.titleMedium)
                }
                Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { edit = null }) { Text(stringResource(R.string.action_cancel), color = colors.onSurfaceVariant) }
                    TextButton(onClick = {
                        val t = trip ?: return@TextButton
                        haptics.confirm()
                        val from = if (range.start.roundToInt() == 0) t.startTime else state.chart.times[range.start.roundToInt()]
                        val to = if (range.endInclusive.roundToInt() >= state.chart.size - 1) t.endTime else state.chart.times[range.endInclusive.roundToInt()]
                        when (mode) {
                            EditMode.TRIM -> vm.trim(from, to) { u -> undo.show(if (u != null) msgTrimmed else msgFailed, u) }
                            EditMode.SPLIT -> vm.split(state.chart.times[cut.roundToInt()]) { u -> undo.show(if (u != null) msgSplit else msgFailed, u) }
                        }
                        edit = null
                    }) { Text(stringResource(R.string.action_apply), color = palette.accentText) }
                }
            }
        }
    }
}

/** "3 · up to 0.42 g": how many, and how hard the hardest was. */
@Composable
private fun hardLabel(count: Int, hardestG: Float): String =
    if (count == 0 || hardestG.isNaN()) count.toString() else stringResource(R.string.stat_hard_value, count, "%.2f".format(hardestG))

@Composable
private fun OverlayButton(icon: ImageVector, description: String, onClick: () -> Unit) {
    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.94f), shadowElevation = 1.dp) {
        IconButton(onClick = onClick) { Icon(icon, description, tint = MaterialTheme.colorScheme.onSurface) }
    }
}

/** Everything below the headline numbers; shared by a trip and a section of one (a stretch). */
@Composable
internal fun StatsSections(
    s: TripStats, baro: Boolean, f: Formatter,
    events: List<HardEvent> = emptyList(), onEvent: (HardEvent?) -> Unit = {},
) {
    var picked by remember(events) { mutableStateOf<HardEvent?>(null) }
    Column {
        SectionTitle(stringResource(R.string.detail_time))
        StatRow {
            StatTile(stringResource(R.string.stat_moving), f.duration(s.movingMs), Modifier.weight(1f))
            StatTile(stringResource(R.string.stat_idle), f.duration(s.idleMs), Modifier.weight(1f))
        }
        StatRow {
            StatTile(stringResource(R.string.stat_stopped), f.duration(s.stoppedMs), Modifier.weight(1f))
            StatTile(
                stringResource(R.string.stat_day_night),
                stringResource(R.string.stat_day_night_value, ((1 - s.nightShare) * 100).roundToInt(), (s.nightShare * 100).roundToInt()),
                Modifier.weight(1f),
            )
        }
        SectionTitle(stringResource(R.string.detail_speed_bands))
        BandBars(s.bandsMs.toList(), f)

        SectionTitle(stringResource(R.string.stat_stops))
        StatRow {
            StatTile(stringResource(R.string.stat_stop_count), pluralStringResource(R.plurals.stop_count, s.stops.size, s.stops.size), Modifier.weight(1f))
            StatTile(stringResource(R.string.stat_stop_time), f.duration(s.stopMs), Modifier.weight(1f))
        }

        SectionTitle(stringResource(R.string.detail_style))
        StatRow {
            StatTile(stringResource(R.string.stat_smoothness), stringResource(R.string.stat_smoothness_value, countUp(s.smoothness.toFloat()).roundToInt()), Modifier.weight(1f))
            StatTile(stringResource(R.string.stat_hard_braking), hardLabel(s.hardBrakes, s.hardestBrakeG), Modifier.weight(1f))
        }
        StatRow {
            StatTile(stringResource(R.string.stat_hard_accel), hardLabel(s.hardAccels, s.hardestAccelG), Modifier.weight(1f))
            if (!s.cornering.isNaN() && s.sensorShare >= 0.2f) {
                val label = when {
                    s.cornering < StatsCalculator.GENTLE_CORNERING -> R.string.cornering_gentle
                    s.cornering < StatsCalculator.FIRM_CORNERING -> R.string.cornering_moderate
                    else -> R.string.cornering_firm
                }
                StatTile(stringResource(R.string.stat_cornering), stringResource(label), Modifier.weight(1f))
            } else {
                Spacer(Modifier.weight(1f))
            }
        }
        Text(
            if (s.sensorShare >= 0.05f) stringResource(R.string.detail_sensor_note, (s.sensorShare * 100).roundToInt())
            else stringResource(R.string.detail_gps_note),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp),
        )
        // Every hard acceleration and braking by how hard it was; none, no graph.
        if (events.isNotEmpty()) {
            SectionTitle(stringResource(R.string.hard_chart_title))
            HardEventsChart(events, s.start, s.end, picked, { picked = it; onEvent(it) }, f)
        }

        SectionTitle(stringResource(R.string.detail_route_shape))
        RouteShapeTiles(s.shape, f)

        SectionTitle(stringResource(R.string.detail_elevation))
        if (s.altMin.isNaN()) {
            Text(stringResource(R.string.detail_no_elevation), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            StatRow {
                StatTile(stringResource(R.string.stat_gain), f.height(s.elevGain), Modifier.weight(1f))
                StatTile(stringResource(R.string.stat_loss), f.height(s.elevLoss), Modifier.weight(1f))
            }
            StatRow {
                StatTile(stringResource(R.string.stat_alt_min), f.height(s.altMin), Modifier.weight(1f))
                StatTile(stringResource(R.string.stat_alt_max), f.height(s.altMax), Modifier.weight(1f))
            }
            Text(
                stringResource(if (baro) R.string.detail_elevation_baro else R.string.detail_elevation_gps),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

/** Circuity and twistiness, with a line saying what the numbers mean. */
@Composable
internal fun RouteShapeTiles(shape: RouteShape, f: Formatter) {
    StatRow {
        StatTile(
            stringResource(R.string.stat_circuity),
            if (shape.circuity.isNaN()) stringResource(R.string.shape_round_trip) else String.format(LocalConfiguration.current.locales[0], "%.2f", shape.circuity),
            Modifier.weight(1f),
        )
        StatTile(
            stringResource(R.string.stat_twistiness),
            if (shape.twistiness.isNaN()) "–" else stringResource(twistLabel(shape.twistiness)),
            Modifier.weight(1f),
        )
    }
    val turning = if (shape.twistiness.isNaN()) "" else " " + stringResource(R.string.shape_turning, shape.twistiness.roundToInt())
    Text(
        when {
            shape.straightM < 0 -> stringResource(R.string.shape_unknown)
            shape.circuity.isNaN() -> stringResource(R.string.shape_round_trip_note) + turning
            else -> stringResource(R.string.shape_note, f.distance(shape.straightM)) + turning
        },
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp),
    )
}

@StringRes
internal fun twistLabel(degPerKm: Double): Int = when {
    degPerKm < RouteShape.STRAIGHT_MAX -> R.string.twist_straight
    degPerKm < RouteShape.MODERATE_MAX -> R.string.twist_moderate
    else -> R.string.twist_winding
}
