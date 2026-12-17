package com.canis.hejje.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.canis.hejje.R
import com.canis.hejje.auto.ChamberReading
import com.canis.hejje.auto.EngineMotion
import com.canis.hejje.data.CarPanel
import com.canis.hejje.data.SettingsData
import com.canis.hejje.obd.FuelType
import com.canis.hejje.obd.ObdAdapter
import com.canis.hejje.obd.ObdProfile
import com.canis.hejje.obd.ObdTransport
import com.canis.hejje.obd.Pid
import com.canis.hejje.obd.RpmLimit
import com.canis.hejje.ui.Routes
import com.canis.hejje.ui.components.HejjeCard
import com.canis.hejje.ui.components.HejjeIcons
import com.canis.hejje.ui.components.LocalContainer
import com.canis.hejje.ui.components.ScreenPadding
import com.canis.hejje.ui.components.label
import com.canis.hejje.ui.theme.LocalPalette
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt

private enum class ObdPicker { PANEL }

/**
 * The "Car data (OBD)" part of Settings: one switch while off; the adapters, connecting and the
 * car screen while on. Which adapter each car uses, and its engine, are set on the car in the Garage.
 */
@Composable
fun ObdSettings(s: SettingsData, onOpen: (String) -> Unit) {
    val container = LocalContainer.current
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    var picker by remember { mutableStateOf<ObdPicker?>(null) }
    var renaming by remember { mutableStateOf<ObdAdapter?>(null) }
    var removing by remember { mutableStateOf<ObdAdapter?>(null) }
    fun set(change: (SettingsData) -> SettingsData) {
        scope.launch { container.settings.update(change) }
    }

    SwitchRow(stringResource(R.string.obd_use), stringResource(R.string.obd_use_summary), s.obdEnabled) { v ->
        set { it.copy(obdEnabled = v) }
        // Turning it on for the first time: go straight to finding an adapter.
        if (v && s.adapters.isEmpty()) onOpen(Routes.OBD)
    }
    if (!s.obdEnabled) return

    for (a in s.adapters) {
        val users = s.vehicles.filter { !it.archived && s.adapterFor(it.id)?.id == a.id }.map { it.label(context) }
        AdapterCard(
            a, users,
            onCheck = { onOpen(Routes.obdCheck(a.address)) },
            onRename = { renaming = a },
            onRemove = { removing = a },
        )
    }
    SettingRow(
        stringResource(if (s.adapters.isEmpty()) R.string.obd_add else R.string.obd_add_another),
        stringResource(R.string.obd_add_summary), chevron = true,
    ) { onOpen(Routes.OBD) }
    if (s.adapters.isNotEmpty()) {
        SwitchRow(stringResource(R.string.obd_auto), stringResource(R.string.obd_auto_summary), s.obdAuto) { v -> set { it.copy(obdAuto = v) } }
    }
    SettingRow(stringResource(R.string.garage), stringResource(R.string.obd_cars_note), chevron = true) { onOpen(Routes.GARAGE) }
    // The chamber is offered only when the car reports what it needs (air, an oxygen sensor, the fuel system status).
    val profile = remember(s.obdAdaptersJson, s.obdProfile, s.vehiclesJson, s.lastVehicleId) { container.obd.profile(s, s.lastVehicleId) }
    val panels = CarPanel.entries.filter { it != CarPanel.CHAMBER || ChamberReading.supported(profile, s.car(s.lastVehicleId).fuel) }
    val panel = CarPanel.of(s.carPanel).takeIf { it in panels } ?: CarPanel.AUTOMATIC
    SettingRow(stringResource(R.string.obd_car_panel), panelLabel(panel, withSummary = true)) { picker = ObdPicker.PANEL }
    Text(
        stringResource(R.string.obd_read_only),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = ScreenPadding).padding(top = 4.dp, bottom = 8.dp),
    )

    when (picker) {
        ObdPicker.PANEL -> ChoiceDialog(
            stringResource(R.string.obd_car_panel), panels.map { it to panelLabel(it, withSummary = false) }, panel,
            onSelect = { v -> set { it.copy(carPanel = v.ordinal) } }, onDismiss = { picker = null },
        )
        null -> Unit
    }
    renaming?.let { a ->
        var name by remember(a.id) { mutableStateOf(a.name) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text(stringResource(R.string.obd_rename)) },
            text = { OutlinedTextField(name, { name = it.take(40) }, singleLine = true) },
            confirmButton = {
                TextButton(enabled = name.isNotBlank(), onClick = { container.obd.rename(a.id, name.trim()); renaming = null }) {
                    Text(stringResource(R.string.action_save), color = LocalPalette.current.accentText)
                }
            },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
    removing?.let { a ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text(stringResource(R.string.obd_remove_title, a.name)) },
            text = { Text(stringResource(R.string.obd_remove_text)) },
            confirmButton = {
                TextButton(onClick = { scope.launch { container.obd.forget(a.id) }; removing = null }) {
                    Text(stringResource(R.string.obd_remove), color = LocalPalette.current.accentText)
                }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

@Composable
private fun AdapterCard(a: ObdAdapter, users: List<String>, onCheck: () -> Unit, onRename: () -> Unit, onRemove: () -> Unit) {
    val palette = LocalPalette.current
    val profile = remember(a.profile) { a.profile() }
    HejjeCard(Modifier.fillMaxWidth().padding(horizontal = ScreenPadding, vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                a.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Chip(stringResource(if (ObdTransport.of(a.transport) == ObdTransport.BLE) R.string.obd_ble else R.string.obd_classic))
        }
        if (profile != null) {
            Text(
                "${profile.elm} · ${profile.protocolName}", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp),
            )
            Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(HejjeIcons.Ok, null, Modifier.size(18.dp), tint = palette.accentText)
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.obd_checked), style = MaterialTheme.typography.bodyMedium, color = palette.accentText, fontWeight = FontWeight.SemiBold)
                val readings = profile.pids.count { it % 0x20 != 0 }
                Text(" · " + pluralStringResource(R.plurals.obd_readings, readings, readings), style = MaterialTheme.typography.bodyMedium)
            }
            val checked = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(a.checkedAt))
            Text(
                stringResource(R.string.obd_last_checked, checked) + (profile.vin?.let { " · VIN …" + it.takeLast(4) } ?: ""),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            if (users.isEmpty()) stringResource(R.string.obd_used_by_none) else stringResource(R.string.obd_used_by, users.joinToString(", ")),
            style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 6.dp),
        )
        Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onCheck, contentPadding = PaddingValues(horizontal = 14.dp)) { Text(stringResource(R.string.obd_check_again)) }
            OutlinedButton(onClick = onRename, contentPadding = PaddingValues(horizontal = 14.dp)) { Text(stringResource(R.string.obd_rename)) }
            TextButton(onClick = onRemove) { Text(stringResource(R.string.obd_remove)) }
        }
    }
}

/** A small tag ("Classic BT", "Paired"), in the accent's light shade or neutral. */
@Composable
fun Chip(text: String, neutral: Boolean = false) {
    val scheme = MaterialTheme.colorScheme
    Text(
        text, style = MaterialTheme.typography.labelSmall,
        color = if (neutral) scheme.onSurfaceVariant else scheme.onPrimaryContainer,
        modifier = Modifier.background(if (neutral) scheme.surfaceVariant else scheme.primaryContainer, RoundedCornerShape(8.dp))
            .padding(horizontal = 7.dp, vertical = 2.dp),
    )
}

@Composable
private fun panelLabel(p: CarPanel, withSummary: Boolean): String = when (p) {
    CarPanel.AUTOMATIC -> stringResource(R.string.obd_car_panel_auto) + if (withSummary) " · " + stringResource(R.string.obd_car_panel_auto_summary) else ""
    CarPanel.ENGINE -> stringResource(R.string.obd_car_panel_engine)
    CarPanel.CHAMBER -> stringResource(R.string.obd_car_panel_chamber) + if (withSummary) " · " + stringResource(R.string.obd_car_panel_chamber_summary) else ""
    CarPanel.COMPASS -> stringResource(R.string.obd_car_panel_compass)
}

fun fuelLabel(f: FuelType) = when (f) {
    FuelType.PETROL -> R.string.obd_fuel_petrol
    FuelType.DIESEL -> R.string.obd_fuel_diesel
    FuelType.CNG -> R.string.obd_fuel_cng
}


/** "5,500" */
internal fun rpm(value: Int): String = "%,d".format(value)
