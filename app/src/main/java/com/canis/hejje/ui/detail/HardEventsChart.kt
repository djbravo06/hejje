package com.canis.hejje.ui.detail

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.background
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.canis.hejje.R
import com.canis.hejje.domain.Formatter
import com.canis.hejje.domain.HardEvent
import com.canis.hejje.ui.theme.LocalPalette
import kotlin.math.abs
import kotlin.math.max

/**
 * Every hard acceleration (up, orange) and hard braking (down, indigo) over the trip's time, by how
 * hard it was in g. Tapping a point picks it; [onSelect] gets it (or null when tapped away).
 */
@Composable
fun HardEventsChart(
    events: List<HardEvent>, start: Long, end: Long, selected: HardEvent?, onSelect: (HardEvent?) -> Unit, f: Formatter,
    accelLabel: String, brakeLabel: String, cursorAt: Long? = null,
) {
    val accel = LocalPalette.current.accent
    val brake = LocalPalette.current.brake
    val axis = MaterialTheme.colorScheme.outlineVariant
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val top = max(0.4f, events.maxOf { it.g } * 1.15f)
    val span = (end - start).coerceAtLeast(1)
    val label = MaterialTheme.typography.labelSmall
    Column {
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Legend(accel, accelLabel)
            Legend(brake, brakeLabel)
        }
        Box(Modifier.fillMaxWidth().padding(top = 8.dp)) {
            Text("+%.1f g".format(top), style = label, color = muted, modifier = Modifier.align(Alignment.TopStart))
            Text("−%.1f g".format(top), style = label, color = muted, modifier = Modifier.align(Alignment.BottomStart))
            Canvas(
                Modifier.fillMaxWidth().height(150.dp).padding(start = 42.dp)
                    .semantics { contentDescription = "${events.count { !it.brake }} / ${events.count { it.brake }}" }
                    .pointerInput(events) {
                        detectTapGestures { p ->
                            val mid = size.height / 2f
                            val near = events.minByOrNull { e ->
                                val x = (e.at - start).toFloat() / span * size.width
                                val y = mid - (if (e.brake) -e.g else e.g) / top * mid
                                abs(x - p.x) + abs(y - p.y) * .5f
                            }
                            val hit = near?.let { e -> abs((e.at - start).toFloat() / span * size.width - p.x) < 28.dp.toPx() }
                            onSelect(if (hit == true) near else null)
                        }
                    },
            ) {
                val mid = size.height / 2f
                drawLine(axis, Offset(0f, mid), Offset(size.width, mid), 1.dp.toPx())
                // Guides at the labelled ± values.
                for (y in listOf(1f, size.height - 1f)) drawLine(axis, Offset(0f, y), Offset(size.width, y), 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f)))
                if (cursorAt != null && cursorAt in start..end) {
                    val x = (cursorAt - start).toFloat() / span * size.width
                    drawLine(muted.copy(alpha = .6f), Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
                }
                for (e in events) {
                    val x = (e.at - start).toFloat() / span * size.width
                    val y = mid - (if (e.brake) -e.g else e.g) / top * mid
                    val c = if (e.brake) brake else accel
                    drawLine(c.copy(alpha = .5f), Offset(x, mid), Offset(x, y), 2.dp.toPx())
                    drawCircle(c, if (e == selected) 7.dp.toPx() else 5.dp.toPx(), Offset(x, y))
                    if (e == selected) drawCircle(c, 11.dp.toPx(), Offset(x, y), style = Stroke(2.dp.toPx()))
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(start = 42.dp, top = 2.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(f.time(start), style = label, color = muted)
            Text(f.time(end), style = label, color = muted)
        }
        if (selected != null) {
            Text(
                stringResource(
                    if (selected.brake) R.string.hard_brake_detail else R.string.hard_accel_detail,
                    "%.2f".format(selected.g), f.time(selected.at), f.speed(selected.speed),
                ),
                style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.padding(top = 8.dp),
            )
        }
    }
}

@Composable
private fun Legend(color: androidx.compose.ui.graphics.Color, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).background(color, CircleShape))
        Text(text, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(start = 6.dp))
    }
}
