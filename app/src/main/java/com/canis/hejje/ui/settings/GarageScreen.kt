package com.canis.hejje.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.canis.hejje.R
import com.canis.hejje.ui.Routes
import com.canis.hejje.data.SettingsData
import com.canis.hejje.domain.BtDevice
import com.canis.hejje.domain.Garage
import com.canis.hejje.domain.Vehicle
import com.canis.hejje.domain.VehicleKind
import com.canis.hejje.recording.CarBluetooth
import com.canis.hejje.recording.HealthId
import com.canis.hejje.ui.components.EmptyState
import com.canis.hejje.ui.components.HejjeIcons
import com.canis.hejje.ui.components.HejjeTopBar
import com.canis.hejje.ui.components.LocalContainer
import com.canis.hejje.ui.components.ScreenPadding
import com.canis.hejje.ui.components.SectionTitle
import com.canis.hejje.ui.components.VehicleBadge
import com.canis.hejje.ui.components.icon
import com.canis.hejje.ui.components.label
import com.canis.hejje.ui.components.labelRes
import com.canis.hejje.ui.components.rememberHaptics
import com.canis.hejje.ui.rememberFormatter
import com.canis.hejje.ui.theme.LocalPalette
import kotlinx.coroutines.launch

/** How many trips each vehicle has and how far they went (passenger trips not counted). */
private data class VehicleTotals(val trips: Int, val metres: Double)

@Composable
private fun rememberTotals(): Map<Long, VehicleTotals> {
    val container = LocalContainer.current
    val trips by container.trips.trips.collectAsStateWithLifecycle(emptyList())
    val s by container.settings.data.collectAsStateWithLifecycle()
    return remember(trips, s.vehicles) {
        trips.filter { !it.trip.passenger }.groupBy { s.vehicle(it.trip.vehicleId).id }
            .mapValues { (_, l) -> VehicleTotals(l.size, l.sumOf { it.trip.distanceM }) }
    }
}

/** Settings › Garage: every vehicle, and adding one. */
@Composable
fun GarageScreen(onBack: () -> Unit, onVehicle: (Long) -> Unit) {
    val container = LocalContainer.current
    val s by container.settings.data.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val haptics = rememberHaptics()
    val totals = rememberTotals()
    val f = rememberFormatter(s.miles)
    var adding by rememberSaveable { mutableStateOf(false) }
    val active = s.vehicles.filter { !it.archived }
    val archived = s.vehicles.filter { it.archived }

    Column(Modifier.fillMaxSize()) {
        HejjeTopBar(stringResource(R.string.garage), onBack)
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
            items(active, key = { it.id }) { v -> GarageRow(v, s, totals[v.id], f::distance) { onVehicle(v.id) } }
            item(key = "add") {
                Row(
                    Modifier.fillMaxWidth().clickable { haptics.tick(); adding = true }.heightIn(min = 64.dp).padding(horizontal = ScreenPadding),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(HejjeIcons.Plus, null, Modifier.size(24.dp).padding(start = 8.dp), tint = LocalPalette.current.accent)
                    Spacer(Modifier.width(24.dp))
                    Text(stringResource(R.string.garage_add), style = MaterialTheme.typography.bodyLarge, color = LocalPalette.current.accentText)
                }
            }
            if (archived.isNotEmpty()) {
                item(key = "archived") { SectionTitle(stringResource(R.string.garage_archived), Modifier.padding(horizontal = ScreenPadding).padding(top = 16.dp)) }
                items(archived, key = { it.id }) { v -> GarageRow(v, s, totals[v.id], f::distance) { onVehicle(v.id) } }
            }
        }
    }
    if (adding) {
        NewVehicleDialog(
            onDismiss = { adding = false },
            onAdd = { kind, name ->
                adding = false
                val v = Vehicle(Garage.nextId(s.vehicles), name.trim(), kind)
                scope.launch {
                    container.settings.update { it.withVehicle(v) }
                    onVehicle(v.id)
                }
            },
        )
    }
}

@Composable
private fun GarageRow(v: Vehicle, s: SettingsData, totals: VehicleTotals?, distance: (Double) -> String, onClick: () -> Unit) {
    val kind = stringResource(v.kind.labelRes)
    val devices = v.devices.joinToString(", ") { it.name }
    val trips = if (totals == null) stringResource(R.string.vehicle_no_trips)
    else pluralStringResource(R.plurals.vehicle_trips, totals.trips, totals.trips, distance(totals.metres))
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 72.dp).padding(horizontal = ScreenPadding, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        VehicleBadge(v.kind)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(v.label(), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                listOf(kind, devices.ifBlank { null }, trips).filterNotNull().joinToString(" · "),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(HejjeIcons.ChevronRight, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** The four kinds as chips with their icons. */
@Composable
internal fun KindChips(selected: VehicleKind, onSelect: (VehicleKind) -> Unit, modifier: Modifier = Modifier) {
    val palette = LocalPalette.current
    androidx.compose.foundation.layout.FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        VehicleKind.entries.forEach { k ->
            FilterChip(
                selected = k == selected,
                onClick = { onSelect(k) },
                label = { Text(stringResource(k.labelRes)) },
                leadingIcon = { Icon(k.icon, null, Modifier.size(18.dp), tint = palette.accent) },
                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = palette.accent.copy(alpha = 0.16f)),
            )
        }
    }
}

@Composable
private fun NewVehicleDialog(onDismiss: () -> Unit, onAdd: (VehicleKind, String) -> Unit) {
    var kind by rememberSaveable { mutableStateOf(VehicleKind.MOTORBIKE) }
    var name by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.garage_new_title)) },
        text = {
            Column {
                KindChips(kind, { kind = it })
                OutlinedTextField(
                    name, { name = it.take(40) }, Modifier.fillMaxWidth().padding(top = 12.dp),
                    label = { Text(stringResource(R.string.vehicle_name)) }, singleLine = true,
                )
            }
        },
        confirmButton = { TextButton(onClick = { onAdd(kind, name) }) { Text(stringResource(R.string.action_add), color = LocalPalette.current.accentText) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/** One vehicle: its type, name, Bluetooth devices, and how its drives start and end. */
@Composable
fun VehicleScreen(id: Long, onBack: () -> Unit, onOpen: (String) -> Unit = {}) {
    val container = LocalContainer.current
    val context = LocalContext.current
    val s by container.settings.data.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val haptics = rememberHaptics()
    val totals = rememberTotals()
    val v = s.vehicles.firstOrNull { it.id == id }
    if (v == null) {
        Column(Modifier.fillMaxSize()) { HejjeTopBar(stringResource(R.string.garage), onBack) }
        return
    }
    val resume = rememberResumeTick()
    var refresh by remember { mutableIntStateOf(0) }
    var renaming by rememberSaveable { mutableStateOf(false) }
    var picking by rememberSaveable { mutableStateOf(false) }
    var stillPicker by rememberSaveable { mutableStateOf(false) }
    var sensitivityPicker by rememberSaveable { mutableStateOf(false) }
    val fix = rememberFixer(onCar = {}) { refresh++ }
    val link = rememberCarLinker { refresh++ }
    fun save(change: (Vehicle) -> Vehicle) = scope.launch { container.settings.update { it.withVehicle(change(it.vehicle(id))) } }
    val canDelete = totals[id] == null && s.vehicles.count { !it.archived } > 1 && v.id != Vehicle.FIRST_ID

    Column(Modifier.fillMaxSize()) {
        HejjeTopBar(v.label(), onBack)
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
            item(key = "type") {
                Column(Modifier.padding(horizontal = ScreenPadding)) {
                    SectionTitle(stringResource(R.string.vehicle_type))
                    KindChips(v.kind, { k -> haptics.tick(); save { it.copy(kind = k) } })
                }
                SettingRow(stringResource(R.string.vehicle_name), v.label()) { renaming = true }
            }
            item(key = "bt") {
                SectionTitle(stringResource(R.string.vehicle_bluetooth), Modifier.padding(horizontal = ScreenPadding).padding(top = 16.dp))
                Text(
                    stringResource(if (v.devices.isEmpty()) R.string.vehicle_bt_none else R.string.vehicle_bt_intro),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = ScreenPadding).padding(bottom = 4.dp),
                )
            }
            items(v.devices, key = { "d" + it.address }) { d ->
                val linked = remember(resume, refresh, d.address) { CarBluetooth.isLinked(context, d.address) }
                val others = s.vehicles.filter { it.id != id && !it.archived && it.hasDevice(d.address) }.map { it.label(context) }
                val canLink = CarBluetooth.supportsLink(context)
                Row(
                    Modifier.fillMaxWidth().clickable(enabled = canLink && !linked) { link(d.address) }
                        .heightIn(min = 56.dp).padding(start = ScreenPadding, end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(HejjeIcons.Bluetooth, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                        Text(d.name, style = MaterialTheme.typography.bodyLarge)
                        val notes = listOfNotNull(
                            if (canLink) stringResource(if (linked) R.string.vehicle_bt_linked else R.string.vehicle_bt_link) else null,
                            if (others.isNotEmpty()) stringResource(R.string.vehicle_bt_shared, others.joinToString(", ")) else null,
                        )
                        if (notes.isNotEmpty()) {
                            Text(notes.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    IconButton(onClick = {
                        haptics.tick()
                        // Unlink only when no other vehicle still listens for the device.
                        if (others.isEmpty()) CarBluetooth.unlink(context, d.address)
                        save { it.copy(devices = it.devices.filterNot { x -> x.address.equals(d.address, true) }) }
                    }) { Icon(HejjeIcons.Close, stringResource(R.string.vehicle_bt_remove, d.name), Modifier.size(20.dp)) }
                }
            }
            item(key = "bt-add") {
                SettingRow(stringResource(R.string.vehicle_bt_add)) {
                    if (CarBluetooth.hasPermission(context)) picking = true else fix(HealthId.BLUETOOTH_PERMISSION)
                }
            }
            item(key = "rules") {
                SectionTitle(stringResource(R.string.vehicle_start_end), Modifier.padding(horizontal = ScreenPadding).padding(top = 16.dp))
                if (v.devices.isNotEmpty()) {
                    SwitchRow(
                        stringResource(R.string.vehicle_start_bt),
                        if (!s.autoRecord) stringResource(R.string.vehicle_start_bt_off) else null,
                        v.autoStart,
                    ) { on -> save { it.copy(autoStart = on) } }
                    SwitchRow(stringResource(R.string.vehicle_end_bt), null, v.endOnDisconnect) { on -> save { it.copy(endOnDisconnect = on) } }
                }
                SettingRow(stringResource(R.string.vehicle_end_still), stillLabel(v.stillMin)) { stillPicker = true }
                Text(
                    stringResource(R.string.vehicle_end_still_note), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = ScreenPadding),
                )
            }
            item(key = "style") {
                SectionTitle(stringResource(R.string.detail_style), Modifier.padding(horizontal = ScreenPadding).padding(top = 16.dp))
                SettingRow(stringResource(R.string.settings_sensitivity), stringResource(sensitivityLabels[v.sensitivity.coerceIn(0, 2)])) { sensitivityPicker = true }
            }
            if (v.kind == VehicleKind.CAR && s.obdEnabled) item(key = "engine") {
                val f = com.canis.hejje.ui.rememberFormatter(s.miles)
                CarEngineSection(v, s, s.miles, f.distanceUnit, onAddAdapter = { onOpen(Routes.obdAdd(v.id)) })
            }
            item(key = "archive") {
                Spacer(Modifier.size(16.dp))
                if (v.archived) {
                    SettingRow(stringResource(R.string.vehicle_unarchive)) { save { it.copy(archived = false) } }
                } else if (s.vehicles.count { !it.archived } > 1) {
                    SettingRow(stringResource(R.string.vehicle_archive), stringResource(R.string.vehicle_archive_summary)) {
                        save { it.copy(archived = true) }
                        onBack()
                    }
                }
                if (canDelete) {
                    SettingRow(stringResource(R.string.vehicle_delete)) {
                        scope.launch {
                            container.settings.update { st -> st.copy(vehiclesJson = Garage.encode(st.vehicles.filter { it.id != id })) }
                        }
                        onBack()
                    }
                }
            }
        }
    }

    if (renaming) {
        var name by rememberSaveable { mutableStateOf(v.name) }
        AlertDialog(
            onDismissRequest = { renaming = false },
            title = { Text(stringResource(R.string.vehicle_name)) },
            text = { OutlinedTextField(name, { name = it.take(40) }, singleLine = true, placeholder = { Text(v.copy(name = "").label()) }) },
            confirmButton = {
                TextButton(onClick = { renaming = false; save { it.copy(name = name.trim()) } }) {
                    Text(stringResource(R.string.action_save), color = LocalPalette.current.accentText)
                }
            },
            dismissButton = { TextButton(onClick = { renaming = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
    if (picking) {
        val paired = remember(resume, refresh) { CarBluetooth.paired(context) }
        AlertDialog(
            onDismissRequest = { picking = false },
            title = { Text(stringResource(R.string.vehicle_bt_pick)) },
            text = {
                if (paired.isEmpty()) {
                    EmptyState(stringResource(R.string.car_none_paired))
                } else {
                    LazyColumn {
                        items(paired, key = { it.address }) { d ->
                            val chosen = v.hasDevice(d.address)
                            Row(
                                Modifier.fillMaxWidth().selectable(chosen, role = Role.Checkbox) {
                                    haptics.confirm()
                                    save {
                                        if (it.hasDevice(d.address)) it.copy(devices = it.devices.filterNot { x -> x.address.equals(d.address, true) })
                                        else it.copy(devices = it.devices + BtDevice(d.address, d.name))
                                    }
                                }.heightIn(min = 48.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                androidx.compose.material3.Checkbox(chosen, null)
                                Spacer(Modifier.width(12.dp))
                                Text(d.name, style = MaterialTheme.typography.bodyLarge)
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { picking = false; refresh++ }) { Text(stringResource(R.string.action_done), color = LocalPalette.current.accentText) } },
        )
    }
    if (stillPicker) {
        ChoiceDialog(
            stringResource(R.string.vehicle_end_still),
            Vehicle.STILL_CHOICES.map { it to stillLabel(it) },
            v.stillMin,
            { m -> stillPicker = false; save { it.copy(stillMin = m) } },
            { stillPicker = false },
        )
    }
    if (sensitivityPicker) {
        ChoiceDialog(
            stringResource(R.string.settings_sensitivity),
            (0..2).map { it to stringResource(sensitivityLabels[it]) },
            v.sensitivity,
            { x -> sensitivityPicker = false; save { it.copy(sensitivity = x) } },
            { sensitivityPicker = false },
        )
    }
}

@Composable
private fun stillLabel(minutes: Int): String =
    if (minutes == 0) stringResource(R.string.vehicle_end_still_never) else stringResource(R.string.vehicle_end_still_value, minutes)
