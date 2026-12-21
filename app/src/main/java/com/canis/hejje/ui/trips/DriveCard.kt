package com.canis.hejje.ui.trips

import com.canis.hejje.ui.components.label
import com.canis.hejje.ui.components.tripIcon
import com.canis.hejje.ui.components.tripLabel
import com.canis.hejje.ui.components.icon
import com.canis.hejje.domain.Vehicle
import com.canis.hejje.domain.Garage
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.canis.hejje.R
import com.canis.hejje.obd.EngineLimits
import com.canis.hejje.data.SettingsData
import com.canis.hejje.domain.Formatter
import com.canis.hejje.domain.Meal
import com.canis.hejje.domain.Places
import com.canis.hejje.domain.Totals
import com.canis.hejje.food.NextStop
import com.canis.hejje.obd.ObdLive
import com.canis.hejje.obd.ObdStatus
import com.canis.hejje.recording.LiveState
import com.canis.hejje.ui.LocalPlaces
import com.canis.hejje.ui.ObdFormat
import com.canis.hejje.ui.components.HejjeIcons
import com.canis.hejje.ui.components.PulsingDot
import com.canis.hejje.ui.theme.LocalPalette
import com.canis.hejje.ui.theme.Wordmark
import kotlinx.coroutines.delay

/** The drive card is dark in both themes: less glare in the car, and easy to read at night. */
internal object Drive {
    val panel = Color(0xFF16191B)
    val edge = Color.White.copy(alpha = 0.07f)
    val text = Color(0xFFECE9E6)
    val muted = Color(0xFFA8A39E)
    val window = Color(0xFF24282B)
    val accent = Color(0xFFFF7A33)
    val good = Color(0xFF6CCB8F)
    val goodBack = Color(0xFF16301F)
    val warn = Color(0xFFFFD98A)
    val warnBack = Color(0xFF4A3300)
}

/** Battery below this while the engine runs: the alternator is not charging it. */
private const val LOW_VOLTS = 12.5f

/** A reading that needs the driver, shown in place of the next stop; normal readings stay hidden. */
internal enum class EngineAlert { CHECK_ENGINE, HOT, BATTERY }

internal fun engineAlert(obd: ObdLive): EngineAlert? {
    val s = obd.sample ?: return null
    return when {
        obd.mil -> EngineAlert.CHECK_ENGINE
        !s.coolant.isNaN() && s.coolant >= EngineLimits.HOT_C -> EngineAlert.HOT
        !s.volts.isNaN() && !s.rpm.isNaN() && s.rpm > EngineLimits.CAUGHT_RPM && s.volts < LOW_VOLTS -> EngineAlert.BATTERY
        else -> null
    }
}

/** Revs as a share of the bar: the vehicle's highest RPM when set, else a typical 7,000 (a bike's 11,000). */
internal fun rpmShare(rpm: Float, maxRpm: Int, twoWheeler: Boolean = false): Float =
    if (rpm.isNaN()) 0f else (rpm / com.canis.hejje.obd.RpmLimit.top(maxRpm, twoWheeler)).coerceIn(0f, 1f)

/** Parked: this week's distance in words and one figure, where the car is, and a labelled Start. */
@Composable
internal fun IdleCard(week: Totals, settings: SettingsData, parkedPlace: String?, f: Formatter, onParked: () -> Unit, onStart: () -> Unit) {
    val dash = Dash
    val palette = LocalPalette.current
    val locale = LocalConfiguration.current.locales[0]
    Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 18.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.this_week).uppercase(locale),
                style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.4.sp),
                color = palette.accentText, maxLines = 1, modifier = Modifier.weight(1f),
            )
            Wordmark(TextStyle(fontSize = 22.sp, color = dash.text), dash.accent, Modifier.semantics { heading() })
        }
        Text(
            buildAnnotatedString {
                append(f.distanceValue(week.distanceM))
                withStyle(SpanStyle(fontSize = 16.sp, fontWeight = FontWeight.Medium)) { append(" " + f.distanceUnit) }
            },
            style = TextStyle(fontSize = 34.sp, fontWeight = FontWeight.Bold, fontFeatureSettings = "tnum", letterSpacing = (-0.5).sp),
            color = dash.text, maxLines = 1, modifier = Modifier.padding(top = 2.dp),
        )
        Text(
            if (week.trips == 0) stringResource(R.string.week_none)
            else stringResource(R.string.week_line, pluralStringResource(R.plurals.trip_count, week.trips, week.trips), f.duration(week.movingMs)),
            style = TextStyle(fontSize = 13.sp), color = dash.muted,
        )
        val lat = settings.parkedLat
        val lon = settings.parkedLon
        if (lat != null && lon != null) {
            // Keeps counting ("2 min ago" → "3 min ago") while the screen is open.
            var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
            LaunchedEffect(Unit) {
                while (true) {
                    delay(30_000)
                    now = System.currentTimeMillis()
                }
            }
            val ago = f.relative(settings.parkedAt, now)
            val mine = Places.placeAt(lat, lon, LocalPlaces.current)?.name
            val text = when {
                mine != null -> stringResource(R.string.parked_at, mine, ago)
                parkedPlace != null -> stringResource(R.string.parked_near, parkedPlace, ago)
                else -> stringResource(R.string.parked_only, ago)
            }
            Row(
                Modifier.fillMaxWidth().padding(top = 6.dp).clip(RoundedCornerShape(12.dp))
                    .clickable(onClickLabel = stringResource(R.string.parked_open), onClick = onParked)
                    .heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Indicator("P", lit = true)
                Text(text, Modifier.weight(1f).padding(start = 10.dp, end = 6.dp), style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium), color = dash.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Icon(HejjeIcons.ChevronRight, null, Modifier.size(18.dp), tint = dash.muted)
            }
        } else {
            Text(
                stringResource(if (settings.autoRecord && Garage.active(settings.vehicles).any { it.autoStart && it.devices.isNotEmpty() }) R.string.summary_idle_auto else R.string.summary_idle_setup),
                style = TextStyle(fontSize = 13.sp), color = dash.muted, modifier = Modifier.padding(top = 10.dp, bottom = 4.dp),
            )
        }
        Button(onClick = onStart, modifier = Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(min = 48.dp)) {
            Icon(HejjeIcons.Record, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.start_drive), style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold))
        }
    }
}

/**
 * Driving: one big number for a two-second glance, distance and time under it, and a single line
 * of context. With the adapter, revs as a thin bar and fuel use now; coolant, battery and the check
 * engine light speak up only when something is wrong.
 */
@Composable
internal fun DriveCard(
    live: LiveState, next: NextStop?, f: Formatter, onStop: () -> Unit, obd: ObdLive?, maxRpm: Int,
    vehicle: Vehicle = Vehicle.DEFAULT, onVehicle: () -> Unit = {},
) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(1_000)
        }
    }
    val engine = obd?.takeIf { it.status == ObdStatus.LIVE && it.sample != null }
    // With the adapter answering, the speed is the car's own. Otherwise GPS: none for too long shows
    // a dash; unsure, the digits go grey and TalkBack says "about".
    val carSpeed = engine?.sample?.speed?.takeUnless { it.isNaN() }?.div(3.6f)
    val uncertain = carSpeed == null && liveUncertain(live, now)
    val speed = carSpeed ?: live.speed.takeIf { live.hasFix && !live.gap }
    Column(Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, top = 6.dp, bottom = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PulsingDot(size = 7.dp)
            // "Recording · Pulsar": tap to change the vehicle, or to say you're a passenger.
            val head = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Medium)
            val name = if (vehicle.unset && !live.passenger) stringResource(R.string.vehicle_choose_short) else vehicle.tripLabel(live.passenger)
            Row(
                Modifier.weight(1f).padding(start = 2.dp, end = 8.dp).clip(RoundedCornerShape(8.dp))
                    .clickable(onClickLabel = stringResource(R.string.vehicle_choose), onClick = onVehicle)
                    .heightIn(min = 44.dp).padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(if (live.hasFix) R.string.drive_recording else R.string.notif_waiting_gps), style = head, color = Drive.text, maxLines = 1)
                Text("  ·  ", style = head, color = Drive.muted, maxLines = 1)
                Icon(vehicle.tripIcon(live.passenger), null, Modifier.size(16.dp), tint = Drive.accent)
                Spacer(Modifier.width(5.dp))
                Text(name, Modifier.weight(1f, fill = false), style = head, color = Drive.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            // "OBD" only when the speed shown is the car's own (some adapters give no speed).
            Signal(carSpeed != null, live.hasFix && !uncertain)
        }
        val described = when {
            speed == null -> stringResource(R.string.drive_speed_unknown)
            uncertain -> stringResource(R.string.drive_speed_unsure, f.speed(speed))
            else -> stringResource(R.string.drive_speed, f.speed(speed))
        }
        Text(
            speed?.let { f.speedValue(it) } ?: "–",
            Modifier.fillMaxWidth().padding(top = 4.dp).semantics { contentDescription = described },
            style = TextStyle(fontSize = 72.sp, lineHeight = 76.sp, fontWeight = FontWeight.Bold, fontFeatureSettings = "tnum", letterSpacing = (-1.5).sp, textAlign = TextAlign.Center),
            color = if (uncertain || speed == null) Drive.muted else Drive.text, maxLines = 1,
        )
        // The unit is already in the speed's description.
        Text(f.speedUnit, Modifier.fillMaxWidth().clearAndSetSemantics {}, style = TextStyle(fontSize = 13.sp, textAlign = TextAlign.Center), color = Drive.muted)
        if (engine != null) {
            val s = engine.sample!!
            // Only what the car reports: no rev bar without RPM, no fuel line without a way to work it out.
            val fuel = if (!engine.reports.fuel) null
            else if (!s.speed.isNaN() && s.speed > 5f) ObdFormat.economy(engine.economy, engine.fuelUnit, f.miles) else ObdFormat.flow(engine.perHour, engine.fuelUnit)
            val revs = engine.reports.rpm
            if (revs) {
                Box(Modifier.fillMaxWidth().padding(top = 12.dp).height(6.dp).clip(RoundedCornerShape(3.dp)).background(Drive.window)) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth(rpmShare(s.rpm, maxRpm, vehicle.kind.twoWheeler)).background(Drive.accent))
                }
            }
            if (revs || fuel != null) {
                Row(Modifier.fillMaxWidth().padding(top = if (revs) 6.dp else 12.dp)) {
                    Text(if (revs) ObdFormat.rpm(s.rpm) else "", Modifier.weight(1f), style = figure(13.sp, FontWeight.Medium), color = Drive.muted, maxLines = 1)
                    fuel?.let { Text(stringResource(R.string.drive_fuel_now, it), style = figure(13.sp, FontWeight.Medium), color = Drive.muted, maxLines = 1) }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 10.dp)) {
            val trip = f.distance(live.distanceM)
            val tripText = stringResource(R.string.cluster_trip_description, trip)
            Text(trip, Modifier.weight(1f).semantics { contentDescription = tripText }, style = figure(16.sp, FontWeight.SemiBold), color = Drive.text, maxLines = 1)
            Text(elapsed(now - live.startedAt), style = figure(16.sp, FontWeight.SemiBold), color = Drive.text, maxLines = 1)
        }
        val alert = engine?.let(::engineAlert)
        when {
            alert != null -> {
                val s = engine.sample!!
                Line(
                    HejjeIcons.Warning, null,
                    when (alert) {
                        EngineAlert.CHECK_ENGINE -> stringResource(R.string.drive_alert_check)
                        EngineAlert.HOT -> stringResource(R.string.drive_alert_hot, ObdFormat.temp(s.coolant))
                        EngineAlert.BATTERY -> stringResource(R.string.drive_alert_battery, ObdFormat.volts(s.volts))
                    },
                    warn = true,
                )
            }
            obd != null && obd.status == ObdStatus.LOST -> Line(
                null, stringResource(if (obd.connected) R.string.obd_lost_title else R.string.obd_missing_title),
                if (obd.connected) stringResource(R.string.obd_lost_text, obd.attempt) else stringResource(R.string.obd_missing_text),
                warn = false,
            )
            next != null -> {
                val left = (next.aheadM - (live.distanceM - next.atDriveM)).coerceAtLeast(0.0)
                val icon = when (Meal.of(next.purpose)) {
                    Meal.FOOD -> HejjeIcons.Food
                    Meal.COFFEE -> HejjeIcons.Coffee
                    null -> HejjeIcons.place("pin")
                }
                Line(icon, null, stringResource(R.string.cluster_next_stop) + " · " + next.name, warn = false, end = f.distance(left))
            }
        }
        OutlinedButton(
            onClick = onStop,
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp).heightIn(min = 48.dp),
            border = BorderStroke(1.5.dp, Drive.text),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = Drive.text),
        ) {
            Icon(HejjeIcons.Stop, null, Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.stop_drive), style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold))
        }
    }
}

private fun figure(size: TextUnit, weight: FontWeight) = TextStyle(fontSize = size, fontWeight = weight, fontFeatureSettings = "tnum")

/** Where speed comes from, in words (colour alone never says it): the car, GPS, or weak GPS. */
@Composable
private fun Signal(car: Boolean, gpsGood: Boolean) {
    val ok = car || gpsGood
    Text(
        stringResource(if (car) R.string.drive_signal_car else if (gpsGood) R.string.drive_signal_gps else R.string.drive_signal_weak),
        Modifier.clip(RoundedCornerShape(50)).background(if (ok) Drive.goodBack else Drive.warnBack).padding(horizontal = 9.dp, vertical = 3.dp),
        style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.SemiBold), color = if (ok) Drive.good else Drive.warn, maxLines = 1,
    )
}

/** The one line of context: a warning, the adapter's state, or the next saved stop. */
@Composable
private fun Line(icon: ImageVector?, title: String?, text: String, warn: Boolean, end: String? = null) {
    val fg = if (warn) Drive.warn else Drive.text
    Row(
        Modifier.fillMaxWidth().padding(top = 10.dp).clip(RoundedCornerShape(12.dp)).background(if (warn) Drive.warnBack else Drive.window)
            .padding(horizontal = 12.dp, vertical = 9.dp).semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(16.dp), tint = if (warn) Drive.warn else Drive.accent)
            Spacer(Modifier.width(8.dp))
        }
        Column(Modifier.weight(1f)) {
            if (title != null) Text(title, style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold), color = fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(text, style = TextStyle(fontSize = if (title != null) 12.sp else 13.sp, fontWeight = if (title != null) FontWeight.Normal else FontWeight.Medium), color = if (title != null) Drive.muted else fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (end != null) Text(end, Modifier.padding(start = 8.dp), style = figure(13.sp, FontWeight.Bold), color = Drive.accent, maxLines = 1)
    }
}
