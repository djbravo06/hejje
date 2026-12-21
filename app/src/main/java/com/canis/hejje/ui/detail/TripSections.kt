package com.canis.hejje.ui.detail

import com.canis.hejje.domain.VehicleKind
import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.canis.hejje.R
import com.canis.hejje.domain.Formatter
import com.canis.hejje.domain.HardEvent
import com.canis.hejje.domain.RouteShape
import com.canis.hejje.domain.StatsCalculator
import com.canis.hejje.domain.TripStats
import com.canis.hejje.ui.components.BandBars
import com.canis.hejje.ui.components.InfoTitle
import com.canis.hejje.ui.components.StatRow
import com.canis.hejje.ui.components.StatTile
import com.canis.hejje.ui.theme.LocalPalette
import kotlin.math.roundToInt

/*
 * The trip page's sections, in one fixed order: Timeline, Speed, Elevation, Driving style, (Engine),
 * Route. Each opens with its figures; how they are measured sits behind the title's ⓘ.
 * A part of a trip uses the same sections, so both pages read the same way.
 */

/** "3 · up to 0.42 g": how many, and how hard the hardest was. */
@Composable
internal fun hardLabel(count: Int, hardestG: Float, approx: Boolean = false): String =
    if (count == 0 || hardestG.isNaN()) count.toString()
    else stringResource(if (approx) R.string.stat_hard_value_approx else R.string.stat_hard_value, count, "%.2f".format(hardestG))

/** Where the time went: a bar of moving, idle and parked, then stops and night driving. */
@Composable
internal fun TimeSection(s: TripStats, f: Formatter, timeline: @Composable () -> Unit = {}) {
    val palette = LocalPalette.current
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    InfoTitle(stringResource(R.string.detail_timeline), stringResource(R.string.timeline_note))
    val parts = listOf(
        Triple(stringResource(R.string.stat_moving), s.movingMs, palette.accent),
        Triple(stringResource(R.string.stat_idle), s.idleMs, palette.accent.copy(alpha = 0.4f)),
        Triple(stringResource(R.string.stat_stopped), s.stoppedMs, muted.copy(alpha = 0.3f)),
    ).filter { it.second > 0 }
    val total = parts.sumOf { it.second }.coerceAtLeast(1)
    val said = parts.joinToString(", ") { "${it.first} ${f.duration(it.second)}" }
    Canvas(Modifier.fillMaxWidth().height(10.dp).clip(CircleShape).semantics { contentDescription = said }) {
        var x = 0f
        for ((_, ms, colour) in parts) {
            val w = size.width * ms / total
            drawRect(colour, Offset(x, 0f), Size(w, size.height))
            x += w
        }
    }
    FlowRow(Modifier.padding(top = 8.dp).clearAndSetSemantics {}, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        for ((label, ms, colour) in parts) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 2.dp)) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(colour))
                Spacer(Modifier.width(6.dp))
                Text("$label ${f.duration(ms)}", style = MaterialTheme.typography.bodySmall, color = muted)
            }
        }
    }
    StatRow {
        StatTile(
            stringResource(R.string.stat_stops),
            if (s.stops.isEmpty()) stringResource(R.string.stops_none) else stringResource(R.string.stops_value, s.stops.size, f.duration(s.stopMs)),
            Modifier.weight(1f),
        )
        StatTile(stringResource(R.string.stat_night), stringResource(R.string.percent, (s.nightShare * 100).roundToInt()), Modifier.weight(1f))
    }
    timeline()
}

/** The speed chart, then time spent in each speed band. */
@Composable
internal fun SpeedSection(s: TripStats, f: Formatter, chart: @Composable () -> Unit = {}) {
    InfoTitle(stringResource(R.string.detail_speed), stringResource(R.string.cruising_note))
    chart()
    Text(stringResource(R.string.detail_speed_bands), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 16.dp, bottom = 6.dp))
    BandBars(s.bandsMs.toList(), f, label = { "${f.band(it, s.kind)} ${f.speedUnit}" })
}

/** The height chart, then climb, descent and the lowest and highest points. */
@Composable
internal fun ElevationSection(s: TripStats, baro: Boolean, f: Formatter, chart: @Composable () -> Unit = {}) {
    InfoTitle(
        stringResource(R.string.detail_elevation),
        if (s.altMin.isNaN()) null else stringResource(if (baro) R.string.detail_elevation_baro else R.string.detail_elevation_gps),
    )
    if (s.altMin.isNaN()) {
        Text(stringResource(R.string.detail_no_elevation), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    chart()
    StatRow {
        StatTile(stringResource(R.string.stat_gain), f.height(s.elevGain), Modifier.weight(1f))
        StatTile(stringResource(R.string.stat_loss), f.height(s.elevLoss), Modifier.weight(1f))
    }
    StatRow {
        StatTile(stringResource(R.string.stat_alt_min), f.height(s.altMin), Modifier.weight(1f))
        StatTile(stringResource(R.string.stat_alt_max), f.height(s.altMax), Modifier.weight(1f))
    }
}

/** Fluidity and cornering, then every hard acceleration and braking by how hard it was. */
@Composable
internal fun StyleSection(
    s: TripStats, f: Formatter, events: List<HardEvent>,
    picked: HardEvent? = null, onPick: (HardEvent?) -> Unit = {}, cursorAt: Long? = null, passenger: Boolean = false,
    unset: Boolean = false,
) {
    if (passenger || unset) {
        // Someone else drove: nothing here would describe you. Or the vehicle is not said yet, and
        // what counts as hard braking depends on it.
        InfoTitle(stringResource(R.string.detail_style), null)
        Text(
            stringResource(if (passenger) R.string.detail_passenger else R.string.detail_style_unset),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }
    val kind = s.kind
    // Only the phone's motion sensors measure g directly; from GPS alone it is worked out, so approximate.
    val approx = kind.twoWheeler || s.sensorShare < 0.05f
    InfoTitle(
        stringResource(R.string.detail_style),
        when {
            kind == VehicleKind.BICYCLE -> stringResource(R.string.detail_bicycle_note)
            kind.twoWheeler -> stringResource(R.string.detail_two_wheeler_note)
            s.sensorShare >= 0.05f -> stringResource(R.string.detail_sensor_note, (s.sensorShare * 100).roundToInt())
            else -> stringResource(R.string.detail_gps_note)
        },
    )
    StatRow {
        // Fluidity rests on how smoothly speed changes; a bicycle's pedalling makes that meaningless.
        when (kind) {
            VehicleKind.CAR -> StatTile(stringResource(R.string.stat_smoothness), stringResource(R.string.stat_smoothness_value, s.smoothness), Modifier.weight(1f))
            VehicleKind.BICYCLE -> {}
            else -> StatTile(stringResource(R.string.stat_smoothness), stringResource(R.string.fluidity_approx, s.smoothness), Modifier.weight(1f))
        }
        if (kind.twoWheeler) {
            StatTile(
                stringResource(R.string.stat_lean),
                if (s.lean.isNaN()) stringResource(R.string.not_measured) else stringResource(R.string.lean_value, s.lean.roundToInt()),
                Modifier.weight(1f),
            )
            if (kind == VehicleKind.BICYCLE) Spacer(Modifier.weight(1f))
        } else if (!s.cornering.isNaN() && s.sensorShare >= 0.2f) {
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
    if (kind.twoWheeler && !s.lean.isNaN()) {
        Text(stringResource(R.string.lean_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
    }
    val accelText = if (kind.motorised) hardLabel(s.hardAccels, s.hardestAccelG, approx) else stringResource(R.string.not_measured)
    val brakeText = hardLabel(s.hardBrakes, s.hardestBrakeG, approx)
    if (events.isEmpty() && s.hardAccels + s.hardBrakes == 0) {
        Text(stringResource(R.string.hard_none), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
    } else if (events.isEmpty()) {
        // Counted, but without the moments (a part of a trip): the counts alone.
        StatRow {
            StatTile(stringResource(R.string.hard_accel_short), accelText, Modifier.weight(1f))
            StatTile(stringResource(R.string.hard_brake_short), brakeText, Modifier.weight(1f))
        }
    } else {
        Spacer(Modifier.height(8.dp))
        HardEventsChart(
            events, s.start, s.end, picked, onPick, f,
            accelLabel = stringResource(R.string.hard_accel_short) + "  " + accelText,
            brakeLabel = stringResource(R.string.hard_brake_short) + "  " + brakeText,
            cursorAt = cursorAt,
        )
    }
}

/** How directly and how twistily the road went, in plain words. */
@Composable
internal fun RouteSection(shape: RouteShape, f: Formatter) {
    val turning = if (shape.twistiness.isNaN()) "" else " " + stringResource(R.string.shape_turning, shape.twistiness.roundToInt())
    InfoTitle(
        stringResource(R.string.detail_route),
        when {
            shape.straightM < 0 -> stringResource(R.string.shape_unknown)
            shape.circuity.isNaN() -> stringResource(R.string.shape_round_trip_note) + turning
            else -> stringResource(R.string.shape_note, f.distance(shape.straightM)) + turning
        },
    )
    RouteShapeTiles(shape)
}

@Composable
internal fun RouteShapeTiles(shape: RouteShape) {
    StatRow {
        StatTile(
            stringResource(R.string.stat_vs_straight),
            if (shape.circuity.isNaN()) stringResource(R.string.shape_round_trip)
            else stringResource(R.string.times_value, String.format(LocalConfiguration.current.locales[0], "%.1f", shape.circuity)),
            Modifier.weight(1f),
        )
        StatTile(
            stringResource(R.string.stat_bends),
            if (shape.twistiness.isNaN()) "–" else stringResource(twistLabel(shape.twistiness)),
            Modifier.weight(1f),
        )
    }
}

@StringRes
internal fun twistLabel(degPerKm: Double): Int = when {
    degPerKm < RouteShape.STRAIGHT_MAX -> R.string.twist_straight
    degPerKm < RouteShape.MODERATE_MAX -> R.string.twist_moderate
    else -> R.string.twist_winding
}

/** "≈ 55 km/h", or a dash when there was too little driving to tell. */
@Composable
internal fun cruisingText(mps: Float?, f: Formatter): String =
    if (mps == null || mps.isNaN()) "–" else stringResource(R.string.approx_value, f.speed(mps))


/** A part of a trip: the same sections as a whole trip, in the same order, without the charts. */
@Composable
internal fun StatsSections(s: TripStats, baro: Boolean, f: Formatter, passenger: Boolean = false, unset: Boolean = false) {
    Column {
        TimeSection(s, f)
        SpeedSection(s, f)
        ElevationSection(s, baro, f)
        StyleSection(s, f, emptyList(), passenger = passenger, unset = unset)
        RouteSection(s.shape, f)
    }
}
