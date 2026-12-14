package com.canis.hejje.ui.trips

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import com.canis.hejje.domain.Geo
import com.canis.hejje.domain.MotionState
import com.canis.hejje.domain.RawPoint
import com.canis.hejje.recording.LiveState
import com.canis.hejje.recording.TraceState
import java.util.Locale
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

// Live-drive helpers shared by the drive card and the car screen.

private const val STALE_MS = 3_000L
/** A speed this uncertain (one standard deviation, m/s) is shown as an estimate. */
private const val UNSURE_SIGMA = 1.0f

/** Whether the live speed is an estimate: no clear state, GPS quiet, or a wide error. Shared with the car screen. */
internal fun liveUncertain(live: LiveState, now: Long): Boolean =
    live.gap || live.motion == MotionState.UNKNOWN || now - live.lastFixAt > STALE_MS ||
        (!live.speedSigma.isNaN() && live.speedSigma > UNSURE_SIGMA)

internal fun headingLabel(heading: Float?): String {
    if (heading == null) return "—"
    val points = listOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
    return "${points[((heading + 22.5f) / 45f).toInt() % 8]} · ${heading.roundToInt() % 360}°"
}

/** Elapsed time as on a stopwatch: 18:42, or 1:05:12 from an hour. Shared with the car screen. */
internal fun elapsed(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    val h = s / 3600
    return if (h > 0) String.format(Locale.ROOT, "%d:%02d:%02d", h, s % 3600 / 60, s % 60)
    else String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60)
}

/**
 * A compass ring that turns with the car (heading up), around the line driven so far. The car is
 * the arrow in the middle; the view covers the last few hundred metres up to 2.5 km.
 */
internal fun DrawScope.compass(dash: DashColors, c: Offset, radius: Float, turn: Float, trace: TraceState, here: RawPoint?, measurer: TextMeasurer) {
    val v = radius / 74f
    val face = radius - 16 * v
    drawCircle(dash.dial, face, c)
    val lat0 = here?.lat ?: trace.lat.lastOrNull()
    val lon0 = here?.lon ?: trace.lon.lastOrNull()
    if (lat0 != null && lon0 != null && trace.size > 0) {
        val h = Math.toRadians(turn.toDouble())
        val sinH = sin(h)
        val cosH = cos(h)
        var far = 0.0
        val xs = DoubleArray(trace.size + 1)
        val ys = DoubleArray(trace.size + 1)
        for (i in 0..trace.size) {
            val lat = if (i < trace.size) trace.lat[i] else lat0
            val lon = if (i < trace.size) trace.lon[i] else lon0
            val dx = Geo.x(lon, lon0, lat0)
            val dy = Geo.y(lat, lat0)
            xs[i] = dx * cosH - dy * sinH
            ys[i] = dx * sinH + dy * cosH
            far = maxOf(far, kotlin.math.hypot(dx, dy))
        }
        val scale = (face * 0.9f / far.coerceIn(250.0, 2_500.0)).toFloat()
        val path = Path()
        for (i in xs.indices) {
            val x = c.x + xs[i].toFloat() * scale
            val y = c.y - ys[i].toFloat() * scale
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        clipPath(Path().apply { addOval(Rect(c, face)) }) {
            drawPath(path, dash.accent, style = Stroke(4 * v, cap = StrokeCap.Round, join = StrokeJoin.Round))
            drawCircle(dash.accent, 4.5f * v, Offset(c.x + xs[0].toFloat() * scale, c.y - ys[0].toFloat() * scale))
        }
    }
    drawCircle(dash.track, face, c, style = Stroke(1.5f * v))
    fun at(deg: Float, dist: Float): Offset {
        val a = Math.toRadians((deg - turn - 90f).toDouble())
        return Offset(c.x + dist * cos(a).toFloat(), c.y + dist * sin(a).toFloat())
    }
    for (d in 0 until 360 step 15) {
        if (d % 90 == 0) continue
        drawLine(dash.muted, at(d.toFloat(), radius - 4 * v), at(d.toFloat(), radius - (if (d % 45 == 0) 10 else 8) * v), strokeWidth = 1.3f * v, cap = StrokeCap.Round)
    }
    listOf("N" to 0f, "E" to 90f, "S" to 180f, "W" to 270f).forEach { (letter, deg) ->
        val text = measurer.measure(letter, TextStyle(fontSize = (12 * v).toSp(), fontWeight = FontWeight.Bold, color = if (letter == "N") dash.accent else dash.muted))
        val p = at(deg, radius - 8 * v)
        drawText(text, topLeft = Offset(p.x - text.size.width / 2f, p.y - text.size.height / 2f))
    }
    // The car in the middle, pointing the way you are heading.
    if (trace.heading != null) {
        val car = Path().apply {
            moveTo(c.x, c.y - 9 * v); lineTo(c.x + 7 * v, c.y + 7 * v); lineTo(c.x, c.y + 3 * v); lineTo(c.x - 7 * v, c.y + 7 * v); close()
        }
        drawPath(car, dash.accent)
        drawPath(car, dash.panelBottom, style = Stroke(1.5f * v, join = StrokeJoin.Round))
    } else {
        drawCircle(dash.accent, 5 * v, c)
    }
}
