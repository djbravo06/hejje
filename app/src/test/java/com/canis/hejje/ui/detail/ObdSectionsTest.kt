package com.canis.hejje.ui.detail

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.canis.hejje.domain.Formatter
import com.canis.hejje.obd.ObdStats
import com.canis.hejje.ui.theme.HejjeTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The trip page's engine section: figures and time by RPM band (no fuel graph). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-420dpi")
class ObdSectionsTest {
    @get:Rule val rule = createComposeRule()

    private fun stats(fuel: Float?, series: FloatArray) = ObdStats(
        fuel = fuel, fuelUnit = "L", economy = 10.5f, idleMs = 480_000, idleFuel = .1f, rpmAvg = 1407f, rpmMax = 3127f,
        warmUpMs = 300_000, coolantMax = 89f, voltStart = 14.3f, voltEnd = 14.2f, share = .9f, mil = false, codes = emptyList(),
        rpmSeries = FloatArray(series.size) { 1500f }, stepMs = 5_000, fuelSeries = series,
    )

    private fun show(s: ObdStats) = rule.setContent { HejjeTheme { Column(Modifier.verticalScroll(rememberScrollState())) { ObdSections(s, Formatter()) } } }

    @Test fun noFuelGraph_averageAndTopRpmStay() {
        show(stats(.8f, FloatArray(40) { 1.5f + it % 7 * .4f }))
        rule.onNodeWithText("Fuel use over time · est.").assertDoesNotExist()
        rule.onNodeWithText("1,407 / 3,127").assertExists()
    }

    @Test fun timeByRpm_showsEachBand() {
        show(stats(.8f, FloatArray(40) { 2f }).copy(rpmBandsMs = longArrayOf(60_000, 600_000, 240_000, 30_000, 0)))
        rule.onNodeWithText("Time by RPM").assertExists()
        rule.onNodeWithText("1,000–2,000 rpm").assertExists()
        rule.onNodeWithText("10 min").assertExists()
    }

    @Test fun noRpmReadings_noRpmBands() {
        show(stats(null, FloatArray(40) { Float.NaN }))
        rule.onNodeWithText("Time by RPM").assertDoesNotExist()
    }
}
