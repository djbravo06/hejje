package com.canis.hejje.auto

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import androidx.test.core.app.ApplicationProvider
import com.canis.hejje.HejjeApp
import com.canis.hejje.domain.DriveSim
import com.canis.hejje.obd.Elm
import com.canis.hejje.obd.ObdSample
import com.canis.hejje.recording.LiveTrace
import com.canis.hejje.ui.trips.headingLabel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.random.Random

/**
 * The car engine under stress: random drives, readings no car sends, every face at every size,
 * and the OBD read-only guard. Notes and a picture of every face go to build/qa/.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class EngineStressTest {
    private val app: HejjeApp get() = ApplicationProvider.getApplicationContext()
    private val out = File("build/qa").apply { mkdirs() }

    private fun note(file: String, s: String) {
        println("QA[$file]: $s")
        File(out, "$file.txt").appendText(s + "\n")
    }

    private fun sample(rpm: Float, throttle: Float = 0f, load: Float = 20f, coolant: Float = 88f, speed: Float = 0f) =
        ObdSample(0, 0, speed = speed, rpm = rpm, coolant = coolant, load = load, throttle = throttle)

    private val runningMoods = Mood.entries.toSet() - setOf(Mood.NO_ADAPTER, Mood.OFF, Mood.STARTING)

    // ---------------------------------------------------------------- moods

    /** 60 random drives through EngineMood: the face never flickers and never lags the rules by more than the hold. */
    @Test fun fuzz_moods_holdAndHonesty() {
        File(out, "moods.txt").delete()
        var updates = 0
        var worstLag = 0f
        var fastestFlip = Float.MAX_VALUE
        val seen = HashSet<Look>()
        for (seed in 1..60) {
            val rnd = Random(seed)
            val m = EngineMood()
            var now = 0f
            var lastRunningChange = Float.NaN
            var lastMood = m.mood
            var disagreeSince = Float.NaN
            var r: MoodReadings? = null
            var rpm = 0f
            var target = MoodReadings(0f, 0f, 20f, 88f, 0f)
            repeat(20_000) {
                now += 0.2f // readings at 5 a second, like the adapter
                if (rnd.nextInt(60) == 0) {
                    target = MoodReadings(
                        rpm = listOf(0f, 250f, 800f, 999f, 1200f, 1399f, 1500f, 2500f, 3849f, 3850f, 5000f)[rnd.nextInt(11)],
                        throttle = listOf(0f, 1.9f, 2f, 10f, 10.1f, 20f, 50f, 50.1f, 100f, Float.NaN)[rnd.nextInt(10)],
                        load = listOf(0f, 19.9f, 20f, 30.1f, 40f, 49.9f, 50f, 70.1f, 75f, 75.1f, Float.NaN)[rnd.nextInt(11)],
                        coolant = listOf(20f, 49.9f, 50f, 88f, 88f, 88f, 105f, 105.1f, Float.NaN)[rnd.nextInt(9)],
                        speed = listOf(0f, 5f, 5.1f, 10.1f, 40f, 60f, 100f, Float.NaN)[rnd.nextInt(8)],
                        mil = rnd.nextInt(15) == 0,
                        maxRpm = listOf(0, 5500)[rnd.nextInt(2)],
                        speedRate = listOf(Float.NaN, -15f, -12f, -11.9f, 0f, 0f, .9f, 1f, 3f, 5f)[rnd.nextInt(10)],
                    )
                }
                // The rpm climbs through cranking when the engine starts, like a real start.
                rpm = when {
                    target.rpm < 50f -> target.rpm
                    rpm < 50f -> 250f
                    rpm < 500f && rnd.nextInt(5) != 0 -> rpm
                    else -> target.rpm
                }
                r = if (rnd.nextInt(300) == 0) null else target.copy(rpm = rpm)
                m.update(now, r)
                updates++
                seen += m.look
                // Running moods change no faster than the hold.
                if (m.mood != lastMood) {
                    if (lastMood in runningMoods && m.mood in runningMoods) {
                        val gap = now - lastRunningChange
                        fastestFlip = minOf(fastestFlip, gap)
                        // Hard braking is the one mood that shows at once.
                        if (m.mood != Mood.WHOA) assertTrue("seed $seed: ${lastMood}→${m.mood} after ${gap}s", gap >= EngineMood.HOLD - 1e-3f)
                    }
                    lastRunningChange = now
                    lastMood = m.mood
                }
                // The face shown matches the mood (Starting has its own steps).
                if (m.mood != Mood.STARTING) assertEquals(EngineMood.lookOf(m.mood), m.look)
                // Honesty: a running mood never disagrees with the rules for longer than the hold.
                val readings = r
                val wrong = m.mood in runningMoods && readings != null && EngineMood.decide(readings, m.held(now)) != m.mood
                if (wrong) {
                    if (disagreeSince.isNaN()) disagreeSince = now
                    val lag = now - disagreeSince
                    worstLag = maxOf(worstLag, lag)
                    assertTrue("seed $seed: ${m.mood} vs ${EngineMood.decide(readings!!, m.held(now))} for ${lag}s", lag <= EngineMood.HOLD + 1e-3f)
                } else disagreeSince = Float.NaN
                // Always honest about the adapter and the engine being off.
                if (r == null) assertEquals(Mood.NO_ADAPTER, m.mood)
                else if (r!!.rpm < EngineMood.RUNNING_RPM) assertEquals(Mood.OFF, m.mood)
            }
        }
        note("moods", "updates=$updates worstLag=${"%.2f".format(worstLag)}s fastestRunningFlip=${"%.2f".format(fastestFlip)}s looksSeen=${seen.size}/${Look.entries.size} missing=${Look.entries - seen}")
    }

    /** Rev for the Tiago (5,500 rpm): from 3,850 rpm, never without a highest RPM set. */
    @Test fun rev_threshold_tiago() {
        fun d(rpm: Float, max: Int) = EngineMood.decide(MoodReadings(rpm, 20f, 40f, 88f, 50f, maxRpm = max))
        assertEquals(Mood.REV, d(3850f, 5500))
        assertTrue(d(3849f, 5500) != Mood.REV)
        assertTrue(d(7000f, 0) != Mood.REV)
        assertTrue(d(7000f, -1) != Mood.REV)
        note("edges", "rev: 3849→${d(3849f, 5500)} 3850→${d(3850f, 5500)} 7000(no max)→${d(7000f, 0)}")
    }

    /** Adapter drops mid-drive and comes back: no fake start-up, straight to the mood the readings give. */
    @Test fun reconnect_midDrive_skipsStarting() {
        val m = EngineMood()
        var t = 0f
        fun feed(r: MoodReadings?, seconds: Float) = repeat((seconds / .2f).toInt()) { t += .2f; m.update(t, r) }
        val cruise = MoodReadings(2000f, 20f, 40f, 88f, 60f)
        feed(cruise, 5f)
        assertEquals(Mood.CRUISE, m.mood)
        feed(null, 3f)
        assertEquals(Mood.NO_ADAPTER, m.mood)
        t += .2f
        m.update(t, cruise)
        assertEquals("back at once, no start-up", Mood.CRUISE, m.mood)
        // A stall: Off at once, then a real start goes through the start-up.
        feed(cruise.copy(rpm = 0f), .4f)
        assertEquals(Mood.OFF, m.mood)
        t += .2f
        m.update(t, cruise.copy(rpm = 250f))
        assertEquals(Mood.STARTING, m.mood)
        assertTrue(m.look.cranking)
    }

    /** An app opened while the engine already runs shows the running mood, not a start-up. */
    @Test fun appOpened_engineAlreadyRunning() {
        val m = EngineMood()
        m.update(.2f, MoodReadings(820f, 0f, 22f, 88f, 0f))
        assertEquals(Mood.IDLE, m.mood)
    }

    /** Cranking that never catches (or an engine idling under 500 rpm) stays in the start-up face. */
    @Test fun lowIdle_staysCranking() {
        val m = EngineMood()
        var t = 0f
        m.update(t, MoodReadings(0f, 0f, 0f, 88f, 0f))
        repeat(100) { t += .2f; m.update(t, MoodReadings(450f, 0f, 20f, 88f, 0f)) }
        note("edges", "20 s at 450 rpm: mood=${m.mood} look=${m.look}")
        assertEquals(Mood.STARTING, m.mood)
    }

    // ---------------------------------------------------------------- motion

    /** Random drives through EngineMotion with dropouts, NaNs and uneven frames: nothing breaks. */
    @Test fun fuzz_motion_invariants() {
        var frames = 0
        var maxLit = 0
        var maxPuffs = 0
        for (seed in 1..30) {
            val rnd = Random(seed * 7919)
            val e = EngineMotion()
            val n = 2 + seed % 5
            var rpm = 800f
            var thr = 0f
            var load = 20f
            var cool = 40f
            var spd = 0f
            var reading: ObdSample? = sample(rpm)
            var age = 0f
            repeat(6_000) {
                val dt = when (rnd.nextInt(40)) { 0 -> 0f; 1 -> .25f; 2 -> -0.01f; else -> 1 / 60f }
                if (rnd.nextInt(180) == 0) {
                    rpm = listOf(0f, 250f, 800f, 1500f, 2600f, 4200f, 6200f)[rnd.nextInt(7)]
                    thr = rnd.nextFloat() * 100f
                    load = rnd.nextFloat() * 100f
                    spd = rnd.nextFloat() * 120f
                }
                cool = (cool + .02f).coerceAtMost(92f)
                age += dt.coerceAtLeast(0f)
                if (age >= .2f) {
                    age = 0f
                    reading = when (rnd.nextInt(100)) {
                        0 -> null
                        1 -> sample(Float.NaN, Float.NaN, Float.NaN, Float.NaN, Float.NaN)
                        else -> sample(rpm, thr, load, cool, spd)
                    }
                }
                e.step(dt, reading, n, mil = seed % 9 == 0, maxRpm = if (seed % 2 == 0) 5500 else 0)
                frames++
                assertTrue("theta ${e.theta}", e.theta.isFinite() && e.theta >= 0f && e.theta < 720f)
                assertTrue(e.rpm.isFinite() && e.throttle.isFinite() && e.load.isFinite())
                assertTrue(e.clock.isFinite())
                assertTrue(e.puffs.size <= 40)
                val lit = (0 until n).count { e.lit(it, n) }
                maxLit = maxOf(maxLit, lit)
                assertTrue("two cylinders burning at once", lit <= 1)
                if (!e.live || e.mood.look.cranking) assertEquals(0, lit)
                maxPuffs = maxOf(maxPuffs, e.puffs.size)
            }
        }
        note("motion", "frames=$frames maxLitAtOnce=$maxLit maxPuffs=$maxPuffs")
    }

    /** Readings no car sends (infinite, negative, huge): the engine keeps turning afterwards. */
    @Test fun extremeReadings_doNotFreezeTheEngine() {
        val results = ArrayList<String>()
        val cases = listOf(
            "rpm +Inf" to sample(Float.POSITIVE_INFINITY),
            "rpm -Inf" to sample(Float.NEGATIVE_INFINITY),
            "rpm -500" to sample(-500f),
            "rpm 1e9" to sample(1e9f),
            "throttle 1e9" to sample(900f, throttle = 1e9f),
            "throttle -1e9" to sample(900f, throttle = -1e9f),
            "load Inf" to sample(900f, load = Float.POSITIVE_INFINITY),
            "coolant Inf" to sample(900f, coolant = Float.POSITIVE_INFINITY),
            "coolant -40" to sample(900f, coolant = -40f),
            "speed -5" to sample(900f, speed = -5f),
        )
        for ((name, bad) in cases) {
            val e = EngineMotion()
            repeat(60) { e.step(1 / 60f, sample(900f), 3) }
            repeat(10) { e.step(1 / 60f, bad, 3) }
            repeat(240) { e.step(1 / 60f, sample(900f), 3) }
            val ok = e.theta.isFinite() && e.rpm.isFinite() && e.turnsPerSecond.isFinite()
            val before = e.theta
            repeat(30) { e.step(1 / 60f, sample(900f), 3) }
            val turning = e.theta.isFinite() && e.theta != before
            results += "$name: ok=$ok turning=$turning mood=${e.mood.mood} rpm=${e.rpm}"
            assertTrue("$name froze the engine", ok && turning)
            assertTrue("$name left a false mood: ${e.mood.mood}", e.mood.mood == Mood.IDLE)
        }
        // NaN frame time (the screen's clock never gives one; checked for hardening only).
        val e = EngineMotion()
        e.step(Float.NaN, sample(900f), 3)
        repeat(60) { e.step(1 / 60f, sample(900f), 3) }
        results += "dt NaN: clock=${e.clock} theta=${e.theta}"
        assertTrue(e.clock.isFinite() && e.theta.isFinite())
        results.forEach { note("extremes", it) }
    }

    /** Closed throttle is the lowest reading seen: one glitch under it shifts the pedal for the rest of the drive. */
    @Test fun throttleGlitch_doesNotShiftClosedPosition() {
        val e = EngineMotion()
        fun run(seconds: Float, s: ObdSample) = repeat((seconds * 60).toInt()) { e.step(1 / 60f, s, 3, false, 5500) }
        // Absolute throttle reads 15 % with the pedal up; coasting down a hill at 2,000 rpm,
        // a reading every 0.2 s like the adapter.
        repeat(20) { run(.2f, sample(2000f, 15f, 5f, speed = 50f)) }
        val before = "pedal=${"%.1f".format(e.throttle)}% mood=${e.mood.mood}"
        run(.2f, sample(2000f, 0f, 5f, speed = 50f)) // one bad reading
        repeat(20) { run(.2f, sample(2000f, 15f, 5f, speed = 50f)) }
        note("edges", "throttle glitch: before $before; after one 0% reading pedal=${"%.1f".format(e.throttle)}% mood=${e.mood.mood}")
        assertEquals(0f, e.throttle, 0.5f)
        assertEquals(Mood.COAST, e.mood.mood)
        // A lower closed position that holds (three readings and more) is taken.
        repeat(5) { run(.2f, sample(2000f, 10f, 5f, speed = 50f)) }
        repeat(5) { run(.2f, sample(2000f, 15f, 5f, speed = 50f)) }
        assertEquals(100f * 5f / 90f, e.throttle, 0.5f)
    }

    /** One puff per exhaust stroke: count them against the engine's real rate (divided by 20). */
    @Test fun puffRate_matchesTheEngine() {
        for ((fps, rpm, n) in listOf(Triple(60, 800, 3), Triple(60, 3000, 3), Triple(60, 6000, 6), Triple(30, 5500, 3), Triple(10, 6000, 6), Triple(10, 3000, 3))) {
            val e = EngineMotion()
            val dt = 1f / fps
            repeat(fps * 2) { e.step(dt, sample(rpm.toFloat(), 20f, 40f), n) }
            var spawned = 0
            val known = HashSet<EngineMotion.Puff>(e.puffs)
            val seconds = 20
            repeat(fps * seconds) {
                e.step(dt, sample(rpm.toFloat(), 20f, 40f), n)
                for (p in e.puffs) if (known.add(p)) spawned++
                known.retainAll(e.puffs.toSet())
            }
            val expected = n * (rpm / 60f / EngineMotion.SLOWER) / 2f * seconds
            note("puffs", "fps=$fps rpm=$rpm cyl=$n spawned=$spawned expected=${"%.0f".format(expected)} ratio=${"%.2f".format(spawned / expected)} onScreenMax=${e.puffs.size}")
            assertEquals("puffs at $rpm rpm, $fps fps", expected, spawned.toFloat(), expected * .03f + 1f)
        }
    }

    // ---------------------------------------------------------------- drawing

    private fun engineIn(look: String, cylinders: Int): EngineMotion {
        val e = EngineMotion()
        fun run(seconds: Float, s: ObdSample?, mil: Boolean = false) = repeat((seconds * 60).toInt()) { e.step(1 / 60f, s, cylinders, mil, 5500) }
        // New readings every 0.2 s, timed like the adapter's replies (for the moods that need the speed's rate or time).
        var ms = 0L
        fun feed(seconds: Float, rpm: Float, throttle: Float = 0f, load: Float = 20f, speed: Float = 0f, coolant: Float = 88f, step: Float = 0f) {
            var v = speed
            repeat((seconds * 5).toInt()) {
                val s = ObdSample(ms, ms * 1_000_000L, speed = v, rpm = rpm, coolant = coolant, load = load, throttle = throttle)
                repeat(if (seconds > 10f) 2 else 12) { e.step(if (seconds > 10f) .1f else 1 / 60f, s, cylinders, false, 5500) }
                ms += 200
                v += step
            }
        }
        when (look) {
            "NO_ADAPTER" -> run(.5f, null)
            "OFF" -> run(1f, sample(0f))
            "CRANK_START" -> { run(.5f, sample(0f)); run(.3f, sample(250f)) }
            "CRANKING" -> { run(.5f, sample(0f)); run(1f, sample(250f)) }
            "CAUGHT" -> { run(.5f, sample(0f)); run(1f, sample(250f)); run(.3f, sample(900f)) }
            "SETTLING" -> { run(.5f, sample(0f)); run(1f, sample(250f)); run(1.3f, sample(900f)) }
            "CHECK" -> run(3f, sample(800f), mil = true)
            "HOT" -> run(3f, sample(900f, coolant = 110f))
            "COLD" -> run(3f, sample(1100f, coolant = 30f, load = 30f))
            "REV" -> { run(.1f, sample(4200f)); run(3f, sample(4200f, 50f, 70f, speed = 80f)) }
            "COAST" -> run(3f, sample(1800f, 0f, 0f, speed = 60f))
            "CRUISE" -> { run(.1f, sample(2000f)); run(3f, sample(2000f, 20f, 40f, speed = 60f)) }
            "IDLE" -> run(3f, sample(800f))
            "WHOA" -> { feed(3f, 2000f, 15f, 30f, speed = 60f); feed(1.2f, 1800f, 0f, 10f, speed = 57f, step = -3f) }
            "ACCEL" -> { feed(3f, 2000f, 15f, 30f, speed = 20f); feed(2.4f, 2600f, 40f, 70f, speed = 21f, step = 1f) }
            "STRUGGLE" -> { feed(3f, 2000f, 15f, 30f, speed = 40f); feed(3f, 2600f, 70f, 85f, speed = 40f) }
            "LUG" -> { feed(3f, 2000f, 15f, 30f, speed = 30f); feed(3f, 1300f, 35f, 80f, speed = 30f) }
            "CALM" -> feed(17f, 2000f, 15f, 40f, speed = 60f)
            "BORED" -> feed(62f, 800f)
        }
        return e
    }

    /** Every face, every cylinder count, day and night, at ordinary and extreme sizes: drawn inside its area. */
    @Test fun everyLook_everySize_drawsInside() {
        File(out, "drawing.txt").delete()
        val art = EngineArt()
        // The car map box's engine at several densities, plus extreme shapes.
        val areas = listOf(RectF(10f, 10f, 74f, 55f), RectF(10f, 10f, 136f, 98f), RectF(10f, 10f, 260f, 190f), RectF(10f, 10f, 600f, 60f), RectF(10f, 10f, 40f, 300f))
        var drawn = 0
        val problems = ArrayList<String>()
        for (area in areas) for (look in Look.entries) for (cylinders in listOf(0, 2, 3, 4, 5, 6, 12)) for (dark in listOf(true, false)) {
            val e = engineIn(look.name, cylinders)
            if (look != Look.NO_ADAPTER && look != Look.OFF) assertEquals("$look set-up", look, e.mood.look)
            val record = ArrayList<Drawn>()
            art.record = record
            val w = (area.right + 10f).toInt(); val h = (area.bottom + 10f).toInt()
            val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            art.draw(Canvas(bitmap), area, cylinders, e, dark)
            drawn++
            for (y in 0 until h step 2) for (x in 0 until w step 2) {
                if (!area.contains(x.toFloat(), y.toFloat()) && bitmap.getPixel(x, y) != 0) { problems += "$area $look: drew outside at $x,$y"; break }
            }
            val engine = record.firstOrNull { it.what == "engine" }?.rect
            if (engine == null || !RectF(area).apply { inset(-1f, -1f) }.contains(engine)) problems += "$area $look cyl=$cylinders: engine $engine outside"
        }
        art.record = null
        note("drawing", "frames=$drawn problems=${problems.size}")
        problems.distinct().forEach { note("drawing", it) }
        assertEquals(emptyList<String>(), problems.distinct())
    }

    /** One picture of every face for the report, night and day. */
    @Test fun contactSheet() {
        val art = EngineArt()
        val cw = 360
        val ch = 260
        val cols = 4
        for (dark in listOf(true, false)) {
            val looks = Look.entries
            val rows = (looks.size + cols - 1) / cols
            val sheet = Bitmap.createBitmap(cw * cols, (ch + 24) * rows, Bitmap.Config.ARGB_8888)
            val sc = Canvas(sheet)
            sc.drawColor(if (dark) Color.rgb(27, 32, 39) else Color.WHITE)
            val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 15f; color = if (dark) Color.WHITE else Color.BLACK }
            for ((i, look) in looks.withIndex()) {
                val x = (i % cols) * cw.toFloat()
                val y = (i / cols) * (ch + 24f)
                art.draw(sc, RectF(x + 10f, y + 24f, x + cw - 10f, y + 24f + ch - 10f), 3, engineIn(look.name, 3), dark)
                sc.drawText(look.name, x + 8f, y + 16f, label)
            }
            File(out, "faces-${if (dark) "night" else "day"}.png").outputStream().use { sheet.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    // ---------------------------------------------------------------- OBD guard

    /** Every mode byte with every length: only live data, stored codes and the VIN pass. */
    @Test fun obdGuard_onlyReads() {
        val allowedModes = HashSet<String>()
        for (mode in 0..0xFF) for (pids in 0..7) {
            val cmd = "%02X".format(mode) + (0 until pids).joinToString("") { "%02X".format((mode * 31 + it * 17) and 0xFF) }
            if (Elm.isAllowed(cmd)) allowedModes += "%02X".format(mode)
        }
        assertEquals(setOf("01", "03"), allowedModes)
        for (pid in 0..0xFF) assertEquals(pid == 2, Elm.isAllowed("09%02X".format(pid)))
        assertFalse(Elm.isAllowed("0300"))
        // AT commands: list every two- and three-letter one that passes.
        val letters = ('A'..'Z') + ('0'..'9') + '@'
        val at = ArrayList<String>()
        for (a in letters) { if (Elm.isAllowed("AT$a")) at += "AT$a"; for (b in letters) { if (Elm.isAllowed("AT$a$b")) at += "AT$a$b"; for (c in letters) if (Elm.isAllowed("AT$a$b$c")) at += "AT$a$b$c" } }
        note("obd", "allowed AT (1–3 chars): ${at.sorted()}")
        for (bad in listOf("ATPP", "ATPP0CSV00", "ATPP0CON", "ATSH7E0", "ATMA", "ATBRD23", "ATWM8110", "ATCRA7E8", "ATSI", "ATFI", "ATBD", "ATAR", "ATCAF0", "ATKW0")) assertFalse(bad, Elm.isAllowed(bad))
        // Tricks: hidden line breaks, tabs, other spaces, lower case, wide digits.
        for (bad in listOf("0100\r04", "0100\n04", "01\t0C", "04 ", "0 4", "０４", "010C\u0000", "AT Z\r04", ";04", "0104;04")) assertFalse(bad.replace("\r", "\\r"), Elm.isAllowed(bad))
        for (ok in listOf("atz", "at sp 0", "01 0c", "010c0d")) assertTrue(ok, Elm.isAllowed(ok))
    }
}
