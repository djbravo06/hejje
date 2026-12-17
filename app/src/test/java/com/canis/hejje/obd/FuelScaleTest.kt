package com.canis.hejje.obd

import com.canis.hejje.domain.Profile
import com.canis.hejje.domain.Route
import com.canis.hejje.domain.Segment
import com.canis.hejje.domain.SegmentData
import com.canis.hejje.ui.map.MapRoute
import com.canis.hejje.ui.theme.DarkPalette
import com.canis.hejje.ui.theme.LightPalette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The fuel colours' ends learned from the car's own driving, and their use on the map. */
class FuelScaleTest {
    private val step = 5_000

    /**
     * 12 km in 120 windows of 100 m, at [economy] km per [unit] throughout; [covered] ms of OBD
     * readings in each window.
     */
    private fun drive(economy: Float, unit: String = "L", covered: Int = step): Segment {
        val n = 120
        val p = Profile(step, FloatArray(n) { 100f }, IntArray(n) { step }, FloatArray(n), FloatArray(n) { Float.NaN }, FloatArray(n))
        val track = ObdTrack(
            covered = IntArray(n) { covered }, rpm = FloatArray(n) { 2000f }, rpmMax = FloatArray(n) { 2000f },
            rpmMoving = FloatArray(n) { 2000f }, movingMs = IntArray(n) { step }, idleMs = IntArray(n),
            fuel = FloatArray(n) { 100f / economy }, idleFuel = FloatArray(n), coolant = FloatArray(n) { 90f },
            volts = FloatArray(n) { 14f }, speed = FloatArray(n) { 72f }, fuelUnit = unit, hasFuel = true,
        )
        return Segment(0, n * step.toLong(), SegmentData(Route.EMPTY, p, obd = track))
    }

    @Test fun tooLittleDriving_noLearnedScale() {
        // 24 km with fuel figures: under the 30 km needed.
        assertNull(FuelScale.learn(listOf(drive(15.3f), drive(15.3f)), "L"))
        assertNull(FuelScale.learn(emptyList(), "L"))
    }

    @Test fun greenAndRed_atTheBestAndWorstTenthOfTheDriving_byDistance() {
        // 120 km: a fifth at 8.5 km/L, three fifths at 15.3, a fifth at 21.6.
        val trips = List(2) { drive(8.5f) } + List(6) { drive(15.3f) } + List(2) { drive(21.6f) }
        val s = FuelScale.learn(trips, "L")!!
        assertTrue(s.learned)
        // The worst tenth is at 8.5 (rounded down), the best at 21.6 (rounded up).
        assertEquals(8f, s.thirsty)
        assertEquals(22f, s.frugal)
    }

    @Test fun oneSteadyHabit_stillSpreadsTheEnds() {
        // Always 15.3 km/L: the ends are kept 4 km/L apart around it, so tiny changes don't look red.
        val s = FuelScale.learn(List(3) { drive(15.3f) }, "L")!!
        assertEquals(13f, s.thirsty)
        assertEquals(17f, s.frugal)
    }

    @Test fun otherFuels_andWindowsTheAdapterMostlyMissed_areLeftOut() {
        // 36 km on CNG: nothing for a petrol (litre) scale.
        assertNull(FuelScale.learn(List(3) { drive(20f, unit = "kg") }, "L"))
        assertEquals(18f, FuelScale.learn(List(3) { drive(20f, unit = "kg") }, "kg")!!.thirsty)
        // Readings for only half of each window: too little to trust, so too little driving.
        assertNull(FuelScale.learn(List(3) { drive(15.3f, covered = step / 2) }, "L"))
    }

    @Test fun valuesSetByHand_25And7UnlessChanged_andOnlyWhenTheyMakeAScale() {
        assertEquals(FuelScale(25f, 7f), FuelScale.FIXED)
        assertEquals(FuelScale(30f, 10f), FuelScale.of(30, 10))
        assertFalse(FuelScale.of(30, 10).learned)
        // Green must be at least 2 above red, and both within 3 to 80 (bikes go far on a litre).
        assertEquals(FuelScale(12f, 10f), FuelScale.of(12, 10))
        assertEquals(FuelScale.FIXED, FuelScale.of(11, 10))
        assertEquals(FuelScale.FIXED, FuelScale.of(10, 20))
        assertEquals(FuelScale(55f, 25f), FuelScale.of(55, 25))
        assertEquals(FuelScale.FIXED, FuelScale.of(81, 7))
        assertEquals(FuelScale.FIXED, FuelScale.of(25, 2))
    }

    @Test fun learnedScale_colours_itsOwnEnds_greenAndRed() {
        val learned = FuelScale(22f, 8f, learned = true)
        for (p in listOf(LightPalette, DarkPalette)) {
            assertEquals(p.fuelRamp.first(), p.fuelColor(22f, learned))
            assertEquals(p.fuelRamp.last(), p.fuelColor(8f, learned))
            // 22 km/L is green on the learned scale, but not on the fixed one (green at 25).
            assertFalse(p.fuelColor(22f) == p.fuelRamp.first())
        }
        // Map points take their route's scale.
        val route = Route(doubleArrayOf(12.9, 12.91), doubleArrayOf(77.6, 77.6), intArrayOf(0, 5), FloatArray(2) { 10f })
        val r = MapRoute.of(route, FloatArray(12) { 8f }, step, learned)
        assertEquals(LightPalette.fuelRamp.last(), r.color(LightPalette, 0, bySpeed = false, byFuel = true))
        assertFalse(MapRoute.of(route, FloatArray(12) { 8f }, step).color(LightPalette, 0, false, true) == LightPalette.fuelRamp.last())
    }
}
