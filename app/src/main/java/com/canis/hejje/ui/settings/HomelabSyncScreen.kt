package com.canis.hejje.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.canis.hejje.R
import com.canis.hejje.data.BackupFrequency
import com.canis.hejje.data.HomelabSync
import com.canis.hejje.data.PullFrequency
import com.canis.hejje.data.StorageMode
import com.canis.hejje.ui.components.HejjeCard
import com.canis.hejje.ui.components.HejjeTopBar
import com.canis.hejje.ui.components.LocalContainer
import com.canis.hejje.ui.components.ScreenPadding
import com.canis.hejje.ui.components.SectionTitle
import com.canis.hejje.ui.rememberFormatter
import com.canis.hejje.ui.theme.LocalPalette
import kotlinx.coroutines.launch
import java.io.IOException

/**
 * Storage mode selector (Device storage only vs Device + Homelab) and controls for connecting
 * multiple phones to a self-hosted Hejje Homelab server (`server/server.py`) and transferring
 * data between device storage and the homelab.
 */
@Composable
fun HomelabSyncScreen(onBack: () -> Unit) {
    val container = LocalContainer.current
    val homelab = container.homelab
    val config by homelab.config.collectAsStateWithLifecycle()
    val status by homelab.status.collectAsStateWithLifecycle()
    val serverInfo by homelab.serverInfo.collectAsStateWithLifecycle()
    val pending by homelab.pending.collectAsStateWithLifecycle()
    val settings by container.settings.data.collectAsStateWithLifecycle()
    val f = rememberFormatter(settings.miles)
    val scope = rememberCoroutineScope()
    val res = LocalResources.current

    var serverUrl by rememberSaveable { mutableStateOf(config.serverUrl) }
    var token by remember { mutableStateOf("") }
    var driverName by rememberSaveable { mutableStateOf(config.driverName) }
    var deviceName by rememberSaveable { mutableStateOf(config.deviceName) }
    var wifiOnly by rememberSaveable { mutableStateOf(config.wifiOnly) }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    var pickFrequency by remember { mutableStateOf(false) }
    var pickPull by remember { mutableStateOf(false) }

    val reasons = mapOf(
        HomelabSync.Reason.BAD_URL to stringResource(R.string.homelab_bad_url),
        HomelabSync.Reason.BAD_TOKEN to stringResource(R.string.homelab_bad_token),
        HomelabSync.Reason.NOT_FOUND to stringResource(R.string.homelab_not_found),
        HomelabSync.Reason.NETWORK to stringResource(R.string.homelab_network),
        HomelabSync.Reason.NO_VAULT to stringResource(R.string.github_no_vault),
        HomelabSync.Reason.SERVER_ERROR to stringResource(R.string.homelab_server_error),
    )
    fun reasonOf(code: String) = runCatching { reasons[HomelabSync.Reason.valueOf(code)] }.getOrNull() ?: code

    val frequencies = listOf(
        BackupFrequency.AFTER_TRIP,
        BackupFrequency.DAILY,
        BackupFrequency.WEEKLY,
        BackupFrequency.MONTHLY,
        BackupFrequency.MANUAL,
    ).map { it to stringResource(homelabFrequencyLabel(it)) }

    val pulls = listOf(
        PullFrequency.DAILY,
        PullFrequency.WEEKLY,
        PullFrequency.MONTHLY,
        PullFrequency.OFF,
    ).map { it to stringResource(homelabPullLabel(it)) }

    val connectedText = stringResource(R.string.homelab_connected)
    val sentText = stringResource(R.string.homelab_transferred_up)
    val pulledNothingText = stringResource(R.string.homelab_transferred_none)
    val syncedText = stringResource(R.string.github_synced)
    val switchedDeviceText = stringResource(R.string.homelab_switched_device)

    fun syncSummary(s: HomelabSync.Synced): String = listOfNotNull(
        if (s.pulled > 0) res.getQuantityString(R.plurals.github_pulled, s.pulled, s.pulled) else syncedText,
        if (s.added + s.changed > 0) res.getQuantityString(R.plurals.homelab_uploaded, s.added + s.changed, s.added + s.changed) else null,
        if (s.conflicts > 0) res.getQuantityString(R.plurals.github_conflicts, s.conflicts, s.conflicts) else null,
    ).joinToString(" ")

    LaunchedEffect(config.connected) {
        if (config.connected) homelab.refreshInfo()
    }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        HejjeTopBar(stringResource(R.string.homelab_title), onBack = onBack)
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).imePadding().navigationBarsPadding()
                .padding(horizontal = ScreenPadding).padding(bottom = 32.dp),
        ) {
            Text(
                stringResource(R.string.homelab_intro),
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.padding(top = 8.dp),
            )

            // ---- Storage mode selector ----
            SectionTitle(stringResource(R.string.homelab_mode_title))
            HejjeCard(Modifier.fillMaxWidth()) {
                StorageModeOption(
                    title = stringResource(R.string.homelab_mode_device),
                    summary = stringResource(R.string.homelab_mode_device_summary),
                    selected = config.mode == StorageMode.DEVICE_ONLY,
                    onClick = {
                        homelab.setMode(StorageMode.DEVICE_ONLY)
                        result = switchedDeviceText
                    },
                )
                HorizontalDivider(
                    Modifier.padding(vertical = 8.dp),
                    color = MaterialTheme.colorScheme.outlineVariant,
                )
                StorageModeOption(
                    title = stringResource(R.string.homelab_mode_both),
                    summary = stringResource(R.string.homelab_mode_both_summary),
                    selected = config.mode == StorageMode.HOMELAB,
                    onClick = {
                        homelab.setMode(StorageMode.HOMELAB)
                        result = null
                    },
                )
            }

            // ---- Server connection ----
            if (config.mode == StorageMode.HOMELAB) {
                SectionTitle(stringResource(R.string.homelab_server_section))
                OutlinedTextField(
                    serverUrl,
                    { serverUrl = it },
                    Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text(stringResource(R.string.homelab_url)) },
                    placeholder = { Text("http://192.168.1.50:8420") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    token,
                    { token = it },
                    Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text(stringResource(R.string.github_token)) },
                    placeholder = {
                        Text(
                            if (config.hasToken) stringResource(R.string.github_token_saved)
                            else "hj_…",
                        )
                    },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    driverName,
                    { driverName = it },
                    Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text(stringResource(R.string.homelab_driver_name)) },
                    placeholder = { Text(stringResource(R.string.homelab_driver_name_hint)) },
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    deviceName,
                    { deviceName = it },
                    Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text(stringResource(R.string.homelab_device_name)) },
                    placeholder = { Text(stringResource(R.string.homelab_device_name_hint)) },
                )
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 8.dp).toggleable(wifiOnly, role = Role.Switch) { wifiOnly = it },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(R.string.github_wifi_only), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                    Switch(wifiOnly, onCheckedChange = null)
                }
                Text(
                    stringResource(R.string.homelab_security_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
                Button(
                    enabled = !busy && serverUrl.isNotBlank() && (token.isNotBlank() || config.hasToken),
                    onClick = {
                        val failed = homelab.save(serverUrl, token.ifBlank { null }, deviceName, wifiOnly, driverName)
                        token = ""
                        homelab.normalizeUrl(serverUrl)?.let { serverUrl = it }
                        if (failed != null) {
                            result = reasons[failed]
                            return@Button
                        }
                        busy = true
                        scope.launch {
                            val check = homelab.test()
                            result = when (check) {
                                is HomelabSync.Check.Ok -> {
                                    homelab.schedule(0)
                                    val name = check.info.serverName.ifBlank { serverUrl }
                                    String.format(connectedText, name)
                                }
                                is HomelabSync.Check.Failed -> reasons[check.reason]
                            }
                            busy = false
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(R.string.homelab_save_connect)) }
            }

            if (busy) CircularProgressIndicator(Modifier.padding(top = 16.dp).align(Alignment.CenterHorizontally))
            result?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 12.dp))
            }

            // ---- Connected devices & data transfer ----
            if (config.connected) {
                serverInfo?.let { info ->
                    SectionTitle(stringResource(R.string.homelab_devices_title))
                    HejjeCard(Modifier.fillMaxWidth()) {
                        Text(
                            stringResource(
                                R.string.homelab_server_stats,
                                info.serverName.ifBlank { config.serverUrl },
                                info.trips,
                                formatBytes(info.totalBytes),
                            ),
                            style = MaterialTheme.typography.titleSmall,
                        )
                        if (info.devices.isNotEmpty()) {
                            Spacer(Modifier.height(10.dp))
                            info.devices.forEachIndexed { idx, d ->
                                if (idx > 0) HorizontalDivider(
                                    Modifier.padding(vertical = 8.dp),
                                    color = MaterialTheme.colorScheme.outlineVariant,
                                )
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        val label = if (d.driverName.isNotBlank() && !d.driverName.equals(d.name, ignoreCase = true)) {
                                            "${d.driverName} · ${d.name}"
                                        } else {
                                            d.driverName.ifBlank { d.name }
                                        }
                                        Text(
                                            if (d.id == config.deviceId) stringResource(R.string.homelab_this_device, label) else label,
                                            style = MaterialTheme.typography.bodyLarge,
                                        )
                                        Text(
                                            if (d.lastSync > 0) {
                                                stringResource(
                                                    R.string.homelab_device_seen_sync,
                                                    f.relative(d.lastSync, System.currentTimeMillis()),
                                                    d.tripCount,
                                                )
                                            } else {
                                                stringResource(R.string.homelab_device_trips, d.tripCount)
                                            },
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                SectionTitle(stringResource(R.string.homelab_transfer_title))
                Text(
                    when {
                        status.at == 0L -> stringResource(R.string.homelab_never)
                        status.ok -> stringResource(R.string.homelab_last, f.relative(status.at, System.currentTimeMillis()), status.trips)
                        else -> stringResource(R.string.homelab_last_failed, reasonOf(status.message))
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                if (pending.count > 0) {
                    HejjeCard(Modifier.fillMaxWidth().padding(top = 12.dp)) {
                        Text(stringResource(R.string.github_pending_title), style = MaterialTheme.typography.titleSmall)
                        Text(
                            res.getQuantityString(R.plurals.github_pending_text, pending.count, pending.count),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                        val names = (pending.trips.values + pending.zones.values + pending.roads.values).filter { it.isNotBlank() }
                        if (names.isNotEmpty()) {
                            Text(
                                names.take(3).joinToString(" · ") + if (names.size > 3) " …" else "",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Button(enabled = !busy, onClick = { busy = true; scope.launch { homelab.confirmDeletes(); busy = false } }) {
                                Text(stringResource(R.string.github_pending_delete))
                            }
                            OutlinedButton(enabled = !busy, onClick = { busy = true; scope.launch { homelab.keepDeleted(); busy = false } }) {
                                Text(stringResource(R.string.github_pending_keep))
                            }
                        }
                    }
                }

                Spacer(Modifier.height(12.dp))
                Button(
                    enabled = !busy,
                    onClick = {
                        busy = true
                        scope.launch {
                            result = try {
                                syncSummary(homelab.syncBoth())
                            } catch (_: IOException) {
                                reasonOf(homelab.status.value.message)
                            }
                            busy = false
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(R.string.homelab_sync_both)) }

                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(
                        enabled = !busy,
                        onClick = {
                            busy = true
                            scope.launch {
                                result = try {
                                    val s = homelab.transferToHomelab()
                                    val count = s.added + s.changed
                                    if (count == 0) pulledNothingText else String.format(sentText, count)
                                } catch (_: IOException) {
                                    reasonOf(homelab.status.value.message)
                                }
                                busy = false
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text(stringResource(R.string.homelab_device_to_server)) }

                    OutlinedButton(
                        enabled = !busy,
                        onClick = {
                            busy = true
                            scope.launch {
                                result = try {
                                    val s = homelab.transferFromHomelab()
                                    if (s.pulled == 0) pulledNothingText
                                    else res.getQuantityString(R.plurals.github_pulled, s.pulled, s.pulled)
                                } catch (_: IOException) {
                                    reasonOf(homelab.status.value.message)
                                }
                                busy = false
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text(stringResource(R.string.homelab_server_to_device)) }
                }

                Spacer(Modifier.height(10.dp))
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 8.dp)
                        .toggleable(config.liveStream, role = Role.Switch) { homelab.setLiveStream(it) },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.homelab_live_stream), style = MaterialTheme.typography.bodyLarge)
                        Text(
                            stringResource(R.string.homelab_live_stream_summary),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(config.liveStream, onCheckedChange = null)
                }
                SettingRow(stringResource(R.string.homelab_push_label), stringResource(homelabFrequencyLabel(config.frequency)), inset = 0.dp) {
                    pickFrequency = true
                }
                SettingRow(stringResource(R.string.homelab_pull_label), stringResource(homelabPullLabel(config.pull)), inset = 0.dp) {
                    pickPull = true
                }
                Text(
                    stringResource(R.string.homelab_pull_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                TextButton(
                    onClick = {
                        homelab.disconnectAndForget()
                        serverUrl = ""
                        token = ""
                        result = null
                    },
                    modifier = Modifier.padding(top = 12.dp),
                ) {
                    Text(stringResource(R.string.homelab_forget))
                }
            }

            if (pickFrequency) {
                ChoiceDialog(
                    stringResource(R.string.homelab_push_label),
                    frequencies,
                    config.frequency,
                    onSelect = { homelab.setFrequency(it) },
                    onDismiss = { pickFrequency = false },
                )
            }
            if (pickPull) {
                ChoiceDialog(
                    stringResource(R.string.homelab_pull_label),
                    pulls,
                    config.pull,
                    onSelect = { homelab.setPull(it) },
                    onDismiss = { pickPull = false },
                )
            }
        }
    }
}

@Composable
private fun StorageModeOption(
    title: String,
    summary: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().selectable(selected = selected, role = Role.RadioButton, onClick = onClick).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(
            selected = selected,
            onClick = null,
            colors = RadioButtonDefaults.colors(selectedColor = LocalPalette.current.accent),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private fun formatBytes(bytes: Long): String = when {
    bytes < 1024L -> "$bytes B"
    bytes < 1024L * 1024L -> "%.1f KB".format(bytes / 1024.0)
    else -> "%.2f MB".format(bytes / (1024.0 * 1024.0))
}

private fun homelabFrequencyLabel(f: BackupFrequency) = when (f) {
    BackupFrequency.AFTER_TRIP -> R.string.backup_after_trip
    BackupFrequency.DAILY -> R.string.backup_daily
    BackupFrequency.WEEKLY -> R.string.backup_weekly
    BackupFrequency.MONTHLY -> R.string.backup_monthly
    BackupFrequency.MANUAL -> R.string.backup_manual
}

private fun homelabPullLabel(f: PullFrequency) = when (f) {
    PullFrequency.DAILY -> R.string.backup_daily
    PullFrequency.WEEKLY -> R.string.backup_weekly
    PullFrequency.MONTHLY -> R.string.backup_monthly
    PullFrequency.OFF -> R.string.backup_manual
}
