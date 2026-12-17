package com.canis.hejje.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.canis.hejje.R
import com.canis.hejje.obd.FoundDevice
import com.canis.hejje.obd.HandshakeEvent
import com.canis.hejje.obd.HandshakeFailure
import com.canis.hejje.obd.HandshakeStep
import com.canis.hejje.obd.ObdProfile
import com.canis.hejje.obd.ObdScanner
import com.canis.hejje.obd.ObdTransport
import com.canis.hejje.ui.components.EmptyState
import com.canis.hejje.ui.components.HejjeCard
import com.canis.hejje.ui.components.HejjeTopBar
import com.canis.hejje.ui.components.LocalContainer
import com.canis.hejje.ui.components.ScreenPadding
import com.canis.hejje.ui.components.rememberHaptics
import com.canis.hejje.ui.theme.LocalPalette
import kotlinx.coroutines.launch

internal sealed interface StepState {
    data object Waiting : StepState
    data class Running(val detail: String) : StepState
    data class Passed(val detail: String) : StepState
    data class Failed(val why: HandshakeFailure, val detail: String) : StepState
}

/**
 * Finds an OBD adapter and checks it step by step before it can be used. With [checkAddress] it
 * goes straight to checking the saved adapter again.
 */
@Composable
fun ObdSetupScreen(checkAddress: String?, forVehicle: Long? = null, onBack: () -> Unit) {
    val container = LocalContainer.current
    val context = LocalContext.current
    val s by container.settings.data.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val haptics = rememberHaptics()
    var granted by remember { mutableStateOf(ObdScanner.canScan(context)) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted = ObdScanner.canScan(context) }
    var scanRound by remember { mutableIntStateOf(0) }
    var devices by remember { mutableStateOf<List<FoundDevice>>(emptyList()) }
    var scanning by remember { mutableStateOf(false) }
    var target by remember { mutableStateOf(checkAddress?.let { a -> a to (s.adapters.firstOrNull { it.address.equals(a, true) }?.name ?: a) }) }
    var checkRound by remember { mutableIntStateOf(0) }
    val steps = remember { mutableStateMapOf<HandshakeStep, StepState>() }
    var profile by remember { mutableStateOf<ObdProfile?>(null) }
    var transport by remember { mutableStateOf<ObdTransport?>(null) }

    LaunchedEffect(Unit) { if (!granted) ask.launch(ObdScanner.permissions()) }
    LaunchedEffect(granted, scanRound, target) {
        if (!granted || target != null) return@LaunchedEffect
        scanning = true
        ObdScanner.scan(context).collect { devices = it }
        scanning = false
    }
    LaunchedEffect(target, checkRound) {
        val (address, _) = target ?: return@LaunchedEffect
        steps.clear()
        profile = null
        HandshakeStep.entries.forEach { steps[it] = StepState.Waiting }
        container.obd.check(address).collect { c ->
            c.transport?.let { transport = it }
            when (val e = c.event) {
                is HandshakeEvent.Running -> steps[e.step] = StepState.Running(e.detail)
                is HandshakeEvent.Passed -> steps[e.step] = StepState.Passed(e.detail)
                is HandshakeEvent.Failed -> { steps[e.step] = StepState.Failed(e.why, e.detail); haptics.confirm() }
                is HandshakeEvent.Done -> { profile = e.profile; haptics.confirm() }
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        HejjeTopBar(stringResource(if (checkAddress != null) R.string.obd_check_title else R.string.obd_add_title), onBack)
        if (!granted) {
            EmptyState(stringResource(R.string.obd_need_permission)) {
                TextButton(onClick = { ask.launch(ObdScanner.permissions()) }) { Text(stringResource(R.string.action_allow), color = LocalPalette.current.accentText) }
            }
            return@Column
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
            val current = target
            if (current == null) {
                item {
                    Text(
                        stringResource(R.string.obd_find_intro), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = ScreenPadding).padding(bottom = 8.dp),
                    )
                }
                item {
                    HejjeCard(Modifier.fillMaxWidth().padding(horizontal = ScreenPadding)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                pluralStringResource(if (scanning) R.plurals.obd_scanning else R.plurals.obd_found, devices.size, devices.size),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f),
                            )
                            if (scanning) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = LocalPalette.current.accent)
                            else TextButton(onClick = { scanRound++ }, contentPadding = PaddingValues(horizontal = 8.dp)) {
                                Text(stringResource(R.string.obd_scan_again), color = LocalPalette.current.accentText)
                            }
                        }
                        if (devices.isEmpty() && !scanning) {
                            Text(stringResource(R.string.obd_none_found), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 8.dp))
                        }
                        devices.forEachIndexed { i, d ->
                            if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            DeviceRow(d) {
                                haptics.confirm()
                                target = d.address to d.name
                            }
                        }
                    }
                }
            } else {
                item {
                    Text(
                        stringResource(R.string.obd_checking, current.second),
                        style = MaterialTheme.typography.labelLarge, color = LocalPalette.current.accentText,
                        modifier = Modifier.padding(horizontal = ScreenPadding).padding(top = 4.dp, bottom = 6.dp),
                    )
                }
                item {
                    HejjeCard(Modifier.fillMaxWidth().padding(horizontal = ScreenPadding)) {
                        CheckSteps(steps, transport)
                    }
                }
                item {
                    val failed = steps.values.any { it is StepState.Failed }
                    Row(Modifier.padding(horizontal = ScreenPadding).padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val ok = profile
                        Button(
                            onClick = {
                                val p = ok ?: return@Button
                                val t = transport ?: return@Button
                                scope.launch {
                                    container.obd.use(current.first, current.second, t, p, forVehicle)
                                    onBack()
                                }
                            },
                            enabled = ok != null,
                            colors = ButtonDefaults.buttonColors(containerColor = LocalPalette.current.accent, contentColor = LocalPalette.current.onAccent),
                        ) { Text(stringResource(R.string.obd_use_this)) }
                        if (failed) OutlinedButton(onClick = { checkRound++ }) { Text(stringResource(R.string.action_retry)) }
                        OutlinedButton(onClick = { if (checkAddress != null) onBack() else target = null }) {
                            Text(stringResource(if (checkAddress != null) R.string.action_cancel else R.string.obd_other_device))
                        }
                    }
                }
                item {
                    Text(
                        stringResource(R.string.obd_check_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = ScreenPadding).padding(top = 12.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun DeviceRow(d: FoundDevice, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 56.dp).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(d.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                when {
                    d.audio -> stringResource(R.string.obd_audio_device)
                    d.ble && !d.classic -> stringResource(R.string.obd_ble_device)
                    else -> d.address
                },
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
            )
        }
        Spacer(Modifier.width(8.dp))
        when {
            d.audio -> Chip(stringResource(R.string.obd_chip_audio), neutral = true)
            d.bonded -> Chip(stringResource(R.string.obd_chip_paired))
            d.ble -> Chip(stringResource(R.string.obd_ble), neutral = true)
        }
    }
}

/** The check's steps as a vertical stepper: a marker per step joined by a rail that fills as steps pass. */
@Composable
internal fun CheckSteps(steps: Map<HandshakeStep, StepState>, transport: ObdTransport?) {
    val all = HandshakeStep.entries
    all.forEachIndexed { i, step -> StepRow(step, steps[step] ?: StepState.Waiting, transport, last = i == all.lastIndex) }
}

@Composable
private fun StepRow(step: HandshakeStep, state: StepState, transport: ObdTransport?, last: Boolean) {
    val palette = LocalPalette.current
    val scheme = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
        Column(Modifier.width(MARKER).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
            StepMarker(state, Modifier.padding(top = 1.dp))
            if (!last) {
                Box(
                    Modifier.padding(vertical = 4.dp).width(2.dp).weight(1f)
                        .background(if (state is StepState.Passed) palette.accent else scheme.outlineVariant, RoundedCornerShape(1.dp)),
                )
            }
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f).padding(bottom = if (last) 0.dp else 18.dp)) {
            Text(
                stringResource(stepTitle(step, state)), style = MaterialTheme.typography.bodyLarge,
                color = if (state == StepState.Waiting) scheme.onSurfaceVariant else scheme.onSurface,
            )
            val detail = when (state) {
                is StepState.Passed -> when (step) {
                    HandshakeStep.CONNECT -> stringResource(if (transport == ObdTransport.BLE) R.string.obd_via_ble else R.string.obd_via_spp)
                    HandshakeStep.PROTOCOL -> stringResource(R.string.obd_protocol_found, state.detail)
                    else -> state.detail
                }
                is StepState.Failed -> stringResource(hint(state.why), state.detail)
                is StepState.Running -> if (step == HandshakeStep.PROTOCOL) stringResource(R.string.obd_protocol_wait) else state.detail
                StepState.Waiting -> stringResource(stepWaiting(step))
            }
            if (detail.isNotBlank()) {
                Text(detail, style = MaterialTheme.typography.bodySmall, color = if (state is StepState.Failed) scheme.error else scheme.onSurfaceVariant)
            }
        }
    }
}

/**
 * The step's state as one 22 dp mark, drawn rather than typed so it sits exactly centred at every
 * size: an outline ring (waiting), a spinner on a faint ring (running), a filled disc with a check
 * (passed) or a cross (failed). Strokes are 2 dp with round ends, like the rail.
 */
@Composable
private fun StepMarker(state: StepState, modifier: Modifier = Modifier) {
    val palette = LocalPalette.current
    val scheme = MaterialTheme.colorScheme
    Box(modifier.size(MARKER), contentAlignment = Alignment.Center) {
        when (state) {
            is StepState.Running -> {
                Canvas(Modifier.fillMaxSize()) { ring(palette.accent.copy(alpha = 0.2f)) }
                CircularProgressIndicator(Modifier.fillMaxSize(), strokeWidth = 2.dp, color = palette.accent, trackColor = Color.Transparent)
            }
            StepState.Waiting -> Canvas(Modifier.fillMaxSize()) { ring(scheme.outlineVariant) }
            is StepState.Passed -> Canvas(Modifier.fillMaxSize()) {
                drawCircle(palette.accent)
                mark(palette.onAccent, Path().apply { moveTo(.29f, .52f); lineTo(.44f, .66f); lineTo(.72f, .37f) })
            }
            is StepState.Failed -> Canvas(Modifier.fillMaxSize()) {
                drawCircle(scheme.error)
                mark(scheme.onError, Path().apply { moveTo(.35f, .35f); lineTo(.65f, .65f); moveTo(.65f, .35f); lineTo(.35f, .65f) })
            }
        }
    }
}

private fun DrawScope.ring(color: Color) {
    val w = 2.dp.toPx()
    drawCircle(color, radius = (size.minDimension - w) / 2f, style = Stroke(w))
}

/** Draws [unit] (coordinates 0..1 across the marker) as a 2 dp round-ended stroke. */
private fun DrawScope.mark(color: Color, unit: Path) {
    unit.transform(Matrix().apply { scale(size.width, size.height) })
    drawPath(unit, color, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
}

private val MARKER = 22.dp

private fun stepTitle(step: HandshakeStep, state: StepState): Int = when (step) {
    HandshakeStep.CONNECT -> if (state is StepState.Passed) R.string.obd_step_connected else R.string.obd_step_connect
    HandshakeStep.ADAPTER -> R.string.obd_step_adapter
    HandshakeStep.PROTOCOL -> R.string.obd_step_protocol
    HandshakeStep.ENGINE -> R.string.obd_step_engine
    HandshakeStep.TEST -> R.string.obd_step_test
}

private fun stepWaiting(step: HandshakeStep): Int = when (step) {
    HandshakeStep.CONNECT -> R.string.obd_wait_connect
    HandshakeStep.ADAPTER -> R.string.obd_wait_adapter
    HandshakeStep.PROTOCOL -> R.string.obd_wait_protocol
    HandshakeStep.ENGINE -> R.string.obd_wait_engine
    HandshakeStep.TEST -> R.string.obd_wait_test
}

private fun hint(why: HandshakeFailure): Int = when (why) {
    HandshakeFailure.NO_LINK -> R.string.obd_fail_link
    HandshakeFailure.NOT_ELM -> R.string.obd_fail_elm
    HandshakeFailure.NO_CAR -> R.string.obd_fail_car
    HandshakeFailure.NO_SPEED -> R.string.obd_fail_speed
    HandshakeFailure.UNSTABLE -> R.string.obd_fail_unstable
}
