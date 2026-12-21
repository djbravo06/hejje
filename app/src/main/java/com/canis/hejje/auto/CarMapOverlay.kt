package com.canis.hejje.auto

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import android.view.View
import androidx.core.graphics.toColorInt
import androidx.core.graphics.withRotation

/** What the overlay shows over the car map; every text is ready to draw. */
internal data class OverlayState(
    val colors: SkinColors,
    /** The speed's number ("42"), or null while there is no speed to trust. */
    val speed: String? = null,
    val speedUnit: String = "km/h",
    /** "12.4 km · 24 min" while recording, or what is happening instead. */
    val line: String = "",
    /** "2,100 rpm" when the adapter reports it. */
    val rpm: String? = null,
    /** An engine warning (check-engine lamp, overheating): the box gets an orange edge. */
    val warn: Boolean = false,
    val road: String? = null,
    val area: String? = null,
    /** Where the vehicle is on screen, and which way it points (degrees clockwise from screen up). */
    val puck: PointF? = null,
    val puckAngle: Float = 0f,
    /** False when the position is old: the arrow turns grey. */
    val puckFresh: Boolean = true,
    val engine: EngineMotion? = null,
    val cylinders: Int = 4,
    val attribution: String = "© OpenStreetMap",
)

/**
 * Drawn on top of the car map: the vehicle's arrow, the road and area the car is on (a pill at the
 * bottom), and the small box at the bottom right with the speed, the drive so far and the engine
 * mascot. Everything stays inside the area the car leaves free ([visible]).
 */
internal class CarMapOverlay(context: Context) : View(context) {
    var state: OverlayState? = null
        set(value) { field = value; invalidate() }
    var visible: Rect? = null
        set(value) { field = value; invalidate() }
    /** Density of the car screen (dpi / 160). */
    var density = context.resources.displayMetrics.density

    /** Set by tests: the box, the pill and the engine as drawn. */
    var record: MutableList<Drawn>? = null

    private val art = EngineArt()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val bold = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    private val path = Path()
    private val box = RectF()
    private val pill = RectF()
    private val engineRect = RectF()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        drawOn(canvas, width, height)
    }

    /** Draws everything on [canvas] of [w] × [h] (tests call this directly). */
    fun drawOn(canvas: Canvas, w: Int, h: Int) {
        val s = state ?: return
        val area = RectF(visible ?: Rect(0, 0, w, h))
        if (area.width() <= 0f || area.height() <= 0f) return
        val d = density
        val ink = if (s.colors.dark) Color.WHITE else INK
        val muted = if (s.colors.dark) 0xFFB4BBC4.toInt() else 0xFF5D6670.toInt()
        val card = if (s.colors.dark) 0xF01B2027.toInt() else 0xF7FFFFFF.toInt()
        s.puck?.let { puck(canvas, it, s, d) }

        // The box: engine on the left, speed and the drive so far on the right.
        val margin = 12f * d
        val pad = 12f * d
        val engineH = if (s.engine != null) 54f * d else 0f
        val engineW = engineH * ENGINE_ASPECT
        val gap = if (s.engine != null) 10f * d else 0f
        val speedSize = 32f * d
        val unitSize = 14f * d
        val lineSize = 14f * d
        val speedText = s.speed ?: "–"
        text.typeface = bold; text.textSize = speedSize
        val speedW = text.measureText(speedText)
        text.typeface = Typeface.DEFAULT; text.textSize = unitSize
        val unitW = text.measureText(" " + s.speedUnit)
        text.textSize = lineSize
        val lineW = maxOf(text.measureText(s.line), s.rpm?.let { text.measureText(it) } ?: 0f)
        val textW = maxOf(speedW + unitW, lineW)
        val lines = (if (s.line.isNotEmpty()) 1 else 0) + (if (s.rpm != null) 1 else 0)
        val textH = speedSize * .78f + lines * lineSize * 1.45f
        val boxW = (pad * 2 + engineW + gap + textW).coerceAtMost(area.width() - margin * 2)
        val boxH = pad * 2 + maxOf(engineH, textH)
        box.set(area.right - margin - boxW, area.bottom - margin - boxH, area.right - margin, area.bottom - margin)
        shadow(canvas, box, 14f * d, d)
        fill.style = Paint.Style.FILL; fill.color = card
        canvas.drawRoundRect(box, 14f * d, 14f * d, fill)
        if (s.warn) {
            fill.style = Paint.Style.STROKE; fill.strokeWidth = 2.5f * d; fill.color = WARN
            canvas.drawRoundRect(box, 14f * d, 14f * d, fill)
        }
        record?.let { it += Drawn("box", RectF(box), false) }
        s.engine?.let { e ->
            engineRect.set(box.left + pad, box.centerY() - engineH / 2f, box.left + pad + engineW, box.centerY() + engineH / 2f)
            art.draw(canvas, engineRect, s.cylinders, e, s.colors.dark)
            record?.let { it += Drawn("engine", RectF(engineRect), false) }
        }
        val x = box.left + pad + engineW + gap
        val maxText = box.right - pad - x
        var y = box.centerY() - textH / 2f + speedSize * .78f
        text.typeface = bold; text.textSize = speedSize; text.color = ink
        canvas.drawText(speedText, x, y, text)
        record?.let { it += Drawn(speedText, textBounds(text, speedText, x, y), true, speedSize) }
        text.typeface = Typeface.DEFAULT; text.textSize = unitSize; text.color = muted
        canvas.drawText(" " + s.speedUnit, x + speedW, y, text)
        text.textSize = lineSize
        for (l in listOfNotNull(s.line.takeIf { it.isNotEmpty() }, s.rpm)) {
            y += lineSize * 1.45f
            val shown = TextUtils.ellipsize(l, text, maxText, TextUtils.TruncateAt.END).toString()
            canvas.drawText(shown, x, y, text)
            record?.let { it += Drawn(shown, textBounds(text, shown, x, y), true, lineSize) }
        }

        // The road and area, centred in the space left of the box (above it when too narrow).
        val road = s.road
        val place = s.area
        if (road != null || place != null) {
            val roadSize = 17f * d
            val areaSize = 15f * d
            val h2 = 40f * d
            val left = area.left + margin
            val right = box.left - margin
            val room = right - left
            val above = room < 170f * d
            val maxW = if (above) area.width() - margin * 2 else room
            text.typeface = bold; text.textSize = roadSize
            var roadText = road.orEmpty()
            var areaText = place?.let { if (road != null) "  ·  $it" else it }.orEmpty()
            val sidePad = 16f * d
            // Shorten the area first, then the road, so the road name stays.
            text.typeface = Typeface.DEFAULT; text.textSize = areaSize
            val areaFull = text.measureText(areaText)
            text.typeface = bold; text.textSize = roadSize
            val roadFull = text.measureText(roadText)
            val avail = maxW - sidePad * 2
            if (roadFull + areaFull > avail) {
                text.typeface = Typeface.DEFAULT; text.textSize = areaSize
                areaText = if (avail - roadFull > 60f * d) TextUtils.ellipsize(areaText, text, avail - roadFull, TextUtils.TruncateAt.END).toString() else ""
                text.typeface = bold; text.textSize = roadSize
                roadText = TextUtils.ellipsize(roadText, text, avail, TextUtils.TruncateAt.END).toString()
                if (roadText.isEmpty() && road == null) roadText = ""
            }
            text.typeface = bold; text.textSize = roadSize
            val rw = text.measureText(roadText)
            text.typeface = Typeface.DEFAULT; text.textSize = areaSize
            val aw = text.measureText(areaText)
            val pw = rw + aw + sidePad * 2
            if (rw + aw > 0f) {
                if (above) {
                    pill.set(box.right - pw, box.top - margin * .6f - h2, box.right, box.top - margin * .6f)
                    if (pill.left < area.left + margin) pill.offset(area.left + margin - pill.left, 0f)
                } else {
                    val cx = (left + right) / 2f
                    pill.set(cx - pw / 2f, box.bottom - h2, cx + pw / 2f, box.bottom)
                }
                shadow(canvas, pill, h2 / 2f, d)
                fill.style = Paint.Style.FILL; fill.color = card
                canvas.drawRoundRect(pill, h2 / 2f, h2 / 2f, fill)
                record?.let { it += Drawn("pill", RectF(pill), false) }
                val base = pill.centerY() + roadSize * .36f
                text.typeface = bold; text.textSize = roadSize; text.color = ink
                canvas.drawText(roadText, pill.left + sidePad, base, text)
                text.typeface = Typeface.DEFAULT; text.textSize = areaSize; text.color = muted
                canvas.drawText(areaText, pill.left + sidePad + rw, base, text)
            }
        }

        // Map credits, small in the top-left corner.
        text.typeface = Typeface.DEFAULT; text.textSize = 10f * d; text.color = muted
        text.setShadowLayer(2f * d, 0f, 0f, if (s.colors.dark) Color.BLACK else Color.WHITE)
        canvas.drawText(s.attribution, area.left + 8f * d, area.top + 16f * d, text)
        text.clearShadowLayer()
    }

    /** The vehicle: an arrow in a soft halo, grey when the position is old. */
    private fun puck(canvas: Canvas, p: PointF, s: OverlayState, d: Float) {
        val r = 13f * d
        fill.style = Paint.Style.FILL
        fill.color = if (s.colors.dark) 0x40FFFFFF else 0x30000000
        canvas.drawCircle(p.x, p.y, r * 1.9f, fill)
        canvas.withRotation(s.puckAngle, p.x, p.y) {
            path.reset()
            path.moveTo(p.x, p.y - r * 1.25f)
            path.lineTo(p.x + r, p.y + r)
            path.lineTo(p.x, p.y + r * .45f)
            path.lineTo(p.x - r, p.y + r)
            path.close()
            fill.color = if (s.puckFresh) s.colors.route.toColorInt() else 0xFF8D96A3.toInt()
            drawPath(path, fill)
            fill.style = Paint.Style.STROKE; fill.strokeWidth = 2.5f * d; fill.strokeJoin = Paint.Join.ROUND
            fill.color = Color.WHITE
            drawPath(path, fill)
        }
        record?.let { it += Drawn("puck", RectF(p.x - r, p.y - r, p.x + r, p.y + r), false) }
    }

    private fun shadow(canvas: Canvas, r: RectF, radius: Float, d: Float) {
        fill.style = Paint.Style.FILL
        fill.color = 0x26000000
        canvas.drawRoundRect(r.left, r.top + 2f * d, r.right, r.bottom + 3f * d, radius, radius, fill)
    }

    private companion object {
        const val INK = 0xFF1E2226.toInt()
        const val WARN = 0xFFE8772E.toInt()
        /** The engine drawing is this much wider than tall (818 × 574 units). */
        const val ENGINE_ASPECT = 818f / 574f
    }
}
