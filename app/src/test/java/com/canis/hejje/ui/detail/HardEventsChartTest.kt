package com.canis.hejje.ui.detail

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.canis.hejje.domain.DriveSim
import com.canis.hejje.domain.Formatter
import com.canis.hejje.domain.HardEvent
import com.canis.hejje.domain.HardEvents
import com.canis.hejje.ui.theme.HejjeTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** The trip page's graph of hard accelerations and brakings: tap a point for its details. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-420dpi")
class HardEventsChartTest {
    @get:Rule val rule = createComposeRule()

    @Test fun eventsFromTheDrive_carryHowHardAndTheSpeed() {
        val sim = DriveSim().drive(120, 20f).drive(6, 0f, accel = 5f).drive(60, 10f)
        val events = HardEvents.of(listOf(sim.segment()))
        val brake = events.single { it.brake }
        assertTrue("g ${brake.g}", brake.g in .3f..1f)
        assertTrue("speed ${brake.speed}", brake.speed > 0f)
    }

    @Test fun tapAPoint_showsItsDetails() {
        val t0 = 1_700_000_000_000L
        val events = listOf(
            HardEvent(false, t0 + 60_000, .31f, 12.97, 77.59, 8f),
            HardEvent(true, t0 + 300_000, .52f, 12.98, 77.60, 16.7f),
            HardEvent(true, t0 + 540_000, .38f, 12.99, 77.61, 12f),
        )
        var shown: HardEvent? = null
        rule.setContent {
            HejjeTheme {
                Surface {
                    var picked by remember { mutableStateOf<HardEvent?>(null) }
                    Box(Modifier.width(411.dp).padding(16.dp)) {
                        HardEventsChart(events, t0, t0 + 600_000, picked, { picked = it; shown = it }, Formatter(), "Acceleration  1", "Braking  2 · up to 0.52 g")
                    }
                }
            }
        }
        rule.onNodeWithText("Braking  2 · up to 0.52 g").assertExists()
        // The middle event sits half-way along the time axis.
        rule.onNodeWithContentDescription("1 / 2").performTouchInput { click(androidx.compose.ui.geometry.Offset(width * .5f, height * .9f)) }
        rule.waitForIdle()
        assertEquals(events[1], shown)
        rule.onNodeWithText("Hard braking · 0.52 g", substring = true).assertExists()
        val dir = File("build/screens").apply { mkdirs() }
        File(dir, "hard-events.png").outputStream().use { rule.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
