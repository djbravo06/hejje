package com.canis.hejje.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.atan
import kotlin.math.abs

class VehiclesTest {
    private val car = Vehicle(1, "Swift", VehicleKind.CAR, listOf(BtDevice("AA:01", "Swift")))
    private val bike = Vehicle(2, "Pulsar", VehicleKind.MOTORBIKE, listOf(BtDevice("HH:01", "Helmet")))
    private val scooter = Vehicle(3, "Activa", VehicleKind.SCOOTER, listOf(BtDevice("hh:01", "Helmet")))
    private val cycle = Vehicle(4, "", VehicleKind.BICYCLE)

    // ---- Garage ----

    @Test fun oldSettingsBecomeOneCar() {
        val list = Garage.legacy("AA:01", "Swift", autoRecord = false, sensitivity = 2)
        assertEquals(1, list.size)
        val v = list.single()
        assertEquals(Vehicle.FIRST_ID, v.id)
        assertEquals(VehicleKind.CAR, v.kind)
        assertTrue(v.hasDevice("aa:01"))
        assertEquals(2, v.sensitivity)
        assertTrue(Garage.legacy(null, null, true, 1).single().devices.isEmpty())
    }

    @Test fun garageSurvivesSavingAndBadText() {
        val list = listOf(car, bike, scooter, cycle)
        assertEquals(list, Garage.decode(Garage.encode(list)))
        assertNull(Garage.decode(null))
        assertNull(Garage.decode("not json"))
        assertNull(Garage.decode("[]"))
    }

    @Test fun deviceFindsItsVehicle_sharedOneGoesToTheLastUsed() {
        val list = listOf(car, bike, scooter)
        assertEquals(1L, Garage.forDevice(list, "aa:01", lastUsed = 2)?.id)
        // A helmet on two bikes: whichever was ridden last.
        assertEquals(3L, Garage.forDevice(list, "HH:01", lastUsed = 3)?.id)
        assertEquals(2L, Garage.forDevice(list, "HH:01", lastUsed = 2)?.id)
        assertNull(Garage.forDevice(list, "ZZ:99", lastUsed = 1))
        // Archived vehicles never start a drive.
        assertEquals(2L, Garage.forDevice(listOf(car, bike, scooter.copy(archived = true)), "HH:01", lastUsed = 3)?.id)
    }

    @Test fun unknownOrDeletedVehicleFallsBackToTheFirst() {
        val list = listOf(car, bike)
        assertEquals(1L, Garage.of(list, 99).id)
        assertEquals(1L, Garage.of(list, null).id)
        assertEquals(2L, Garage.of(list, 2).id)
        assertEquals(5L, Garage.nextId(listOf(car, bike, cycle)))
        assertEquals(listOf("AA:01", "HH:01"), Garage.addresses(listOf(car, bike, scooter)))
    }

    @Test fun twoWheelersAreLessTouchy_bicyclesNeverReportAcceleration() {
        assertTrue(bike.brakeThreshold > car.brakeThreshold)
        assertTrue(cycle.brakeThreshold < car.brakeThreshold)
        assertFalse(cycle.reportsAcceleration)
        assertTrue(car.usesObd)
        assertTrue(bike.usesObd)
        assertFalse(cycle.usesObd)
        assertFalse(car.copy(obd = false).usesObd)
    }

    // ---- Standing still ----

    private val min = 60_000L
    private val t0 = DriveSim.T0

    @Test fun endsAtTheMomentItStopped_afterFifteenStillMinutes() {
        val w = StillWatch(movingKmh = 10f, stillMs = 15 * min, startedAt = t0)
        var t = t0
        repeat(600) { t += 1000; w.onFix(t, 15f) } // 10 min riding
        val stoppedAt = t + 1000
        repeat(20 * 60) { t += 1000; w.onFix(t, 0f) }
        // Warned once, 3 minutes before.
        assertEquals(StillWatch.Action.Warn, w.check(stoppedAt + 12 * min))
        assertEquals(StillWatch.Action.None, w.check(stoppedAt + 12 * min + 1000))
        assertEquals(StillWatch.Action.None, w.check(stoppedAt + 15 * min - 1))
        assertEquals(StillWatch.Action.End(stoppedAt, neverMoved = false), w.check(stoppedAt + 15 * min))
    }

    @Test fun walkingPaceAndGlitchesAreNotMoving() {
        val w = StillWatch(movingKmh = 10f, stillMs = 15 * min, startedAt = t0)
        var t = t0
        repeat(300) { t += 1000; w.onFix(t, 1.4f) } // pushing the bike, ~5 km/h
        repeat(2) { t += 1000; w.onFix(t, 20f) } // two wild fixes while parked
        repeat(30) { t += 1000; w.onFix(t, 0f) }
        assertEquals(StillWatch.Action.End(t0, neverMoved = true), w.check(t0 + 15 * min))
    }

    @Test fun keepRecordingHoldsForHalfAnHour_neverMeansNever() {
        val w = StillWatch(10f, 15 * min, startedAt = t0)
        w.hold(t0 + 14 * min)
        assertEquals(StillWatch.Action.None, w.check(t0 + 20 * min))
        assertEquals(StillWatch.Action.Warn, w.check(t0 + 14 * min + StillWatch.HOLD_MS - 2 * min))
        assertTrue(w.check(t0 + 14 * min + StillWatch.HOLD_MS) is StillWatch.Action.End)

        val never = StillWatch(10f, 0, startedAt = t0)
        assertEquals(StillWatch.Action.None, never.check(t0 + 10 * 60 * min))
    }

    @Test fun movingAgainResetsTheClock() {
        val w = StillWatch(7f, 10 * min, startedAt = t0)
        var t = t0
        repeat(9 * 60) { t += 1000; w.onFix(t, 0f) }
        repeat(5) { t += 1000; w.onFix(t, 4f) } // cycling at 14 km/h
        assertEquals(StillWatch.Action.None, w.check(t + 5 * min))
    }

    // ---- Lean angle ----

    @Test fun leanFromSpeedAndTurnRate() {
        // A steady circle: 15 m/s on a 50 m radius leans atan(v²/(r·g)) ≈ 24.6°.
        val v = 15f
        val r = 50.0
        val sim = DriveSim().drive(20, v, accel = 3f)
        sim.drive(40, v, turnPerSec = Math.toDegrees(v / r))
        val lean = LeanAngle.estimate(sim.points)
        assertNotNull(lean)
        val expected = Math.toDegrees(atan(v * v / (r * 9.81))).toFloat()
        assertTrue("lean $lean vs $expected", abs(lean!! - expected) < 3f)
    }

    @Test fun noLeanOnAStraightRoadOrInTraffic() {
        assertNull(LeanAngle.estimate(DriveSim().drive(120, 15f).points))
        assertNull(LeanAngle.estimate(DriveSim().drive(120, 3f, turnPerSec = 20.0).points))
    }

    // ---- Stats per vehicle ----

    private fun hardRide(): Segment = DriveSim(sensors = true)
        .drive(20, 14f, accel = 4f) // hard start
        .drive(60, 14f, turnPerSec = 6.0)
        .drive(10, 0f, accel = 5f) // hard stop
        .drive(20, 8f)
        .segment(ProcessorConfig(brakeThreshold = 2.0f, accelThreshold = 2.0f))

    @Test fun bicycleCountsOnlyBrakes_withItsOwnSpeedBands() {
        val seg = hardRide()
        val asCar = StatsCalculator.compute(listOf(seg), car.copy(sensitivity = 2))
        val asCycle = StatsCalculator.compute(listOf(seg), cycle.copy(sensitivity = 2))
        assertTrue(asCar.hardAccels > 0)
        assertEquals(0, asCycle.hardAccels)
        assertTrue(asCycle.hardBrakes > 0)
        assertEquals(VehicleKind.BICYCLE, asCycle.kind)
        // Same time in total, split at 10/20/30/40 km/h.
        assertEquals(asCar.bandsMs.sum(), asCycle.bandsMs.sum())
        assertTrue(asCycle.bandsMs[2] + asCycle.bandsMs[3] > 0) // 50 km/h = 14 m/s lands in 40+
        assertEquals("10–20", Formatter(false).band(1, VehicleKind.BICYCLE))
    }

    @Test fun twoWheelerIgnoresThePhoneSensors() {
        val seg = hardRide()
        val asCar = StatsCalculator.compute(listOf(seg), car)
        val asBike = StatsCalculator.compute(listOf(seg), bike)
        assertTrue(asCar.sensorShare > 0f)
        assertEquals(0f, asBike.sensorShare)
        assertTrue(asBike.cornering.isNaN())
        assertEquals(VehicleKind.MOTORBIKE, asBike.kind)
    }

    @Test fun eventListFollowsTheSameRule() {
        val seg = hardRide()
        val all = HardEvents.of(listOf(seg), car.copy(sensitivity = 2))
        val cycleEvents = HardEvents.of(listOf(seg), cycle.copy(sensitivity = 2))
        assertTrue(all.any { !it.brake })
        assertTrue(cycleEvents.none { !it.brake })
        assertEquals(StatsCalculator.compute(listOf(seg), cycle.copy(sensitivity = 2)).hardBrakes, cycleEvents.count { it.brake })
    }
}
