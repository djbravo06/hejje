package com.canis.hejje.obd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ObdTripTotalsTest {
    private fun sample(t: Long, rpm: Float, speed: Float = 0f) =
        ObdSample(t, 0, speed = speed, rpm = rpm, coolant = 88f, load = 20f, throttle = 0f)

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
}
