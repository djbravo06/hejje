package com.canis.hejje.ui.share

import com.canis.hejje.domain.VehicleKind
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.withSave
import androidx.core.graphics.withTranslation
import com.canis.hejje.BuildConfig
import com.canis.hejje.R
import com.canis.hejje.domain.Formatter
import com.canis.hejje.domain.HardEvent
import com.canis.hejje.domain.Route
import com.canis.hejje.domain.StatsCalculator
import com.canis.hejje.domain.TripStats
import com.canis.hejje.obd.ObdStats
import com.canis.hejje.ui.ObdFormat
import com.canis.hejje.ui.theme.LightPalette
import java.io.OutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * A trip as a printable report: ISO A4 portrait, the figures first and then the trip page's own
 * sections in the same order (Timeline, Speed, Elevation, Driving style, Engine, Route). What the
 * app keeps behind an ⓘ is printed as a small note under each section, and every page carries the
 * trip's name and "Page n of N".
 */
object TripReport {
    /** A4 in points (1/72 inch). */
    const val WIDTH = 595
    const val HEIGHT = 842
    private const val MARGIN = 48f
    private const val CONTENT = WIDTH - 2 * MARGIN
    private const val FOOTER = 28f

    class Row(val time: String, val title: String, val detail: String)

    class Content(
        val title: String,
        val date: String,
        val stats: TripStats,
        val cruising: Float?,
        val routes: List<Route>,
        val timeline: List<Row>,
        val speeds: FloatArray,
        val alts: FloatArray,
        val events: List<HardEvent>,
        val obd: ObdStats?,
        val baro: Boolean,
        val tags: List<String>,
        val note: String,
        val passenger: Boolean = false,
        /** The vehicle is not set yet: nothing that depends on it is shown. */
        val unset: Boolean = false,
        /** Started by motion: the sentence saying the start wasn't recorded; empty otherwise. */
        val gapNote: String = "",
    )

    private val ink = 0xFF1D1B1A.toInt()
    private val muted = 0xFF5F5A55.toInt()
    private val rule = 0xFFE2DDD8.toInt()
    private val panel = 0xFFF4F1EE.toInt()
    private val accent = LightPalette.accent.toArgb()
    private val accentText = LightPalette.accentText.toArgb()
    private val brake = LightPalette.brake.toArgb()

    /** Writes the report as a PDF. */
    fun write(context: Context, c: Content, f: Formatter, out: OutputStream) {
        val doc = PdfDocument()
        try {
            val pages = paginate(blocks(context, c, f))
            pages.forEachIndexed { i, page ->
                val p = doc.startPage(PdfDocument.PageInfo.Builder(WIDTH, HEIGHT, i + 1).create())
                drawPage(context, p.canvas, page, i, pages.size, c)
                doc.finishPage(p)
            }
            doc.writeTo(out)
        } finally {
            doc.close()
        }
    }

    /** Draws every page onto canvases from [page], e.g. bitmaps for a preview. */
    fun draw(context: Context, c: Content, f: Formatter, page: (Int) -> Canvas) {
        val pages = paginate(blocks(context, c, f))
        pages.forEachIndexed { i, blocks -> drawPage(context, page(i), blocks, i, pages.size, c) }
    }

    /** A piece of the report: its height, whether it must stay with the next one, and how to draw it at [top]. */
    private class Block(val height: Float, val keepWithNext: Boolean = false, val gapBefore: Float = 0f, val withPrevious: Boolean = false, val draw: (Canvas, Float) -> Unit)

    private fun paginate(blocks: List<Block>): List<List<Pair<Block, Float>>> {
        val pages = ArrayList<MutableList<Pair<Block, Float>>>()
        var page = ArrayList<Pair<Block, Float>>().also { pages += it }
        val bottom = HEIGHT - MARGIN - FOOTER
        var y = MARGIN
        var i = 0
        while (i < blocks.size) {
            val b = blocks[i]
            // A title moves to the next page with what follows it.
            val need = b.gapBefore + b.height + if (b.keepWithNext) blocks.getOrNull(i + 1)?.let { it.gapBefore + it.height } ?: 0f else 0f
            if (y + need > bottom && page.isNotEmpty()) {
                // A note never starts a page on its own: the line above it comes along.
                val carried = if (b.withPrevious && page.size > 1) page.removeAt(page.lastIndex).first else null
                page = ArrayList<Pair<Block, Float>>().also { pages += it }
                y = MARGIN + 22f // room for the running header
                if (carried != null) {
                    page += carried to y
                    y += carried.height
                }
            }
            val top = if (page.isEmpty() && pages.size > 1) y else y + b.gapBefore
            page += b to top
            y = top + b.height
            i++
        }
        return pages
    }

    private fun drawPage(context: Context, canvas: Canvas, blocks: List<Pair<Block, Float>>, index: Int, count: Int, c: Content) {
        canvas.drawColor(0xFFFFFFFF.toInt())
        val small = text(8.5f, muted)
        if (index > 0) {
            canvas.drawText(ellipsize("${c.title}  ·  ${c.date}", small, CONTENT), MARGIN, MARGIN, small)
            line(canvas, MARGIN + 8f)
        }
        for ((b, top) in blocks) b.draw(canvas, top)
        val base = HEIGHT - MARGIN + 6f
        line(canvas, base - 14f)
        canvas.drawText(context.getString(R.string.pdf_made, BuildConfig.VERSION_NAME), MARGIN, base, small)
        val pageText = context.getString(R.string.pdf_page, index + 1, count)
        canvas.drawText(pageText, WIDTH - MARGIN - small.measureText(pageText), base, small)
    }

    private fun blocks(context: Context, c: Content, f: Formatter): List<Block> {
        val s = c.stats
        val out = ArrayList<Block>()
        fun str(id: Int, vararg args: Any) = context.getString(id, *args)

        // Header: the wordmark, then the trip's name and when it was.
        val mallige = runCatching { ResourcesCompat.getFont(context, R.font.mallige_bold) }.getOrNull() ?: Typeface.DEFAULT_BOLD
        out += Block(78f) { cv, top ->
            val mark = text(22f, accent).apply { typeface = mallige }
            cv.drawText("ಹೆಜ್ಜೆ", MARGIN, top + 22f, mark)
            val label = text(9f, muted, medium = true).apply { letterSpacing = 0.08f }
            val report = str(R.string.pdf_report).uppercase()
            cv.drawText(report, WIDTH - MARGIN - label.measureText(report), top + 18f, label)
            val title = text(19f, ink, medium = true)
            cv.drawText(ellipsize(c.title, title, CONTENT), MARGIN, top + 52f, title)
            cv.drawText(c.date, MARGIN, top + 70f, text(10.5f, muted))
        }
        // The route.
        if (c.routes.any { it.size >= 2 }) {
            out += Block(210f, gapBefore = 10f) { cv, top ->
                val box = RectF(MARGIN, top, WIDTH - MARGIN, top + 210f)
                cv.drawRoundRect(box, 10f, 10f, fill(LightPalette.mapBackground.toArgb()))
                val area = RectF(box.left + 30f, box.top + 34f, box.right - 30f, box.bottom - 18f)
                ShareCard.drawRoute(context, cv, c.routes, area, k = 0.32f, palette = LightPalette, glow = false)
            }
        }
        // The headline figures, as on the trip page.
        out += figures(
            listOf(
                str(R.string.stat_distance) to f.distance(s.distanceM),
                str(R.string.stat_total_time) to f.duration(s.totalMs),
                str(R.string.stat_moving) to f.duration(s.movingMs),
                str(R.string.stat_avg_speed) to f.speed(s.avgMovingSpeed),
                str(R.string.stat_cruising) to (c.cruising?.takeUnless { it.isNaN() }?.let { str(R.string.approx_value, f.speed(it)) } ?: "–"),
                str(R.string.stat_max_speed) to f.speed(s.maxSpeed),
            ),
            gap = 14f,
        )
        if (c.gapNote.isNotBlank()) out += paragraph(c.gapNote, 10f, muted, gap = 4f)
        if (c.tags.isNotEmpty()) out += paragraph(str(R.string.pdf_tags, c.tags.joinToString(", ")), 10f, ink, gap = 4f)
        if (c.note.isNotBlank()) out += paragraph(str(R.string.pdf_note, c.note.trim()), 10f, ink, gap = 4f)

        // Timeline.
        out += title(str(R.string.detail_timeline))
        out += timeBar(context, s, f)
        out += figures(
            listOf(
                str(R.string.stat_stops) to if (s.stops.isEmpty()) str(R.string.stops_none) else str(R.string.stops_value, s.stops.size, f.duration(s.stopMs)),
                str(R.string.stat_night) to str(R.string.percent, (s.nightShare * 100).roundToInt()),
            ),
            columns = 3,
        )
        c.timeline.forEach { r -> out += tableRow(listOf(r.time, r.title, r.detail), listOf(0.14f, 0.36f, 0.5f)) }
        out += note(str(R.string.timeline_note))

        // Speed.
        out += title(str(R.string.detail_speed))
        if (c.speeds.size >= 2) out += chart(c.speeds, 0f, max(1f, c.speeds.max()) * 1.1f, f.speed(max(1f, c.speeds.max())), accent)
        out += bands(str(R.string.detail_speed_bands), s.bandsMs.toList(), f) { f.band(it, s.kind) + " " + f.speedUnit }
        out += note(str(R.string.cruising_note))

        // Elevation.
        out += title(str(R.string.detail_elevation))
        if (s.altMin.isNaN()) {
            out += paragraph(str(R.string.detail_no_elevation), 10f, muted)
        } else {
            val known = c.alts.filter { !it.isNaN() }
            if (known.size >= 2) {
                val lo = known.min()
                val hi = known.max()
                val span = maxOf(20f, hi - lo)
                out += chart(c.alts, (lo + hi) / 2 - span / 2, (lo + hi) / 2 + span / 2, f.height(hi), accent)
            }
            out += figures(
                listOf(
                    str(R.string.stat_gain) to f.height(s.elevGain), str(R.string.stat_loss) to f.height(s.elevLoss),
                    str(R.string.stat_alt_min) to f.height(s.altMin), str(R.string.stat_alt_max) to f.height(s.altMax),
                ),
                columns = 4,
            )
            out += note(str(if (c.baro) R.string.detail_elevation_baro else R.string.detail_elevation_gps))
        }

        // Driving style.
        out += title(str(R.string.detail_style))
        val kind = s.kind
        val approx = kind.twoWheeler || s.sensorShare < 0.05f
        val cornering = if (kind.twoWheeler) {
            if (s.lean.isNaN()) str(R.string.not_measured) else str(R.string.lean_value, s.lean.roundToInt())
        } else if (!s.cornering.isNaN() && s.sensorShare >= 0.2f) str(
            when {
                s.cornering < StatsCalculator.GENTLE_CORNERING -> R.string.cornering_gentle
                s.cornering < StatsCalculator.FIRM_CORNERING -> R.string.cornering_moderate
                else -> R.string.cornering_firm
            },
        ) else "–"
        fun hard(n: Int, g: Float) =
            if (n == 0 || g.isNaN()) n.toString() else str(if (approx) R.string.stat_hard_value_approx else R.string.stat_hard_value, n, "%.2f".format(g))
        if (c.passenger) {
            out += paragraph(str(R.string.detail_passenger), 10f, muted, gap = 4f)
        } else if (c.unset) {
            out += paragraph(str(R.string.detail_style_unset), 10f, muted, gap = 4f)
        } else {
        out += figures(
            listOf(
                str(R.string.stat_smoothness) to when (kind) {
                    VehicleKind.CAR -> str(R.string.stat_smoothness_value, s.smoothness)
                    VehicleKind.BICYCLE -> str(R.string.not_measured)
                    else -> str(R.string.fluidity_approx, s.smoothness)
                },
                str(if (kind.twoWheeler) R.string.stat_lean else R.string.stat_cornering) to cornering,
                str(R.string.hard_accel_short) to if (kind.motorised) hard(s.hardAccels, s.hardestAccelG) else str(R.string.not_measured),
                str(R.string.hard_brake_short) to hard(s.hardBrakes, s.hardestBrakeG),
            ),
            columns = 4,
        )
        if (c.events.isNotEmpty()) {
            out += tableRow(listOf(str(R.string.pdf_col_time), str(R.string.pdf_col_event), str(R.string.pdf_col_force), str(R.string.pdf_col_speed)), COLS_EVENTS, header = true)
            c.events.sortedBy { it.at }.forEach { e ->
                out += tableRow(
                    listOf(f.time(e.at), str(if (e.brake) R.string.hard_brake_short else R.string.hard_accel_short), "%.2f g".format(e.g), f.speed(e.speed)),
                    COLS_EVENTS, dot = if (e.brake) brake else accent,
                )
            }
        } else if (s.hardAccels + s.hardBrakes == 0) {
            out += paragraph(str(R.string.hard_none), 10f, muted, gap = 4f)
        }
        out += note(
            when {
                kind == VehicleKind.BICYCLE -> str(R.string.detail_bicycle_note)
                kind.twoWheeler -> str(R.string.detail_two_wheeler_note)
                s.sensorShare >= 0.05f -> str(R.string.detail_sensor_note, (s.sensorShare * 100).roundToInt())
                else -> str(R.string.detail_gps_note)
            },
        )
        }

        // Engine, with the OBD adapter.
        c.obd?.let { o ->
            out += title(str(R.string.obd_engine_section))
            // Only what the car reported on this trip.
            out += figures(
                buildList {
                    if (o.fuel != null) {
                        add(str(R.string.obd_fuel_used) to ObdFormat.fuel(o.fuel, o.fuelUnit))
                        add(str(R.string.obd_economy) to (o.economy?.let { ObdFormat.economy(it, o.fuelUnit, f.miles) } ?: "–"))
                    }
                    o.idleMs?.let { add(str(R.string.obd_idling) to f.duration(it)) }
                    if (o.idleMs != null) o.idleFuel?.let { add(str(R.string.obd_idle_fuel) to ObdFormat.fuel(it, o.fuelUnit)) }
                    if (o.rpmMax != null) add(str(R.string.obd_rpm_avg_top) to (if (o.rpmAvg == null) "–" else "%,d / %,d".format(o.rpmAvg.roundToInt(), o.rpmMax.roundToInt())))
                    o.coolantMax?.let { add(str(R.string.obd_coolant_peak) to ObdFormat.temp(it)) }
                    if (o.voltStart != null && o.voltEnd != null) add(str(R.string.obd_battery) to "%.1f → %.1f V".format(o.voltStart, o.voltEnd))
                },
            )
            o.rpmBandsMs?.takeIf { it.sum() > 0 }?.let { out += bands(str(R.string.insights_rpm_bands), it.toList(), f) { i -> ObdFormat.rpmBand(i, o.rpmEdges) } }
        }

        // Route.
        out += title(str(R.string.detail_route))
        val shape = s.shape
        out += figures(
            listOf(
                str(R.string.stat_vs_straight) to (if (shape.circuity.isNaN()) str(R.string.shape_round_trip) else str(R.string.times_value, "%.1f".format(shape.circuity))),
                str(R.string.stat_bends) to (if (shape.twistiness.isNaN()) "–" else str(com.canis.hejje.ui.detail.twistLabel(shape.twistiness))),
            ),
            columns = 3,
        )
        val turning = if (shape.twistiness.isNaN()) "" else " " + str(R.string.shape_turning, shape.twistiness.roundToInt())
        out += note(
            when {
                shape.straightM < 0 -> str(R.string.shape_unknown)
                shape.circuity.isNaN() -> str(R.string.shape_round_trip_note) + turning
                else -> str(R.string.shape_note, f.distance(shape.straightM)) + turning
            },
        )
        return out
    }

    private val COLS_EVENTS = listOf(0.2f, 0.3f, 0.25f, 0.25f)

    private fun title(t: String) = Block(24f, keepWithNext = true, gapBefore = 18f) { cv, top ->
        val p = text(9.5f, accentText, medium = true).apply { letterSpacing = 0.06f }
        cv.drawText(t.uppercase(), MARGIN, top + 14f, p)
        line(cv, top + 21f)
    }

    /** Label over value, in a grid like the app's tiles. */
    private fun figures(items: List<Pair<String, String>>, columns: Int = 3, gap: Float = 6f): List<Block> =
        items.chunked(columns).mapIndexed { i, row ->
            Block(36f, gapBefore = if (i == 0) gap else 2f) { cv, top ->
                val w = CONTENT / columns
                row.forEachIndexed { j, (label, value) ->
                    val x = MARGIN + j * w
                    val lp = text(8.5f, muted)
                    cv.drawText(ellipsize(label, lp, w - 8f), x, top + 10f, lp)
                    val vp = text(14f, ink, medium = true)
                    cv.drawText(ellipsize(value, vp, w - 8f), x, top + 28f, vp)
                }
            }
        }

    private fun paragraph(t: String, size: Float, color: Int, gap: Float = 6f, withPrevious: Boolean = false): Block {
        val layout = wrap(t, text(size, color))
        return Block(layout.height.toFloat(), gapBefore = gap, withPrevious = withPrevious) { cv, top -> cv.withTranslation(MARGIN, top) { layout.draw(this) } }
    }

    /** What the app keeps behind an ⓘ, printed small under the section. */
    private fun note(t: String) = paragraph(t, 8.5f, muted, gap = 6f, withPrevious = true)

    private fun timeBar(context: Context, s: TripStats, f: Formatter): Block {
        val parts = listOf(
            Triple(context.getString(R.string.stat_moving), s.movingMs, accent),
            Triple(context.getString(R.string.stat_idle), s.idleMs, (accent and 0x00FFFFFF) or 0x66000000),
            Triple(context.getString(R.string.stat_stopped), s.stoppedMs, rule),
        ).filter { it.second > 0 }
        val total = parts.sumOf { it.second }.coerceAtLeast(1).toFloat()
        return Block(30f, gapBefore = 6f) { cv, top ->
            var x = MARGIN
            cv.withSave {
                clipPath(Path().apply { addRoundRect(RectF(MARGIN, top, WIDTH - MARGIN, top + 8f), 4f, 4f, Path.Direction.CW) })
                for ((_, ms, colour) in parts) {
                    val w = CONTENT * ms / total
                    drawRect(x, top, x + w, top + 8f, fill(colour))
                    x += w
                }
            }
            var lx = MARGIN
            val p = text(8.5f, muted)
            for ((label, ms, colour) in parts) {
                cv.drawCircle(lx + 3f, top + 21f, 3f, fill(colour))
                val t = "$label ${f.duration(ms)}"
                cv.drawText(t, lx + 10f, top + 24f, p)
                lx += 10f + p.measureText(t) + 16f
            }
        }
    }

    /** A line chart of [values] (NaN where unknown) between [low] and [high]. */
    private fun chart(values: FloatArray, low: Float, high: Float, topLabel: String, colour: Int) = Block(86f, gapBefore = 8f) { cv, top ->
        val h = 70f
        val y0 = top + 14f
        cv.drawText(topLabel, MARGIN, top + 8f, text(8f, muted))
        cv.drawLine(MARGIN, y0, WIDTH - MARGIN, y0, stroke(rule, 0.5f))
        cv.drawLine(MARGIN, y0 + h, WIDTH - MARGIN, y0 + h, stroke(rule, 0.5f))
        val span = max(1e-3f, high - low)
        fun x(i: Int) = MARGIN + CONTENT * i / (values.size - 1).coerceAtLeast(1)
        fun y(v: Float) = y0 + h - h * ((v - low) / span).coerceIn(0f, 1f)
        val line = Path()
        val area = Path()
        var open = false
        var first = 0
        values.forEachIndexed { i, v ->
            if (v.isNaN()) {
                if (open) { area.lineTo(x(i - 1), y0 + h); area.lineTo(x(first), y0 + h); area.close() }
                open = false
            } else if (!open) {
                line.moveTo(x(i), y(v)); area.moveTo(x(i), y(v)); first = i; open = true
            } else {
                line.lineTo(x(i), y(v)); area.lineTo(x(i), y(v))
            }
        }
        if (open) { area.lineTo(x(values.size - 1), y0 + h); area.lineTo(x(first), y0 + h); area.close() }
        cv.drawPath(area, fill((colour and 0x00FFFFFF) or 0x22000000))
        cv.drawPath(line, stroke(colour, 1.4f))
    }

    /** Time per band as labelled bars, like the app's. */
    private fun bands(heading: String, ms: List<Long>, f: Formatter, label: (Int) -> String): List<Block> {
        val peak = ms.maxOrNull()?.coerceAtLeast(1) ?: 1
        val head = Block(16f, keepWithNext = true, gapBefore = 8f) { cv, top -> cv.drawText(heading, MARGIN, top + 10f, text(8.5f, muted, medium = true)) }
        return listOf(head) + ms.mapIndexed { i, v ->
            Block(15f) { cv, top ->
                val p = text(9f, ink)
                cv.drawText(label(i), MARGIN, top + 10f, p)
                val bx = MARGIN + 110f
                val bw = CONTENT - 110f - 60f
                cv.drawRoundRect(RectF(bx, top + 4f, bx + bw, top + 10f), 3f, 3f, fill(panel))
                if (v > 0) cv.drawRoundRect(RectF(bx, top + 4f, bx + max(6f, bw * v / peak), top + 10f), 3f, 3f, fill(accent))
                val t = f.duration(v)
                cv.drawText(t, WIDTH - MARGIN - p.measureText(t), top + 10f, p)
            }
        }
    }

    private fun tableRow(cells: List<String>, widths: List<Float>, header: Boolean = false, dot: Int? = null): Block {
        val p = if (header) text(8.5f, muted, medium = true) else text(9.5f, ink)
        // The last column wraps; the others are short.
        val lastW = CONTENT * widths.last() - 4f
        val last = wrap(cells.last(), p, lastW)
        val h = max(16f, last.height + 6f)
        return Block(h, gapBefore = if (header) 6f else 0f) { cv, top ->
            var x = MARGIN
            cells.forEachIndexed { i, cell ->
                val w = CONTENT * widths[i]
                if (i == cells.lastIndex) {
                    cv.withTranslation(x, top + 2f) { last.draw(this) }
                } else {
                    var tx = x
                    if (i == 1 && dot != null) { cv.drawCircle(x + 3f, top + 9f, 3f, fill(dot)); tx += 10f }
                    cv.drawText(ellipsize(cell, p, w - 6f - (tx - x)), tx, top + 12f, p)
                }
                x += w
            }
            cv.drawLine(MARGIN, top + h - 1f, WIDTH - MARGIN, top + h - 1f, stroke(rule, 0.5f))
        }
    }

    private fun text(size: Float, color: Int, medium: Boolean = false) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = size
        this.color = color
        typeface = Typeface.create(if (medium) "sans-serif-medium" else "sans-serif", Typeface.NORMAL)
    }

    private fun fill(color: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }

    private fun stroke(color: Int, width: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color; style = Paint.Style.STROKE; strokeWidth = width; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND
    }

    private fun line(cv: Canvas, y: Float) = cv.drawLine(MARGIN, y, WIDTH - MARGIN, y, stroke(rule, 0.6f))

    private fun wrap(t: String, p: TextPaint, width: Float = CONTENT): StaticLayout =
        StaticLayout.Builder.obtain(t, 0, t.length, p, width.toInt()).setAlignment(Layout.Alignment.ALIGN_NORMAL).setLineSpacing(1.5f, 1f).build()

    private fun ellipsize(t: String, p: Paint, width: Float): String {
        if (p.measureText(t) <= width) return t
        var end = t.length
        while (end > 1 && p.measureText(t, 0, end) + p.measureText("…") > width) end--
        return t.substring(0, end).trimEnd() + "…"
    }
}
