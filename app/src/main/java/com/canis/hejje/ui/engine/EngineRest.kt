package com.canis.hejje.ui.engine

import androidx.annotation.DrawableRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.canis.hejje.R
import com.canis.hejje.domain.Formatter
import com.canis.hejje.engine.EnginePeriod
import com.canis.hejje.engine.EngineRun
import com.canis.hejje.engine.EngineTrip
import com.canis.hejje.engine.Lane
import com.canis.hejje.ui.ObdFormat
import kotlin.math.roundToInt

/** Each mood's colour on the graph. */
internal fun Lane.colour(): Color = when (this) {
    Lane.CRUISING -> Color(0xFF2F8F5B)
    Lane.CALM -> Color(0xFF7C9A2E)
    Lane.PUSHING -> Color(0xFFE8590C)
    Lane.LABOURING -> Color(0xFFC0392B)
    Lane.IDLING -> Color(0xFF8A857B)
    Lane.COLD -> Color(0xFF4F7FC2)
    Lane.HOT -> Color(0xFF9B2C1F)
    Lane.WARNING -> Color(0xFFB7860B)
}

internal fun Lane.label(): Int = when (this) {
    Lane.CRUISING -> R.string.engine_lane_cruising
    Lane.CALM -> R.string.engine_lane_calm
    Lane.PUSHING -> R.string.engine_lane_pushing
    Lane.LABOURING -> R.string.engine_lane_labouring
    Lane.IDLING -> R.string.engine_lane_idling
    Lane.COLD -> R.string.engine_lane_cold
    Lane.HOT -> R.string.engine_lane_hot
    Lane.WARNING -> R.string.engine_lane_warning
}

/** The engine's own face for a mood, by day or by night; asleep for null. */
@DrawableRes
internal fun face(l: Lane?, night: Boolean): Int = when (l) {
    null -> if (night) R.drawable.engine_off_night else R.drawable.engine_off
    Lane.CRUISING -> if (night) R.drawable.engine_cruise_night else R.drawable.engine_cruise
    Lane.CALM -> if (night) R.drawable.engine_calm_night else R.drawable.engine_calm
    Lane.PUSHING -> if (night) R.drawable.engine_accel_night else R.drawable.engine_accel
    Lane.LABOURING -> if (night) R.drawable.engine_lug_night else R.drawable.engine_lug
    Lane.IDLING -> if (night) R.drawable.engine_idle_night else R.drawable.engine_idle
    Lane.COLD -> if (night) R.drawable.engine_cold_night else R.drawable.engine_cold
    Lane.HOT -> if (night) R.drawable.engine_hot_night else R.drawable.engine_hot
    Lane.WARNING -> if (night) R.drawable.engine_check_night else R.drawable.engine_check
}

@Composable
private fun night() = MaterialTheme.colorScheme.surface.luminance() < .5f

/** Greyed for sleep; softly faded colour once awake. */
private fun faded(saturation: Float) = ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(saturation) })

/**
 * The engine at rest, met only after scrolling past everything else: a quiet gap, then the engine
 * asleep. Once most of it is on screen it opens its eyes to [mood] (still, never moving), and its
 * [lines] and then [below] fade in.
 */
@Composable
fun EngineRest(
    mood: Lane?, lines: List<String>, modifier: Modifier = Modifier,
    belowTitle: Int = R.string.engine_moods_title, below: (@Composable () -> Unit)? = null,
) {
    var awake by rememberSaveable { mutableStateOf(false) }
    val wake by animateFloatAsState(if (awake) 1f else 0f, tween(1400), label = "wake")
    val words by animateFloatAsState(if (awake) 1f else 0f, tween(1200, delayMillis = 900), label = "words")
    val rest by animateFloatAsState(if (awake) 1f else 0f, tween(1000, delayMillis = 1800), label = "rest")
    val night = night()
    val colors = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth()) {
        // Past the end of the stats: room to breathe before meeting it.
        Spacer(Modifier.height(120.dp))
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(colors.surfaceContainerLow)
                .padding(horizontal = 24.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                Modifier.width(150.dp).height(106.dp).onGloballyPositioned { c ->
                    if (!awake && c.size.height > 0 && c.boundsInWindow().height >= c.size.height * .6f) awake = true
                },
            ) {
                Image(
                    painterResource(face(null, night)), null, Modifier.matchParentSize().alpha(.42f * (1f - wake)),
                    colorFilter = faded(0f),
                )
                Image(
                    painterResource(face(mood, night)), null, Modifier.matchParentSize().alpha(.82f * wake),
                    colorFilter = faded(.7f),
                )
            }
            Text(
                stringResource(R.string.engine_title), style = MaterialTheme.typography.titleMedium, color = colors.onSurface,
                modifier = Modifier.padding(top = 12.dp),
            )
            if (mood != null) {
                Text(
                    stringResource(R.string.engine_mostly, stringResource(mood.label()).lowercase()),
                    style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, modifier = Modifier.alpha(words),
                )
            }
            // Justified, with hyphenation and paragraph line breaking so the word gaps stay even.
            val justified = androidx.compose.ui.text.TextStyle(
                textAlign = TextAlign.Justify, hyphens = androidx.compose.ui.text.style.Hyphens.Auto,
                lineBreak = androidx.compose.ui.text.style.LineBreak.Paragraph,
            )
            Column(Modifier.fillMaxWidth().padding(top = 20.dp).alpha(words), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                // The first line is the drive in a sentence; the rest are its details, a step quieter.
                lines.forEachIndexed { i, line ->
                    Text(
                        line, color = if (i == 0) colors.onSurface else colors.onSurfaceVariant, modifier = Modifier.fillMaxWidth(),
                        style = (if (i == 0) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium).merge(justified),
                    )
                }
            }
            if (below != null) {
                Box(Modifier.padding(top = 24.dp).fillMaxWidth().height(1.dp).background(colors.outlineVariant.copy(alpha = .5f)))
                Text(
                    stringResource(belowTitle), style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 8.dp).alpha(rest),
                )
                Box(Modifier.fillMaxWidth().alpha(rest)) { below() }
            }
        }
    }
}

/** The engine's moods along the drive, a lane each, joined where one gave way to the next; tap one to see the moment. */
@Composable
fun MoodGraph(trip: EngineTrip, f: Formatter, onMoment: (EngineRun?) -> Unit) {
    val lanes = Lane.entries.filter { trip.ms(it) > 0 }
    val runs = trip.runs
    if (lanes.isEmpty() || runs.isEmpty()) return
    var picked by remember(trip) { mutableStateOf<EngineRun?>(null) }
    val colors = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val row = 40.dp
    val night = night()
    val span = (trip.end - trip.start).coerceAtLeast(1).toFloat()
    val names = lanes.map { stringResource(it.label()) }
    val describe = lanes.indices.joinToString(". ") { names[it] + " " + f.duration(trip.ms(lanes[it])) }
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth()) {
            Column(Modifier.width(84.dp)) {
                lanes.forEach { l ->
                    Row(Modifier.height(row), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(8.dp).clip(RoundedCornerShape(4.dp)).background(l.colour()))
                        Text(stringResource(l.label()), style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant, modifier = Modifier.padding(start = 8.dp))
                    }
                }
            }
            Canvas(
                Modifier.weight(1f).height(row * lanes.size).semantics { contentDescription = describe }
                    .pointerInput(trip) {
                        detectTapGestures { p ->
                            val rowPx = with(density) { row.toPx() }
                            val lane = lanes.getOrNull((p.y / rowPx).toInt())
                            val at = trip.start + (p.x / size.width * span).toLong()
                            val slack = (with(density) { 16.dp.toPx() } / size.width * span).toLong()
                            val hit = runs.filter { it.lane == lane && at in (it.from - slack)..(it.to + slack) }
                                .minByOrNull { if (at in it.from..it.to) 0L else minOf(kotlin.math.abs(at - it.from), kotlin.math.abs(at - it.to)) }
                            picked = if (hit == picked) null else hit
                            onMoment(picked)
                        }
                    },
            ) {
                val rowPx = row.toPx()
                val thick = 8.dp.toPx()
                fun x(t: Long) = (t - trip.start) / span * size.width
                fun y(l: Lane) = (lanes.indexOf(l) + .5f) * rowPx
                lanes.forEach { l -> drawLine(colors.outlineVariant.copy(alpha = .35f), Offset(0f, y(l)), Offset(size.width, y(l)), 1.dp.toPx()) }
                // Soft curves where one mood gave way to the next.
                for (i in 1 until runs.size) {
                    val a = runs[i - 1]
                    val b = runs[i]
                    if (a.lane == b.lane || b.from - a.to > 60_000) continue
                    val x0 = x(a.to)
                    val x1 = x(b.from)
                    val mid = (x0 + x1) / 2f
                    val path = Path().apply {
                        moveTo(x0, y(a.lane))
                        cubicTo(mid + 6.dp.toPx(), y(a.lane), mid - 6.dp.toPx(), y(b.lane), x1, y(b.lane))
                    }
                    drawPath(path, colors.outline.copy(alpha = if (picked == null) .28f else .12f), style = Stroke(1.5.dp.toPx()))
                }
                runs.forEach { r ->
                    val dim = picked != null && picked != r
                    val x0 = x(r.from)
                    val x1 = maxOf(x(r.to), x0 + 1f)
                    drawLine(
                        r.lane.colour().copy(alpha = if (dim) .3f else 1f), Offset(x0 + thick / 2, y(r.lane)), Offset(maxOf(x1 - thick / 2, x0 + thick / 2), y(r.lane)),
                        if (r == picked) thick * 1.4f else thick, StrokeCap.Round,
                    )
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(start = 84.dp, top = 2.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(f.time(trip.start), style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
            Text(f.time(trip.end), style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
        }
        val p = picked
        if (p == null) {
            Text(
                stringResource(R.string.engine_tap_hint), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            )
        } else {
            Row(
                Modifier.fillMaxWidth().padding(top = 12.dp).clip(RoundedCornerShape(16.dp)).background(colors.surfaceContainerHigh)
                    .clickable { picked = null; onMoment(null) }.padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Image(painterResource(face(p.lane, night)), null, Modifier.size(width = 56.dp, height = 40.dp), colorFilter = faded(.7f))
                Column(Modifier.padding(start = 12.dp)) {
                    Text(
                        stringResource(R.string.engine_moment, f.time(p.from), f.time(p.to), stringResource(p.lane.label())),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    val readings = listOfNotNull(
                        f.duration(p.ms),
                        p.rpm.takeUnless { it.isNaN() }?.let { ObdFormat.rpm(it) },
                        p.speed.takeUnless { it.isNaN() }?.let { f.speed(it / 3.6f) },
                        p.coolant.takeUnless { it.isNaN() }?.let { ObdFormat.temp(it) },
                    )
                    Text(readings.joinToString("  ·  "), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
            }
        }
    }
}

/** A period through the engine's eyes: its moods' shares now, and in the period before. */
@Composable
fun MoodShares(now: EnginePeriod, before: EnginePeriod?) {
    val colors = MaterialTheme.colorScheme
    val lanes = Lane.entries.filter { now.laneMs[it.ordinal] > 0 || (before?.laneMs?.get(it.ordinal) ?: 0) > 0 }
    if (lanes.isEmpty()) return
    @Composable
    fun bar(label: String, p: EnginePeriod) {
        val total = p.total.coerceAtLeast(1).toFloat()
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant, modifier = Modifier.width(56.dp))
            Row(Modifier.weight(1f).height(12.dp).clip(RoundedCornerShape(6.dp)).background(colors.surfaceContainerHighest)) {
                lanes.forEach { l ->
                    val share = p.laneMs[l.ordinal] / total
                    if (share > 0f) Box(Modifier.weight(share).height(12.dp).background(l.colour()))
                }
            }
        }
    }
    val names = lanes.map { stringResource(it.label()) }
    val describe = lanes.indices.joinToString(". ") { i -> val l = lanes[i]; names[i] + " " + (now.laneMs[l.ordinal] * 100f / now.total.coerceAtLeast(1)).roundToInt() + "%" }
    Column(Modifier.fillMaxWidth().semantics { contentDescription = describe }) {
        bar(stringResource(R.string.engine_period_now), now)
        if (before != null && before.total > 0) bar(stringResource(R.string.engine_period_before), before)
        // A key of the moods there were, with this period's share.
        Column(Modifier.padding(top = 8.dp, start = 56.dp)) {
            lanes.chunked(2).forEach { pair ->
                Row(Modifier.fillMaxWidth()) {
                    pair.forEach { l ->
                        Row(Modifier.weight(1f).padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(8.dp).clip(RoundedCornerShape(4.dp)).background(l.colour()))
                            Text(
                                stringResource(l.label()) + "  " + stringResource(R.string.percent, (now.laneMs[l.ordinal] * 100f / now.total.coerceAtLeast(1)).roundToInt()),
                                style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant, modifier = Modifier.padding(start = 6.dp),
                            )
                        }
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}
