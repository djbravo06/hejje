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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.canis.hejje.R
import com.canis.hejje.data.BackupFrequency
import com.canis.hejje.data.PullFrequency
import com.canis.hejje.data.GithubBackup
import com.canis.hejje.data.GithubError
import com.canis.hejje.ui.components.HejjeCard
import com.canis.hejje.ui.components.HejjeTopBar
import com.canis.hejje.ui.components.LocalContainer
import com.canis.hejje.ui.components.ScreenPadding
import com.canis.hejje.ui.components.SectionTitle
import com.canis.hejje.ui.rememberFormatter
import kotlinx.coroutines.launch
import java.io.IOException

/**
 * Settings for the backup to a private GitHub repository: which repository, the access token
 * (kept encrypted on the phone, never shown again), Wi-Fi only, and back up or restore now.
 */
@Composable
fun GithubBackupScreen(onBack: () -> Unit) {
    val container = LocalContainer.current
    val github = container.github
    val config by github.config.collectAsStateWithLifecycle()
    val status by github.status.collectAsStateWithLifecycle()
    val pending by github.pending.collectAsStateWithLifecycle()
    val settings by container.settings.data.collectAsStateWithLifecycle()
    val f = rememberFormatter(settings.miles)
    val scope = rememberCoroutineScope()
    var repo by rememberSaveable { mutableStateOf(config.repo) }
    var token by remember { mutableStateOf("") }
    var wifiOnly by rememberSaveable { mutableStateOf(config.wifiOnly) }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    var pickFrequency by remember { mutableStateOf(false) }
    var pickPull by remember { mutableStateOf(false) }
    val reasons = mapOf(
        GithubBackup.Reason.BAD_TOKEN to stringResource(R.string.github_bad_token),
        GithubBackup.Reason.NOT_FOUND to stringResource(R.string.github_not_found),
        GithubBackup.Reason.NO_WRITE to stringResource(R.string.github_no_write),
        GithubBackup.Reason.PUBLIC to stringResource(R.string.github_public),
        GithubBackup.Reason.BAD_REPO to stringResource(R.string.github_bad_repo),
        GithubBackup.Reason.NETWORK to stringResource(R.string.github_network),
        GithubBackup.Reason.NO_VAULT to stringResource(R.string.github_no_vault),
        GithubBackup.Reason.RATE_LIMIT to stringResource(R.string.github_rate_limit),
    )
    val frequencies = listOf(BackupFrequency.AFTER_TRIP, BackupFrequency.DAILY, BackupFrequency.WEEKLY, BackupFrequency.MONTHLY, BackupFrequency.MANUAL)
        .map { it to stringResource(frequencyLabel(it)) }
    val pulls = listOf(PullFrequency.DAILY, PullFrequency.WEEKLY, PullFrequency.MONTHLY, PullFrequency.OFF).map { it to stringResource(pullLabel(it)) }
    val res = androidx.compose.ui.platform.LocalResources.current
    fun partText(n: Int) = res.getQuantityString(R.plurals.github_partial, n, n)
    val okText = stringResource(R.string.github_connected, repo)
    val upToDate = stringResource(R.string.github_up_to_date)
    val backedUp = stringResource(R.string.github_backed_up)
    val restoredText = stringResource(R.string.github_restored)
    val syncedText = stringResource(R.string.github_synced)
    fun syncText(s: GithubBackup.Synced): String = listOfNotNull(
        if (s.pulled > 0) res.getQuantityString(R.plurals.github_pulled, s.pulled, s.pulled) else syncedText,
        if (s.conflicts > 0) res.getQuantityString(R.plurals.github_conflicts, s.conflicts, s.conflicts) else null,
        if (s.left > 0) partText(s.left) else null,
    ).joinToString(" ")
    fun reasonOf(code: String) = runCatching { reasons[GithubBackup.Reason.valueOf(code)] }.getOrNull() ?: code
    // "PARTIAL:120": a big backup goes in parts; this many files are still to send.
    val left = status.message.takeIf { it.startsWith(GithubBackup.Reason.PARTIAL.name + ":") }?.substringAfter(':')?.toIntOrNull()

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        HejjeTopBar(stringResource(R.string.github_title), onBack = onBack)
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).imePadding().navigationBarsPadding()
                .padding(horizontal = ScreenPadding).padding(bottom = 32.dp),
        ) {
            Text(stringResource(R.string.github_intro), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 8.dp))
            HejjeCard(Modifier.fillMaxWidth().padding(top = 14.dp)) {
                Text(stringResource(R.string.github_steps), style = MaterialTheme.typography.bodyMedium)
            }
            SectionTitle(stringResource(R.string.github_where))
            OutlinedTextField(
                repo, { repo = it }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text(stringResource(R.string.github_repo)) }, placeholder = { Text("you/hejje-backup") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            )
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                token, { token = it }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text(stringResource(R.string.github_token)) },
                placeholder = { Text(if (config.hasToken) stringResource(R.string.github_token_saved) else "github_pat_…") },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            )
            Row(
                Modifier.fillMaxWidth().padding(vertical = 8.dp).toggleable(wifiOnly, role = Role.Switch) { wifiOnly = it },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.github_wifi_only), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                Switch(wifiOnly, onCheckedChange = null)
            }
            Button(
                enabled = !busy && repo.isNotBlank() && (token.isNotBlank() || config.hasToken),
                onClick = {
                    val failed = github.save(repo, wifiOnly, token.ifBlank { null })
                    token = ""
                    repo = github.normalize(repo)
                    if (failed != null) { result = reasons[failed]; return@Button }
                    busy = true
                    scope.launch {
                        val check = github.test()
                        result = when (check) {
                            is GithubBackup.Check.Ok -> okText.also { github.schedule(0) }
                            is GithubBackup.Check.Failed -> reasons[check.reason]
                        }
                        busy = false
                    }
                },
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            ) { Text(stringResource(R.string.github_save)) }

            if (busy) CircularProgressIndicator(Modifier.padding(top = 16.dp).align(Alignment.CenterHorizontally))
            result?.let { Text(it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 12.dp)) }

            if (config.on) {
                SectionTitle(stringResource(R.string.github_backup))
                Text(
                    when {
                        status.at == 0L -> stringResource(R.string.github_never)
                        status.ok -> stringResource(R.string.github_last, f.relative(status.at, System.currentTimeMillis()), status.trips) +
                            (left?.let { " · " + partText(it) } ?: "")
                        else -> stringResource(R.string.github_last_failed, reasonOf(status.message))
                    },
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (pending.count > 0) {
                    HejjeCard(Modifier.fillMaxWidth().padding(top = 12.dp)) {
                        Text(stringResource(R.string.github_pending_title), style = MaterialTheme.typography.titleSmall)
                        Text(
                            res.getQuantityString(R.plurals.github_pending_text, pending.count, pending.count),
                            style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp),
                        )
                        val names = (pending.trips.values + pending.zones.values + pending.roads.values).filter { it.isNotBlank() }
                        if (names.isNotEmpty()) {
                            Text(
                                names.take(3).joinToString(" · ") + if (names.size > 3) " …" else "",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Button(enabled = !busy, onClick = { busy = true; scope.launch { github.confirmDeletes(); busy = false } }) {
                                Text(stringResource(R.string.github_pending_delete))
                            }
                            OutlinedButton(enabled = !busy, onClick = { busy = true; scope.launch { github.keepDeleted(); busy = false } }) {
                                Text(stringResource(R.string.github_pending_keep))
                            }
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                SettingRow(stringResource(R.string.github_push), stringResource(frequencyLabel(config.frequency)), inset = 0.dp) {
                    pickFrequency = true
                }
                SettingRow(stringResource(R.string.github_pull), stringResource(pullLabel(config.pull)), inset = 0.dp) {
                    pickPull = true
                }
                Text(
                    stringResource(R.string.github_pull_note), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(enabled = !busy, onClick = {
                        busy = true
                        scope.launch {
                            result = try {
                                val s = github.sync()
                                if (s.left > 0) github.scheduleNext()
                                when {
                                    s.left > 0 -> backedUp + " " + partText(s.left)
                                    s.added + s.changed + s.removed == 0 -> upToDate
                                    else -> backedUp
                                }
                            } catch (e: IOException) {
                                // The reason the backup recorded (a public repository, a refused token, no network).
                                reasonOf(github.status.value.message)
                            }
                            busy = false
                        }
                    }) { Text(stringResource(R.string.github_now)) }
                    OutlinedButton(enabled = !busy, onClick = {
                        busy = true
                        scope.launch {
                            result = try {
                                val s = github.syncBoth()
                                if (s.left > 0) github.scheduleNext()
                                syncText(s)
                            } catch (e: IOException) {
                                reasonOf(github.status.value.message)
                            }
                            busy = false
                        }
                    }) { Text(stringResource(R.string.github_sync_now)) }
                }
                Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(enabled = !busy, onClick = {
                        busy = true
                        scope.launch {
                            result = try {
                                val r = github.restore()
                                String.format(restoredText, r.added, r.duplicates)
                            } catch (e: GithubError) {
                                reasons[if (e.code == 401) GithubBackup.Reason.BAD_TOKEN else GithubBackup.Reason.NOT_FOUND]
                            } catch (e: IOException) {
                                reasons[GithubBackup.Reason.NETWORK]
                            }
                            busy = false
                        }
                    }) { Text(stringResource(R.string.github_restore)) }
                }
                TextButton(onClick = { github.turnOff(); repo = ""; result = null }, modifier = Modifier.padding(top = 8.dp)) {
                    Text(stringResource(R.string.github_off))
                }
            }
            if (pickFrequency) {
                ChoiceDialog(
                    stringResource(R.string.github_push), frequencies, config.frequency,
                    onSelect = { github.setFrequency(it) }, onDismiss = { pickFrequency = false },
                )
            }
            if (pickPull) {
                ChoiceDialog(
                    stringResource(R.string.github_pull), pulls, config.pull,
                    onSelect = { github.setPull(it) }, onDismiss = { pickPull = false },
                )
            }
        }
    }
}

private fun frequencyLabel(f: BackupFrequency) = when (f) {
    BackupFrequency.AFTER_TRIP -> R.string.backup_after_trip
    BackupFrequency.DAILY -> R.string.backup_daily
    BackupFrequency.WEEKLY -> R.string.backup_weekly
    BackupFrequency.MONTHLY -> R.string.backup_monthly
    BackupFrequency.MANUAL -> R.string.backup_manual
}

private fun pullLabel(f: PullFrequency) = when (f) {
    PullFrequency.DAILY -> R.string.backup_daily
    PullFrequency.WEEKLY -> R.string.backup_weekly
    PullFrequency.MONTHLY -> R.string.backup_monthly
    PullFrequency.OFF -> R.string.backup_manual
}
