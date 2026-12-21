package com.canis.hejje.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Start by motion, the "Not set" vehicle and the honest unrecorded start. */
class MotionStartTest {
    private val t0 = 1_700_000_000_000L
    private val car = Vehicle(1, "Swift", VehicleKind.CAR, listOf(BtDevice("AA:01", "Swift")))
    private val bike = Vehicle(2, "Pulsar", VehicleKind.MOTORBIKE, listOf(BtDevice("HH:01", "Helmet")))
    private val scooter = Vehicle(3, "Activa", VehicleKind.SCOOTER, listOf(BtDevice("HH:01", "Helmet")))

    // ---- MotionCheck: kept only when GPS shows real travel ----

    private fun drive(check: MotionCheck, from: Long, seconds: Int, kmh: Float, stepS: Int = 2) {
        for (i in 0..seconds step stepS) check.onFix(from + i * 1000L, kmh / 3.6f)
    }

    @Test fun motion_confirmedAfterAMinuteAtSpeed() {
        val c = MotionCheck(MotionCheck.fastKmh(VehicleKind.CAR), t0)
        drive(c, t0, 58, 30f)
        assertEquals(MotionCheck.Result.PENDING, c.check(t0 + 58_000))
        drive(c, t0 + 60_000, 4, 30f)
        assertEquals(MotionCheck.Result.CONFIRMED, c.check(t0 + 64_000))
        // Once confirmed it stays so, whatever comes after.
        c.onFix(t0 + 400_000, 0f)
        assertEquals(MotionCheck.Result.CONFIRMED, c.check(t0 + 10 * 60_000))
    }

    @Test fun motion_walkingOrABusStopIsDiscarded() {
        val c = MotionCheck(MotionCheck.fastKmh(VehicleKind.CAR), t0)
        drive(c, t0, 290, 5f) // walking pace for five minutes
        assertEquals(MotionCheck.Result.PENDING, c.check(t0 + 290_000))
        assertEquals(MotionCheck.Result.FAILED, c.check(t0 + MotionCheck.WINDOW_MS))
    }

    @Test fun motion_shortBurstsAndGapsDontAddUp() {
        val c = MotionCheck(15f, t0)
        // Bursts of 18 s at speed with slow spells between: 54 s in all, under the minute needed.
        for (b in 0 until 3) {
            val s = t0 + b * 60_000L
            drive(c, s, 18, 40f)
            c.onFix(s + 30_000, 2f)
        }
        assertEquals(MotionCheck.Result.PENDING, c.check(t0 + 3 * 60_000))
        // A lost fix for 30 s (tunnel) is not counted as fast time either.
        val d = MotionCheck(15f, t0)
        d.onFix(t0, 20f)
        d.onFix(t0 + 30_000, 20f)
        assertEquals(0L, d.state.fastMs)
        // Unknown speed changes nothing.
        d.onFix(t0 + 31_000, Float.NaN)
        assertEquals(t0 + 30_000, d.state.lastFastT)
    }

    @Test fun motion_bicycleThresholdIsLower() {
        assertEquals(8f, MotionCheck.fastKmh(VehicleKind.BICYCLE))
        assertEquals(15f, MotionCheck.fastKmh(VehicleKind.MOTORBIKE))
        assertEquals(15f, MotionCheck.fastKmh(null))
        val c = MotionCheck(MotionCheck.fastKmh(VehicleKind.BICYCLE), t0)
        drive(c, t0, 62, 12f)
        assertEquals(MotionCheck.Result.CONFIRMED, c.check(t0 + 62_000))
    }

    // ---- State machine ----

    @Test fun motionStart_startsOnceAndNotDuringADrive() {
        val m = RecordingStateMachine()
        assertEquals(listOf<RecordingStateMachine.Effect>(RecordingStateMachine.Effect.Start(t0, manual = false)), m.onMotionStart(t0))
        assertTrue(m.state.recording)
        assertFalse(m.state.manual)
        assertEquals(emptyList<RecordingStateMachine.Effect>(), m.onMotionStart(t0 + 60_000))
        assertEquals(t0, m.state.startedAt)
    }

    // ---- Not set vehicle ----

    @Test fun unsetVehicle_isItsOwnThing() {
        val garage = listOf(car, bike)
        assertTrue(Garage.of(garage, Vehicle.UNSET_ID).unset)
        assertFalse(Garage.of(garage, 1).unset)
        // A trip from before vehicles (null) is still the first vehicle, not "Not set".
        assertEquals(car.id, Garage.of(garage, null).id)
        assertFalse(Vehicle.UNSET.obd)
    }

    @Test fun connectedDevice_picksTheVehicleOnlyWhenItIsClear() {
        val garage = listOf(car, bike, scooter)
        assertEquals(car.id, Garage.forConnected(garage, setOf("AA:01"))?.id)
        // The helmet is shared by the motorbike and the scooter: not clear, so not set.
        assertNull(Garage.forConnected(garage, setOf("HH:01")))
        // Two vehicles connected at once: not clear either.
        assertNull(Garage.forConnected(listOf(car, bike), setOf("AA:01", "HH:01")))
        assertNull(Garage.forConnected(garage, emptySet()))
    }

    // ---- Honest unrecorded start ----

    private fun north(m: Double) = 12.9 + m / 111_320.0

    @Test fun startGap_fromTheParkingSpot() {
        val gap = StartGap.probable(north(600.0), 77.6, 12.9 to 77.6, emptyList())
        assertNotNull(gap)
        assertEquals(StartGap.PARKED, gap!!.from)
        assertEquals(600.0 * StartGap.ROAD_FACTOR, gap.estimatedM(north(600.0), 77.6)!!, 5.0)
    }

    @Test fun startGap_nearestOfParkedAndHome() {
        val home = NamedPlace(1, "Home", north(500.0), 77.6, 100.0, icon = "home")
        val gap = StartGap.probable(north(700.0), 77.6, 12.9 to 77.6, listOf(home))
        assertEquals(StartGap.HOME, gap!!.from)
    }

    @Test fun startGap_tooCloseIsNothing_tooFarIsUnknown() {
        // Recording began within 100 m of the parking spot: nothing worth mentioning was missed.
        assertNull(StartGap.probable(north(60.0), 77.6, 12.9 to 77.6, emptyList()))
        // 5 km away from anything known: the start isn't known, and no distance is guessed.
        val far = StartGap.probable(north(5_000.0), 77.6, 12.9 to 77.6, emptyList())
        assertNotNull(far)
        assertFalse(far!!.known)
        assertNull(far.estimatedM(north(5_000.0), 77.6))
        // Nothing known at all.
        assertEquals(StartGap.UNKNOWN, StartGap.probable(north(5_000.0), 77.6, null, emptyList())!!.from)
    }
}
