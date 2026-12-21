package com.canis.hejje.auto

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import androidx.test.core.app.ApplicationProvider
import com.canis.hejje.HejjeApp
import com.canis.hejje.domain.DriveSim
import com.canis.hejje.obd.ObdSample
import com.canis.hejje.recording.LiveTrace
import com.canis.hejje.ui.trips.headingLabel
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Every face of the car screen's engine, on the car screen itself, for design review: one image per
 * look under build/screens/engine-gallery (night and day). The readings are typical for each mood;
 * the look is then set directly, part way into its motion, so every face shows even where the real
 * rules need time or a changing speed to choose it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class EngineGalleryTest {
    private val app: HejjeApp get() = ApplicationProvider.getApplicationContext()

    /** Readings typical of each look: rpm, throttle %, load %, coolant °C, speed km/h. */
    private val typical = mapOf(
        Look.NO_ADAPTER to floatArrayOf(0f, 0f, 0f, 88f, 0f),
        Look.OFF to floatArrayOf(0f, 0f, 0f, 88f, 0f),
        Look.CRANK_START to floatArrayOf(150f, 0f, 10f, 40f, 0f),
        Look.CRANKING to floatArrayOf(250f, 0f, 15f, 40f, 0f),
        Look.CAUGHT to floatArrayOf(1300f, 0f, 25f, 40f, 0f),
        Look.SETTLING to floatArrayOf(1000f, 0f, 22f, 45f, 0f),
        Look.IDLE to floatArrayOf(800f, 0f, 20f, 88f, 0f),
        Look.BORED to floatArrayOf(750f, 0f, 18f, 88f, 0f),
        Look.CRUISE to floatArrayOf(2000f, 20f, 40f, 88f, 60f),
        Look.CALM to floatArrayOf(1800f, 15f, 30f, 88f, 70f),
        Look.COAST to floatArrayOf(1800f, 0f, 0f, 88f, 60f),
        Look.ACCEL to floatArrayOf(3200f, 70f, 80f, 90f, 50f),
        Look.STRUGGLE to floatArrayOf(2600f, 85f, 90f, 92f, 30f),
        Look.LUG to floatArrayOf(1200f, 40f, 85f, 90f, 40f),
        Look.REV to floatArrayOf(4300f, 50f, 70f, 90f, 80f),
        Look.WHOA to floatArrayOf(1500f, 0f, 10f, 88f, 40f),
        Look.COLD to floatArrayOf(1100f, 0f, 30f, 30f, 0f),
        Look.HOT to floatArrayOf(900f, 0f, 30f, 108f, 0f),
        Look.CHECK to floatArrayOf(800f, 0f, 20f, 88f, 0f),
    )

    private fun engine(look: Look): EngineMotion {
        val r = typical.getValue(look)
        val e = EngineMotion()
        val live = look != Look.NO_ADAPTER
        repeat(90) { i ->
            val s = if (live) ObdSample(i * 16L, 0, speed = r[4], rpm = r[0], coolant = r[3], load = r[2], throttle = r[1]) else null
            e.step(1 / 60f, s, 4, look == Look.CHECK, 5500)
        }
        // The face itself, part way into its motion.
        val mood = EngineMood::class.java
        mood.getDeclaredField("look").apply { isAccessible = true }.set(e.mood, look)
        mood.getDeclaredField("lookSince").apply { isAccessible = true }.setFloat(e.mood, e.clock - .35f)
        return e
    }

    @Test fun everyLook_inTheCarMapBox() {
        val art = EngineArt()
        val dir = File("build/screens/engine-gallery").apply { mkdirs() }
        val area = RectF(20f, 20f, 400f, 286f)
        for (dark in listOf(true, false)) for (look in Look.entries) {
            val bitmap = Bitmap.createBitmap(420, 306, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap).apply { drawColor(if (dark) 0xFF1B2027.toInt() else 0xFFFFFFFF.toInt()) }
            art.draw(canvas, area, 4, engine(look), dark)
            File(dir, "${look.name.lowercase()}${if (dark) "" else "-day"}.png").outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        }
    }
}
