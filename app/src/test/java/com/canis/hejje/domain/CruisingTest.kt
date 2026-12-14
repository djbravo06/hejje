package com.canis.hejje.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CruisingTest {
    private fun steps(vararg minutesAt: Pair<Int, Int>) = LongArray(80).also { a ->
        for ((kmh, min) in minutesAt) a[kmh / StatsCalculator.CRUISE_STEP_KMH] += min * 60_000L
    }

    @Test fun theSpeedHeldLongestWins() {
        // 20 min around 60 km/h beats a short burst at 100 and a longer spread of slower speeds.
        val v = StatsCalculator.cruising(steps(60 to 20, 100 to 3, 30 to 12, 35 to 6))
        assertEquals(62.5f, v * 3.6f, 0.01f)
    }

    @Test fun tooLittleDrivingHasNoCruisingSpeed() {
        assertTrue(StatsCalculator.cruising(steps(60 to 1)).isNaN())
    }
}
