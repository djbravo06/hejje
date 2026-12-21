package com.canis.hejje.auto

import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import androidx.core.graphics.withClip
import androidx.core.graphics.withTranslation
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** What a drawing drew, for layout tests: each text with its ink bounds, and the solid parts. */
internal class Drawn(val what: String, val rect: RectF, val text: Boolean, val size: Float = 0f)

/**
 * The engine mascot: the engine from the side with its face, moving with [EngineMotion] (its
 * pistons, lit cylinders, exhaust puffs, mood and marks), fitted into any rectangle. The car map
 * draws it small in its box.
 */
internal class EngineArt {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bold = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    private val ring = RectF()
    private val rect = RectF()
    private val path = Path()
    /** The engine while the adapter does not answer: grey and faded. */
    private val greyLayer = Paint().apply { colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) }); alpha = 150 }

    /** Set by tests: the parts drawn are listed here. */
    var record: MutableList<Drawn>? = null

    /** Draws [e] with [cylinders] as large as fits in [area], centred; the puffs stay inside it. */
    fun draw(canvas: Canvas, area: RectF, cylinders: Int, e: EngineMotion, dark: Boolean) {
        if (area.width() <= 0f || area.height() <= 0f) return
        val n = cylinders.coerceIn(EngineMotion.MIN_CYLINDERS, EngineMotion.MAX_CYLINDERS)
        val sc = minOf(area.width() / (X1 - X0), area.height() / (Y1 - Y0))
        val ox = area.centerX() - (X0 + X1) / 2f * sc
        val oy = area.centerY() - (Y0 + Y1) / 2f * sc
        record?.let { it += Drawn("engine", RectF(ox + 56f * sc, oy + 73f * sc, ox + 824f * sc, oy + 630f * sc), false) }
        canvas.withClip(area) { engine(canvas, ox, oy, sc, n, e, dark) }
    }

    private fun fill(color: Int) {
        paint.reset()
        paint.isAntiAlias = true
        paint.style = Paint.Style.FILL
        paint.color = color
    }

    /** A thin dark edge, as drawn round every part. */
    private fun edge(width: Float, color: Int = LINE) {
        paint.reset()
        paint.isAntiAlias = true
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = width
        paint.strokeJoin = Paint.Join.MITER
        paint.color = color
    }

    /** A filled part with its edge; [radius] rounds the corners. */
    private fun Canvas.part(l: Float, t: Float, r: Float, b: Float, color: Int, line: Float = 1.5f, radius: Float = 0f) {
        rect.set(l, t, r, b)
        fill(color)
        drawRoundRect(rect, radius, radius, paint)
        edge(line)
        drawRoundRect(rect, radius, radius, paint)
    }

    private fun Canvas.shape(color: Int, line: Float = 1f) {
        fill(color)
        drawPath(path, paint)
        edge(line)
        drawPath(path, paint)
    }

    private fun poly(vararg xy: Float, close: Boolean = true) {
        path.reset()
        path.moveTo(xy[0], xy[1])
        var i = 2
        while (i < xy.size) { path.lineTo(xy[i], xy[i + 1]); i += 2 }
        if (close) path.close()
    }

    /** A line of [width] in [color] along [path] (square or butt ends, sharp corners). */
    private fun Canvas.line(color: Int, width: Float, cap: Paint.Cap = Paint.Cap.BUTT) {
        edge(width, color)
        paint.strokeCap = cap
        drawPath(path, paint)
    }

    /**
     * The engine from the side, in drawing units (x 32–850, y 66–640), centred on the block at x 441:
     * air box, intake pipe and throttle body (its flap follows the pedal) into the intake manifold
     * on top; the cylinder head with one square per cylinder, lit in firing order; copper exhaust
     * pipes across the top of the block, down the side, through a slim converter to the tail pipe;
     * the cream block with the face; the oil pan. The engine moves with its mood; the mark in the
     * top-right corner and the puffs stay put.
     */
    private fun engine(canvas: Canvas, ox: Float, oy: Float, sc: Float, n: Int, e: EngineMotion, dark: Boolean) {
        val look = e.mood.look
        val t = e.clock - e.mood.lookSince
        if (look.grey) canvas.saveLayer(null, greyLayer) else canvas.save()
        canvas.translate(ox, oy)
        canvas.scale(sc, sc)

        canvas.save()
        move(canvas, look.move, t)
        // Oil pan with its ribs, and the rail under the block.
        poly(255f, 586f, 628f, 586f, 600f, 628f, 283f, 628f)
        canvas.shape(HEAD_GREY, 4f)
        fill(STRIP)
        for (x in floatArrayOf(302f, 371f, 441f, 511f, 580f)) { rect.set(x - 4.5f, 594f, x + 4.5f, 618f); canvas.drawRoundRect(rect, 4.5f, 4.5f, paint) }
        canvas.part(245f, 568f, 638f, 586f, METAL, 4f, 6f)
        // The block, tinted by the mood.
        val block = when (look.tint) { Tint.HOT -> HOT_BLOCK; Tint.COLD -> COLD_BLOCK; Tint.NONE -> CREAM }
        canvas.part(270f, 318f, 612f, 570f, block, 4f, 18f)

        // Exhaust: a pipe from each cylinder into one across the block, down the side, converter, tail pipe.
        val xs = cylinderXs(n)
        path.reset()
        val x0 = xs[0]
        path.moveTo(x0, 330f); path.lineTo(x0, 345f); path.quadTo(x0, 362f, x0 + 18f, 362f); path.lineTo(650f, 362f)
        path.quadTo(690f, 362f, 690f, 402f); path.lineTo(690f, 482f); path.quadTo(690f, 522f, 716f, 522f)
        for (k in 1 until xs.size) { path.moveTo(xs[k], 330f); path.lineTo(xs[k], 362f) }
        pipe(canvas)
        rect.set(712f, 503f, 786f, 541f)
        fill(COPPER_DARK); canvas.drawRoundRect(rect, 8f, 8f, paint)
        edge(4.5f, COPPER_EDGE); canvas.drawRoundRect(rect, 8f, 8f, paint)
        edge(3f, COPPER_EDGE); paint.alpha = 140
        canvas.drawLine(737f, 504f, 737f, 540f, paint); canvas.drawLine(761f, 504f, 761f, 540f, paint)
        path.reset(); path.moveTo(786f, 522f); path.lineTo(812f, 522f)
        pipe(canvas)
        rect.set(810f, 510f, 822f, 534f)
        fill(COPPER); canvas.drawRoundRect(rect, 4f, 4f, paint)
        edge(4.5f, COPPER_EDGE); canvas.drawRoundRect(rect, 4f, 4f, paint)

        // Cylinder head with a square per cylinder (lit while that cylinder burns), exhaust ports under it.
        canvas.part(245f, 245f, 638f, 328f, HEAD_GREY, 4f, 8f)
        val lw = if (n >= 6) 28f else if (n == 5) 29f else 30f
        val pw = if (n >= 6) 34f else if (n == 5) 35f else 38f
        val rw = if (n >= 6) 20f else 22f
        for ((i, x) in xs.withIndex()) {
            val lit = !look.grey && e.lit(i, n)
            canvas.part(x - lw / 2f, 268f, x + lw / 2f, 266f + lw, if (lit) LIT else METAL, 3.5f, 5f)
            record?.let { if (lit) it += Drawn("lit $i", RectF(x - lw / 2f, 268f, x + lw / 2f, 266f + lw), false) }
        }
        for (x in xs) canvas.part(x - pw / 2f, 318f, x + pw / 2f, 333f, METAL, 3.5f, 4f)
        canvas.part(262f, 230f, 622f, 256f, STRIP, 4f, 8f)

        // Intake: runners, manifold, elbow, throttle body with its flap, pipe, air box.
        for (x in xs) canvas.part(x - rw / 2f, 200f, x + rw / 2f, 234f, METAL, 3.5f)
        canvas.part(270f, 155f, 612f, 205f, METAL, 4f, 10f)
        path.reset()
        path.moveTo(258f, 110f); path.lineTo(286f, 110f); path.quadTo(318f, 110f, 318f, 142f); path.lineTo(318f, 158f)
        path.lineTo(282f, 158f); path.lineTo(282f, 146f); path.lineTo(258f, 146f); path.close()
        canvas.shape(METAL, 4f)
        canvas.part(168f, 110f, 208f, 146f, METAL, 4f)
        canvas.part(198f, 96f, 262f, 160f, METAL, 4f, 10f)
        fill(DISC); canvas.drawCircle(230f, 128f, 22f, paint)
        edge(4f); canvas.drawCircle(230f, 128f, 22f, paint)
        val flap = Math.toRadians((90f - (if (e.turnsPerSecond > 0f) e.throttle else 0f) * .9f).toDouble()).toFloat()
        edge(7f, CREAM)
        paint.strokeCap = Paint.Cap.ROUND
        canvas.drawLine(230f + 18f * sin(flap), 128f - 18f * cos(flap), 230f - 18f * sin(flap), 128f + 18f * cos(flap), paint)
        canvas.part(58f, 75f, 172f, 180f, AIR_BOX, 4f, 10f)
        fill(METAL)
        for (x in floatArrayOf(82f, 109f, 136f)) { rect.set(x - 5f, 98f, x + 5f, 158f); canvas.drawRoundRect(rect, 2f, 2f, paint) }

        // The face: eyes (blinking now and then) and mouth.
        canvas.save()
        if (look.blinks) {
            val p = EngineMotion.mod(t, BLINK) / BLINK
            val s = when {
                p < .94f -> 1f
                p < .97f -> 1f - .9f * (p - .94f) / .03f
                else -> .1f + .9f * (p - .97f) / .03f
            }
            canvas.scale(1f, s, FACE_X, if (look.eyes == Eyes.HALF) EYE_Y + 11f else EYE_Y)
        }
        eye(canvas, FACE_X - 67f, look.eyes, -1)
        eye(canvas, FACE_X + 67f, look.eyes, 1)
        canvas.restore()
        mouth(canvas, look.mouth)
        canvas.restore()

        mark(canvas, look.mark, t)

        // Exhaust puffs: grey, white vapour while the engine is cold.
        for (p in e.puffs) {
            val a = (1f - p.life / EngineMotion.PUFF_LIFE).coerceIn(0f, 1f)
            if (p.cold) {
                fill(0xFFFFFFFF.toInt()); paint.alpha = (.9f * a * 255).toInt()
                canvas.drawCircle(p.x, p.y, p.r, paint)
                edge(2f, 0xFFB9C1CB.toInt()); paint.alpha = (.9f * a * 255).toInt()
                canvas.drawCircle(p.x, p.y, p.r, paint)
            } else {
                fill(if (dark) 0xFFCDD2DA.toInt() else 0xFF969CA4.toInt()); paint.alpha = (.5f * a * 255).toInt()
                canvas.drawCircle(p.x, p.y, p.r, paint)
            }
        }
        canvas.restore()
    }

    /** The copper pipe along [path]: a dark edge, then the copper. */
    private fun pipe(canvas: Canvas) {
        edge(27f, COPPER_EDGE); paint.strokeJoin = Paint.Join.ROUND
        canvas.drawPath(path, paint)
        edge(18f, COPPER); paint.strokeJoin = Paint.Join.ROUND
        canvas.drawPath(path, paint)
    }

    /** Where each cylinder's square, ports and pipes sit, centred on the block. */
    private fun cylinderXs(n: Int): FloatArray {
        val span = minOf(260f, 170f + n * 15f)
        return FloatArray(n) { i -> if (n > 1) FACE_X - span / 2f + i * span / (n - 1) else FACE_X }
    }

    /** The mood's sign in the top-right corner (only six moods have one). */
    private fun mark(canvas: Canvas, mark: Mark, t: Float) {
        val pulse = (.675f + .325f * cos(2f * PI.toFloat() * EngineMotion.mod(t, 1.6f) / 1.6f)).coerceIn(0f, 1f)
        when (mark) {
            Mark.NONE -> Unit
            Mark.CHECK -> {
                canvas.part(694f, 194f, 750f, 250f, ORANGE, 3.5f, 10f)
                fill(0xFFFFFFFF.toInt())
                rect.set(717f, 204f, 727f, 230f); canvas.drawRoundRect(rect, 2f, 2f, paint)
                rect.set(717f, 234f, 727f, 243f); canvas.drawRoundRect(rect, 2f, 2f, paint)
            }
            Mark.HEAT -> {
                edge(6f, HEAT); paint.strokeCap = Paint.Cap.ROUND; paint.alpha = (pulse * 255).toInt()
                for (x in floatArrayOf(700f, 724f, 748f)) {
                    path.reset(); path.moveTo(x, 252f)
                    path.rQuadTo(11f, -11f, 0f, -22f); path.rQuadTo(-11f, -11f, 0f, -22f); path.rQuadTo(11f, -11f, 0f, -22f)
                    canvas.drawPath(path, paint)
                }
            }
            Mark.FROST -> {
                edge(6f, FROST); paint.strokeCap = Paint.Cap.ROUND; paint.alpha = (pulse * 255).toInt()
                val r = 24f
                canvas.drawLine(722f, 222f - r, 722f, 222f + r, paint)
                canvas.drawLine(722f - r * .87f, 222f - r / 2f, 722f + r * .87f, 222f + r / 2f, paint)
                canvas.drawLine(722f - r * .87f, 222f + r / 2f, 722f + r * .87f, 222f - r / 2f, paint)
            }
            Mark.ZZ -> {
                val p = EngineMotion.mod(t, ZZ) / ZZ
                val rise = 1f - (1f - p) * (1f - p)
                val a = if (p < .4f) p / .4f else (1f - p) / .6f
                paint.reset()
                paint.isAntiAlias = true
                paint.typeface = bold
                paint.color = SIGN
                paint.alpha = (a * 255).toInt().coerceIn(0, 255)
                canvas.withTranslation(15f * rise, 10f - 30f * rise) {
                    paint.textSize = 40f
                    drawText("z", 690f, 250f, paint)
                    paint.textSize = 27f
                    drawText("z", 724f, 214f, paint)
                }
            }
            Mark.DOTS -> {
                edge(4f, SIGN)
                rect.set(676f, 200f, 772f, 248f); canvas.drawRoundRect(rect, 24f, 24f, paint)
                // The dots appear one by one, then start again.
                val shown = (EngineMotion.mod(t, 2.4f) / .6f).toInt()
                fill(SIGN)
                for ((k, x) in floatArrayOf(702f, 724f, 746f).withIndex()) if (k < shown) canvas.drawCircle(x, 224f, 6f, paint)
            }
            Mark.UNPLUGGED -> {
                fill(SIGN)
                for (b in arrayOf(
                    floatArrayOf(668f, 204f, 698f, 234f, 6f), floatArrayOf(652f, 211f, 668f, 217f, 2f), floatArrayOf(652f, 222f, 668f, 228f, 2f),
                    floatArrayOf(734f, 204f, 764f, 234f, 6f), floatArrayOf(764f, 216f, 780f, 222f, 2f),
                )) { rect.set(b[0], b[1], b[2], b[3]); canvas.drawRoundRect(rect, b[4], b[4], paint) }
                edge(6f, SIGN); paint.strokeCap = Paint.Cap.ROUND
                canvas.drawLine(708f, 246f, 724f, 192f, paint)
            }
        }
    }

    /** The whole engine's motion for its mood, [t] seconds into it, around the oil pan's bottom centre. */
    private fun move(canvas: Canvas, m: Move, t: Float) {
        if (m == Move.NONE) return
        val p = if (m == Move.LURCH) (t / m.period).coerceIn(0f, 1f) else EngineMotion.mod(t, m.period) / m.period
        val w = (1f - cos(2f * PI.toFloat() * p)) / 2f // 0, 1 half way, 0
        val s = sin(2f * PI.toFloat() * p)
        var dx = 0f; var dy = 0f; var sx = 1f; var sy = 1f; var rot = 0f
        when (m) {
            Move.BOB -> { dy = -6f * w; sx = 1f - .008f * w; sy = 1f + .008f * w }
            Move.SHAKE -> { dx = -3f * s; dy = if (s > 0f) -2f * s else 0f }
            Move.BUZZ, Move.CATCH -> { dx = 1.6f * w; dy = -1.2f * w }
            Move.SQUASH -> { sx = 1f + .02f * w; sy = 1f - .035f * w }
            Move.FLOAT -> { dy = -5f * w; rot = -.8f * cos(2f * PI.toFloat() * p) }
            Move.BREATHE -> { sx = 1f + .006f * w; sy = 1f - .01f * w }
            Move.JITTER -> dx = when {
                p < .2f -> -4f * p / .2f
                p < .4f -> -4f + 8f * (p - .2f) / .2f
                p < .6f -> 4f - 6f * (p - .4f) / .2f
                else -> -2f + 2f * (p - .6f) / .4f
            }
            Move.LUG -> { dy = 4f * w; sx = 1f + .01f * w; sy = 1f - .02f * w }
            Move.STRAIN -> { sx = 1f + .015f * w; sy = 1f - .03f * w; dx = 1.6f * s }
            Move.SHIVER -> dx = 2f * s
            // Hard braking: a dip forward and a little bounce, once.
            Move.LURCH -> {
                val k = when {
                    p < .22f -> sin(PI.toFloat() * p / .22f)
                    p < .5f -> -.25f * sin(PI.toFloat() * (p - .22f) / .28f)
                    else -> 0f
                }
                dy = 9f * k; sx = 1f + .015f * k; sy = 1f - .04f * k
            }
            Move.NONE -> Unit
        }
        canvas.translate(PIVOT_X + dx, PIVOT_Y + dy)
        canvas.rotate(rot)
        canvas.scale(sx, sy)
        canvas.translate(-PIVOT_X, -PIVOT_Y)
    }

    private fun eye(canvas: Canvas, cx: Float, shape: Eyes, side: Int) {
        val w = 36f
        val h = 44f
        val x = cx - w / 2f
        val y = EYE_Y - h / 2f
        fun box(l: Float, t: Float, r: Float, b: Float, radius: Float) { rect.set(l, t, r, b); fill(FACE); canvas.drawRoundRect(rect, radius, radius, paint) }
        fun stroke(vararg xy: Float) { poly(*xy, close = false); edge(9f, FACE); paint.strokeCap = Paint.Cap.SQUARE; canvas.drawPath(path, paint) }
        when (shape) {
            Eyes.OPEN -> box(x, y, x + w, y + h, 3f)
            Eyes.WIDE -> {
                box(x - 5f, y - 5f, x + w + 5f, y + h + 5f, 4f)
                fill(CREAM); canvas.drawRect(cx - 5f, EYE_Y - 9f, cx + 5f, EYE_Y + 1f, paint)
            }
            Eyes.HALF -> box(x, EYE_Y, x + w, y + h, 3f)
            Eyes.CLOSED -> box(x - 2f, EYE_Y + 4f, x + w + 2f, EYE_Y + 11f, 2f)
            Eyes.HAPPY -> stroke(x, EYE_Y + 10f, cx, EYE_Y - 8f, x + w, EYE_Y + 10f)
            Eyes.CONTENT -> stroke(x, EYE_Y - 2f, x + 8f, EYE_Y + 10f, x + w - 8f, EYE_Y + 10f, x + w, EYE_Y - 2f)
            Eyes.SQUEEZE -> if (side < 0) stroke(x + 3f, y + 8f, x + w - 3f, EYE_Y, x + 3f, y + h - 8f)
            else stroke(x + w - 3f, y + 8f, x + 3f, EYE_Y, x + w - 3f, y + h - 8f)
            Eyes.WORRIED -> {
                if (side < 0) poly(x, y + 14f, x + w, y, x + w, y + h, x, y + h) else poly(x, y, x + w, y + 14f, x + w, y + h, x, y + h)
                fill(FACE); canvas.drawPath(path, paint)
            }
            Eyes.DETERMINED -> {
                if (side < 0) poly(x, y, x + w, y + 16f, x + w, y + h, x, y + h) else poly(x, y + 16f, x + w, y, x + w, y + h, x, y + h)
                fill(FACE); canvas.drawPath(path, paint)
            }
        }
    }

    private fun mouth(canvas: Canvas, shape: Mouth) {
        val cx = FACE_X
        val y = MOUTH_Y
        fun box(l: Float, t: Float, r: Float, b: Float, radius: Float) { rect.set(l, t, r, b); fill(FACE); canvas.drawRoundRect(rect, radius, radius, paint) }
        fun stroke(width: Float, vararg xy: Float) { poly(*xy, close = false); edge(width, FACE); paint.strokeCap = Paint.Cap.SQUARE; canvas.drawPath(path, paint) }
        when (shape) {
            Mouth.FLAT -> box(cx - 26f, y - 4f, cx + 26f, y + 6f, 2f)
            Mouth.SMALL -> box(cx - 11f, y - 4f, cx + 11f, y + 5f, 2f)
            Mouth.SMILE -> stroke(9f, cx - 40f, y - 10f, cx - 40f, y + 6f, cx + 40f, y + 6f, cx + 40f, y - 10f)
            Mouth.SOFT -> stroke(7f, cx - 24f, y - 6f, cx - 24f, y + 5f, cx + 24f, y + 5f, cx + 24f, y - 6f)
            Mouth.BIG -> {
                path.reset()
                path.moveTo(cx - 34f, y - 10f); path.lineTo(cx + 34f, y - 10f); path.lineTo(cx + 34f, y + 8f)
                path.quadTo(cx + 34f, y + 22f, cx + 20f, y + 22f); path.lineTo(cx - 20f, y + 22f)
                path.quadTo(cx - 34f, y + 22f, cx - 34f, y + 8f); path.close()
                fill(FACE); canvas.drawPath(path, paint)
                path.reset(); path.moveTo(cx - 14f, y + 18f); path.quadTo(cx, y + 6f, cx + 14f, y + 18f); path.close()
                fill(TONGUE); canvas.drawPath(path, paint)
            }
            Mouth.GRIN -> {
                box(cx - 32f, y - 11f, cx + 32f, y + 13f, 4f)
                fill(CREAM); canvas.drawRect(cx - 26f, y - 6f, cx + 26f, y + 2f, paint)
            }
            Mouth.GRIT -> {
                box(cx - 32f, y - 10f, cx + 32f, y + 12f, 3f)
                edge(2.4f, CREAM)
                for (d in floatArrayOf(-16f, 0f, 16f)) canvas.drawLine(cx + d, y - 10f, cx + d, y + 12f, paint)
                canvas.drawLine(cx - 32f, y + 1f, cx + 32f, y + 1f, paint)
            }
            Mouth.O -> { rect.set(cx - 15f, y - 16f, cx + 15f, y + 20f); fill(FACE); canvas.drawOval(rect, paint) }
            Mouth.ROUND -> { edge(7f, FACE); canvas.drawCircle(cx, y + 2f, 10f, paint) }
            Mouth.WAVY -> stroke(7f, cx - 30f, y + 5f, cx - 15f, y - 6f, cx, y + 5f, cx + 15f, y - 6f, cx + 30f, y + 5f)
            Mouth.CHATTER -> stroke(6f, cx - 20f, y + 3f, cx - 12f, y - 5f, cx - 4f, y + 3f, cx + 4f, y - 5f, cx + 12f, y + 3f, cx + 20f, y - 5f)
            Mouth.TONGUE -> {
                box(cx - 22f, y - 10f, cx + 22f, y + 12f, 4f)
                rect.set(cx - 12f, y + 3f, cx + 12f, y + 21f)
                fill(TONGUE_PINK); canvas.drawRoundRect(rect, 9f, 9f, paint)
                edge(2.5f); canvas.drawRoundRect(rect, 9f, 9f, paint)
            }
        }
    }

    private companion object {
        /** The drawing's extent in its own units, centred on the block (x 441). */
        const val X0 = 32f
        const val X1 = 850f
        const val Y0 = 66f
        const val Y1 = 640f
        const val PIVOT_X = 441f
        const val PIVOT_Y = 628f
        const val FACE_X = 441f
        const val EYE_Y = 462f
        const val MOUTH_Y = 524f
        const val BLINK = 3.5f
        const val ZZ = 2.4f
        const val LINE = 0xFF2B3139.toInt()
        const val CREAM = 0xFFE8DFCC.toInt()
        const val HOT_BLOCK = 0xFFF0C4B2.toInt()
        const val COLD_BLOCK = 0xFFCDDFEE.toInt()
        const val FACE = 0xFF262C34.toInt()
        const val METAL = 0xFFA3ABB4.toInt()
        const val HEAD_GREY = 0xFF67727E.toInt()
        const val STRIP = 0xFF46505B.toInt()
        const val AIR_BOX = 0xFF434C57.toInt()
        const val DISC = 0xFF3E4651.toInt()
        const val LIT = 0xFFE8B84A.toInt()
        const val COPPER = 0xFFC48A55.toInt()
        const val COPPER_DARK = 0xFF8F5634.toInt()
        const val COPPER_EDGE = 0xFF5A4232.toInt()
        const val ORANGE = 0xFFE8772E.toInt()
        const val HEAT = 0xFFE8713A.toInt()
        const val FROST = 0xFF7FB2E0.toInt()
        const val SIGN = 0xFF8D96A3.toInt()
        const val TONGUE = 0xFFD9785E.toInt()
        const val TONGUE_PINK = 0xFFE07F86.toInt()
    }
}

/** Ink bounds of [s] drawn at ([x], [y]) with [paint]: width by advance, height by the glyphs. */
internal fun textBounds(paint: Paint, s: String, x: Float, y: Float, tmp: Rect = Rect()): RectF {
    val w = paint.measureText(s)
    val left = when (paint.textAlign) {
        Paint.Align.CENTER -> x - w / 2f
        Paint.Align.RIGHT -> x - w
        else -> x
    }
    paint.getTextBounds(s, 0, s.length, tmp)
    return RectF(left, y + tmp.top, left + w, y + tmp.bottom)
}
