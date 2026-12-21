package com.canis.hejje.auto

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import android.os.Looper
import androidx.car.app.CarContext
import androidx.car.app.model.GridItem
import androidx.car.app.model.GridTemplate
import androidx.car.app.navigation.model.MapWithContentTemplate
import androidx.car.app.testing.TestCarContext
import androidx.car.app.versioning.CarAppApiLevels
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.canis.hejje.HejjeApp
import com.canis.hejje.domain.DriveSim
import com.canis.hejje.obd.ObdLive
import com.canis.hejje.obd.ObdSample
import com.canis.hejje.obd.ObdStatus
import com.canis.hejje.obd.ObdTripTotals
import com.canis.hejje.recording.LiveTrace
import com.canis.hejje.ui.trips.headingLabel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.abs

/** The car screen's engine (motion and drawing), the drive's OBD totals and the six tiles. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CarEngineTest {
    private val app: HejjeApp get() = ApplicationProvider.getApplicationContext()

    private fun sample(t: Long, rpm: Float, throttle: Float = 0f, load: Float = 20f, coolant: Float = 88f, speed: Float = 0f) =
        ObdSample(t, 0, speed = speed, rpm = rpm, coolant = coolant, load = load, throttle = throttle)

    @Test fun firingOrder_pairsPistons_andFiresOneAtATime() {
        val e = EngineMotion()
        val n = 4
        repeat(600) { e.step(1 / 60f, sample(it * 16L, 2000f, throttle = 40f), n) }
        val f = EngineMotion.firing(n)
        // A four-cylinder's pistons move in pairs: 1 with 4, 2 with 3.
        assertEquals(f[0] % 360f, f[3] % 360f, 0.01f)
        assertEquals(f[1] % 360f, f[2] % 360f, 0.01f)
        // At any moment at most one cylinder is burning.
        repeat(300) {
            e.step(1 / 60f, sample(10_000L + it * 16L, 2000f, throttle = 40f), n)
            assertTrue((0 until n).count { i -> e.lit(i, n) } <= 1)
        }
        for (cyl in 2..6) assertEquals(cyl, EngineMotion.firing(cyl).toSet().size)
    }

    @Test fun coasting_cutsFuel_noFlashes() {
        val e = EngineMotion()
        repeat(240) { e.step(1 / 60f, sample(it * 16L, 2200f, throttle = 0f, load = 5f), 4) }
        repeat(120) {
            e.step(1 / 60f, sample(4_000L + it * 16L, 2200f, throttle = 0f, load = 5f), 4)
            assertTrue((0 until 4).none { i -> e.lit(i, 4) })
        }
    }

    @Test fun readingsAFewTimesASecond_moveSmoothly() {
        // The adapter jumps from idle to 3,000 rpm and wide-open throttle between two readings.
        val e = EngineMotion()
        var reading = sample(0, 850f)
        var lastTheta = 0f
        var biggestRpmStep = 0f
        var biggestTurn = 0f
        var lastRpm = 0f
        repeat(600) { frame ->
            val ms = frame * 1000L / 60
            if (frame % 10 == 0) reading = if (ms < 3_000) sample(ms, 850f) else sample(ms, 3000f, throttle = 90f, load = 90f)
            e.step(1 / 60f, reading, 4)
            if (frame > 60) {
                biggestRpmStep = maxOf(biggestRpmStep, abs(e.rpm - lastRpm))
                biggestTurn = maxOf(biggestTurn, EngineMotion.mod(e.theta - lastTheta, 720f))
            }
            lastRpm = e.rpm
            lastTheta = e.theta
        }
        println("biggest rpm step per frame: $biggestRpmStep, biggest crank turn per frame: $biggestTurn°")
        // A 2,150 rpm jump spreads over several frames, and the crank never jumps: at 3,000 rpm,
        // 20 times slower, it turns 2.5 times a second, 15° a frame.
        assertTrue(biggestRpmStep < 2150f * 0.2f)
        assertTrue(biggestTurn <= 15.1f)
        // Stopped (no speed) and under the rev line: still the idle face, however hard the pedal.
        assertEquals(Mood.IDLE, e.mood.mood)
    }

    /** Without a throttle reading, the pedal drawn is estimated from the load, but the face goes by the load alone. */
    @Test fun noThrottleReading_loadAloneDecides() {
        val e = EngineMotion()
        repeat(240) { e.step(1 / 60f, sample(it * 16L, 2500f, throttle = Float.NaN, load = 70f, speed = 60f), 3, false, 5500) }
        assertTrue(e.throttle > 50f) // drawn pedal: (70 - 20) / 0.8 = 62.5 %
        assertEquals(Mood.CRUISE, e.mood.mood)
        // Load over 75 % with the speed not rising: struggling (the estimated pedal alone would not be).
        repeat(240) { e.step(1 / 60f, sample(4000L + it * 16L, 2500f, throttle = Float.NaN, load = 80f, speed = 60f), 3, false, 5500) }
        assertEquals(Mood.STRUGGLE, e.mood.mood)
    }

    /** Readings five times a second, timed by when each reply arrived. */
    private class Feed(val e: EngineMotion) {
        var ms = 0L
        fun read(speed: Float, frames: Int = 12, gapMs: Long = 200) {
            val s = ObdSample(ms, ms * 1_000_000L, speed = speed, rpm = 2000f, coolant = 88f, load = 30f, throttle = 15f)
            repeat(frames) { e.step(1 / 60f, s, 3) }
            ms += gapMs
        }
    }

    @Test fun hardBraking_fromTheReplyTimes_showsAtOnce() {
        val f = Feed(EngineMotion())
        repeat(30) { f.read(60f) }
        assertEquals(Mood.CRUISE, f.e.mood.mood)
        var v = 60f
        repeat(6) { v -= 3f; f.read(v) } // 15 km/h per second
        assertEquals(-15f, f.e.speedRate, .5f)
        assertEquals(Mood.WHOA, f.e.mood.mood)
    }

    @Test fun speedRate_ignoresWholeKmhSteps_gentleBraking_andGaps() {
        // One 1 km/h step: measured over a second, not over the 0.2 s between two replies.
        val a = Feed(EngineMotion())
        repeat(10) { a.read(40f) }
        a.read(39f)
        assertEquals(-1f, a.e.speedRate, .1f)
        // Gentle braking, 6 km/h per second: not hard braking.
        val b = Feed(EngineMotion())
        repeat(30) { b.read(60f) }
        var v = 60f
        repeat(10) { v -= 1.2f; b.read(v) }
        assertEquals(-6f, b.e.speedRate, .5f)
        assertTrue(b.e.mood.mood != Mood.WHOA)
        // A 2 s gap in the replies: no rate (nothing 0.5 to 1.5 s before), so no hard braking from it.
        val c = Feed(EngineMotion())
        repeat(10) { c.read(60f) }
        c.read(60f, gapMs = 2000)
        c.read(30f)
        assertTrue(c.e.speedRate.isNaN())
        assertTrue(c.e.mood.mood != Mood.WHOA)
    }

    @Test fun noReadings_engineSettles() {
        val e = EngineMotion()
        repeat(120) { e.step(1 / 60f, sample(it * 16L, 900f), 4) }
        assertTrue(e.live && e.animating)
        repeat(600) { e.step(1 / 60f, null, 4) }
        assertFalse(e.live)
        assertFalse(e.animating)
    }

    @Test fun tripTotals_countFuelIdleAndDistanceLikeTheTripPage() {
        val totals = ObdTripTotals()
        var t = 0L
        fun add(seconds: Int, rpm: Float, speed: Float, perHour: Float) = repeat(seconds * 5) {
            totals.add(sample(t, rpm, speed = speed), perHour) { it / 3.6f }
            t += 200
        }
        add(60, 800f, 0f, 0.8f) // a minute idling at 0.8 L/h
        add(120, 2000f, 54f, 4.5f) // two minutes at 54 km/h, 4.5 L/h
        t += 10_000 // a 10 s dropout is not counted
        totals.add(sample(t, 2000f, speed = 54f), 4.5f) { it / 3.6f }
        assertTrue("idle ${totals.idleMs}", abs(totals.idleMs - 60_000L) <= 400L)
        assertEquals(0.8 / 60 + 4.5 / 30, totals.fuel, 0.002)
        assertEquals(1800.0, totals.distanceM, 20.0)
        assertEquals(1.8f / (0.8f / 60 + 4.5f / 30), totals.economy, 0.15f)
        assertTrue(ObdTripTotals().economy.isNaN())
    }

    private fun engineAt(
        rpm: Float, throttle: Float, load: Float, coolant: Float, seconds: Float = 3f,
        speed: Float = 0f, mil: Boolean = false, maxRpm: Int = 5500, cylinders: Int = 4,
    ): EngineMotion {
        val e = EngineMotion()
        val frames = (seconds * 60).toInt()
        // A first reading at closed throttle, so the pedal counts from there.
        e.step(1 / 60f, sample(0, rpm, 0f, load, coolant, speed), cylinders, mil, maxRpm)
        repeat(frames) { e.step(1 / 60f, sample(it * 16L, rpm, throttle, load, coolant, speed), cylinders, mil, maxRpm) }
        return e
    }

    /** An engine that was off and has just been started: the starter turns, then it catches at idle. */
    private fun starting(caught: Boolean): EngineMotion {
        val e = EngineMotion()
        repeat(30) { e.step(1 / 60f, sample(it * 16L, 0f), 4) }
        repeat(50) { e.step(1 / 60f, sample(it * 16L, 250f), 4) }
        if (caught) repeat(20) { e.step(1 / 60f, sample(it * 16L, 1300f), 4) }
        return e
    }

    @Test fun drawnEngine_staysInsideItsArea_inEveryState() {
        val art = EngineArt()
        val dir = File("build/screens").apply { mkdirs() }
        val w = 720
        val h = 360
        val area = RectF(60f, 40f, 660f, 320f)
        val still = EngineMotion().apply { step(0.1f, null, 4) }
        val cases = listOf(
            Triple("idle", 4, engineAt(800f, 0f, 20f, 88f)),
            Triple("cruise", 4, engineAt(2000f, 20f, 40f, 88f, speed = 60f)),
            Triple("coast", 4, engineAt(1800f, 0f, 0f, 88f, speed = 60f)),
            Triple("push", 4, engineAt(3000f, 85f, 90f, 90f, speed = 70f)),
            Triple("rev", 4, engineAt(4200f, 50f, 70f, 90f, speed = 80f)),
            Triple("hot", 4, engineAt(900f, 0f, 30f, 108f)),
            Triple("cold", 4, engineAt(1100f, 0f, 30f, 30f)),
            Triple("check", 4, engineAt(800f, 0f, 20f, 88f, mil = true)),
            Triple("off", 4, engineAt(0f, 0f, 0f, 88f)),
            Triple("cranking", 4, starting(caught = false)),
            Triple("caught", 4, starting(caught = true)),
            Triple("three", 3, engineAt(900f, 0f, 21f, 88f, cylinders = 3)),
            Triple("six", 6, engineAt(2400f, 40f, 50f, 88f, speed = 50f, cylinders = 6)),
            Triple("waiting", 4, still),
        )
        for (dark in listOf(true, false)) for ((name, cylinders, e) in cases) {
            if (!dark && name !in setOf("idle", "cold", "waiting")) continue
            val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap).apply { drawColor(if (dark) 0xFF1B2027.toInt() else 0xFFFFFFFF.toInt()) }
            art.draw(canvas, area, cylinders, e, dark)
            File(dir, "auto-engine-$name${if (dark) "" else "-day"}.png").outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            // Nothing outside its area (the puffs are kept in).
            val bg = bitmap.getPixel(0, 0)
            for (y in 0 until h step 3) for (x in 0 until w step 3) {
                if (!area.contains(x.toFloat(), y.toFloat())) assertEquals("$name drew outside its area at $x,$y", bg, bitmap.getPixel(x, y))
            }
        }
    }
}
