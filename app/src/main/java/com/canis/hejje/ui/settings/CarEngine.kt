package com.canis.hejje.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.canis.hejje.R
import com.canis.hejje.auto.EngineMotion
import com.canis.hejje.data.SettingsData
import com.canis.hejje.domain.Vehicle
import com.canis.hejje.obd.FuelScale
import com.canis.hejje.obd.FuelType
import com.canis.hejje.ui.ObdFormat
import com.canis.hejje.obd.ObdReports
import com.canis.hejje.obd.Pid
import com.canis.hejje.obd.RpmLimit
import com.canis.hejje.ui.components.LocalContainer
import com.canis.hejje.ui.components.ScreenPadding
import com.canis.hejje.ui.components.SectionTitle
import com.canis.hejje.ui.components.label
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

private enum class EnginePicker { ADAPTER, FUEL, ENGINE, CYLINDERS, MAX_RPM, GREEN, RED }

/** Adds a new adapter for [Vehicle] (it uses it once checked). */
const val ADD_ADAPTER = -1L

/**
 * A car's or bike's OBD adapter and engine in the Garage: which adapter (shared with other
 * vehicles or its own), fuel, engine size, cylinders, highest RPM, fuel colours and the learned
 * speed correction. Bikes get bike choices (1 to 4 cylinders, higher revs, smaller engines).
 */
@Composable
fun CarEngineSection(v: Vehicle, s: SettingsData, miles: Boolean, distanceUnit: String, onAddAdapter: () -> Unit) {
    val container = LocalContainer.current
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var picker by rememberSaveable { mutableStateOf<EnginePicker?>(null) }
    fun save(change: (Vehicle) -> Vehicle) = scope.launch { container.settings.update { it.withVehicle(v.id, change) } }
    val car = s.car(v.id)
    val bike = v.kind.twoWheeler
    val engineSizes = if (bike) BIKE_ENGINE_SIZES else ENGINE_SIZES
    val cylinderChoices = if (bike) BIKE_CYLINDERS else CYLINDERS
    val maxRpms = if (bike) BIKE_MAX_RPMS else MAX_RPMS
    val defaultGreen = if (bike) FuelScale.BIKE_GREEN else FuelScale.GREEN
    val defaultRed = if (bike) FuelScale.BIKE_RED else FuelScale.RED
    val adapter = s.adapterFor(v.id)
    val profile = remember(adapter?.profile) { adapter?.profile() }
    val unit = car.fuel.unit
    fun economy(kmPerUnit: Int) = ObdFormat.wholeEconomy(kmPerUnit.toFloat(), unit, miles).let { (n, u) -> "$n $u" }

    Column {
        SectionTitle(stringResource(R.string.vehicle_engine), Modifier.padding(horizontal = ScreenPadding).padding(top = 16.dp))
        val others = adapter?.let { a -> s.vehicles.filter { it.id != v.id && !it.archived && s.adapterFor(it.id)?.id == a.id }.map { it.label(context) } }.orEmpty()
        SettingRow(
            stringResource(R.string.vehicle_adapter),
            (adapter?.name ?: stringResource(R.string.vehicle_adapter_none)) +
                if (others.isNotEmpty()) " · " + stringResource(R.string.vehicle_adapter_shared, others.joinToString(", ")) else "",
        ) { picker = EnginePicker.ADAPTER }
        // What this adapter's car never reports: said once here, and its settings left out below.
        val reports = profile?.reports ?: ObdReports.ALL
        val missing = listOfNotNull(
            stringResource(R.string.obd_missing_speed).takeIf { !reports.speed },
            stringResource(R.string.obd_missing_rpm).takeIf { !reports.rpm },
            stringResource(R.string.obd_missing_coolant).takeIf { !reports.coolant },
            stringResource(R.string.obd_missing_fuel).takeIf { !reports.fuel },
        )
        if (missing.isNotEmpty()) {
            Text(
                stringResource(R.string.obd_missing, missing.joinToString(", ")), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = ScreenPadding).padding(bottom = 8.dp),
            )
        }
        if (reports.fuel) {
                SettingRow(stringResource(R.string.obd_fuel), stringResource(R.string.obd_fuel_summary, stringResource(fuelLabel(car.fuel)))) { picker = EnginePicker.FUEL }
        }
        // Only cars without an air flow sensor (or the engine's own fuel rate) need the engine size.
        if (reports.fuel && (profile == null || !profile.has(Pid.MAF) && !profile.has(Pid.FUEL_RATE))) {
            SettingRow(stringResource(R.string.obd_engine), stringResource(R.string.obd_engine_summary, car.engineCc)) { picker = EnginePicker.ENGINE }
        }
        SettingRow(stringResource(R.string.obd_cylinders), stringResource(R.string.obd_cylinders_summary, car.cylinders)) { picker = EnginePicker.CYLINDERS }
        if (reports.rpm) SettingRow(
            stringResource(R.string.obd_max_rpm),
            if (car.maxRpm > 0) stringResource(R.string.obd_max_rpm_summary, rpm(car.maxRpm), rpm(RpmLimit.of(car.maxRpm).roundToInt()))
            else stringResource(R.string.obd_max_rpm_unset, rpm(car.rpmLimit.roundToInt())),
        ) { picker = EnginePicker.MAX_RPM }
        if (adapter != null && reports.speed) {
            val pct = (car.speedScale - 1f) * 100f
            SettingRow(
                stringResource(R.string.obd_speed),
                if (car.speedScaleCount < LEARNED_AFTER) stringResource(R.string.obd_speed_learning)
                else stringResource(R.string.obd_speed_summary, (if (pct >= 0) "+" else "−") + "%.1f".format(abs(pct))),
            ) {}
        }
        // Fuel colours: auto-adjusted to this car's own trips, or the green and red set here.
        val scale = car.fuelScale
        val green = scale.frugal.roundToInt()
        val red = scale.thirsty.roundToInt()
        if (reports.fuel) {
        val distance = "${(FuelScale.MIN_METRES / if (miles) 1609.344 else 1000.0).roundToInt()} $distanceUnit"
        SwitchRow(
            stringResource(R.string.settings_fuel_auto),
            pluralStringResource(R.plurals.settings_fuel_auto_summary, FuelScale.TRIPS, FuelScale.TRIPS, distance),
            car.fuelLearned,
        ) { on -> save { it.copy(fuelLearned = on) } }
        val whenOff = if (car.fuelLearned) " · " + stringResource(R.string.settings_fuel_when_off) else ""
        SettingRow(stringResource(R.string.settings_fuel_green), stringResource(R.string.settings_fuel_green_value, economy(green)) + whenOff) { picker = EnginePicker.GREEN }
        SettingRow(stringResource(R.string.settings_fuel_red), stringResource(R.string.settings_fuel_red_value, economy(red)) + whenOff) { picker = EnginePicker.RED }
        }
        Text(
            stringResource(R.string.vehicle_engine_note), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = ScreenPadding),
        )

        when (picker) {
            EnginePicker.ADAPTER -> ChoiceDialog(
                stringResource(R.string.vehicle_adapter),
                listOf(0L to stringResource(R.string.vehicle_adapter_none)) + s.adapters.map { it.id to it.name } +
                    (ADD_ADAPTER to stringResource(R.string.vehicle_adapter_add)),
                adapter?.id ?: 0L,
                onSelect = { id ->
                    when (id) {
                        ADD_ADAPTER -> onAddAdapter()
                        0L -> save { it.copy(obd = false) }
                        else -> save { it.copy(obd = true, adapterId = id) }
                    }
                },
                onDismiss = { picker = null },
            )
            EnginePicker.FUEL -> ChoiceDialog(
                stringResource(R.string.obd_fuel), FuelType.entries.map { it to stringResource(fuelLabel(it)) }, car.fuel,
                onSelect = { f -> save { it.copy(fuelType = f.ordinal) } }, onDismiss = { picker = null },
            )
            EnginePicker.ENGINE -> ChoiceDialog(
                stringResource(R.string.obd_engine), engineSizes.map { it to stringResource(R.string.obd_engine_cc, it) }, car.engineCc,
                onSelect = { cc -> save { it.copy(engineCc = cc) } }, onDismiss = { picker = null },
            )
            EnginePicker.CYLINDERS -> ChoiceDialog(
                stringResource(R.string.obd_cylinders), cylinderChoices.map { it to it.toString() }, car.cylinders,
                onSelect = { n -> save { it.copy(cylinders = n) } }, onDismiss = { picker = null },
            )
            EnginePicker.MAX_RPM -> ChoiceDialog(
                stringResource(R.string.obd_max_rpm),
                maxRpms.map { it to if (it == 0) stringResource(R.string.obd_max_rpm_none) else stringResource(R.string.obd_max_rpm_value, rpm(it)) },
                car.maxRpm.takeIf { it in maxRpms } ?: 0,
                onSelect = { r -> save { it.copy(maxRpm = r) } }, onDismiss = { picker = null },
            )
            // Choosing a colour's value turns auto-adjust off, so the value chosen is the one used.
            EnginePicker.GREEN -> ChoiceDialog(
                stringResource(R.string.settings_fuel_green),
                (red + FuelScale.MIN_GAP..maxOf(if (bike) FuelScale.HIGHEST else FuelScale.CAR_HIGHEST, red + FuelScale.MIN_GAP)).map { n ->
                    n to if (n == defaultGreen) stringResource(R.string.settings_fuel_default, economy(n)) else economy(n)
                },
                green, { n -> save { it.copy(fuelGreen = n, fuelRed = red, fuelLearned = false) } }, { picker = null },
            )
            EnginePicker.RED -> ChoiceDialog(
                stringResource(R.string.settings_fuel_red),
                (FuelScale.LOWEST..green - FuelScale.MIN_GAP).map { n ->
                    n to if (n == defaultRed) stringResource(R.string.settings_fuel_default, economy(n)) else economy(n)
                },
                red, { n -> save { it.copy(fuelRed = n, fuelGreen = green, fuelLearned = false) } }, { picker = null },
            )
            null -> Unit
        }
    }
}

private const val LEARNED_AFTER = 30
private val CYLINDERS = (2..EngineMotion.MAX_CYLINDERS).toList()
private val ENGINE_SIZES = listOf(800, 1000, 1200, 1500, 1800, 2000, 2500, 3000)
private val MAX_RPMS = listOf(0) + (4000..9000 step 500)
// Motorbikes and scooters: one to four cylinders, smaller engines, higher revs.
private val BIKE_CYLINDERS = (1..4).toList()
private val BIKE_ENGINE_SIZES = listOf(100, 110, 125, 150, 160, 200, 250, 300, 350, 400, 500, 650, 750, 1000, 1300)
private val BIKE_MAX_RPMS = listOf(0) + (6000..16000 step 500)
