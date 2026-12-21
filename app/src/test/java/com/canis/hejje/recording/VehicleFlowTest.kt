package com.canis.hejje.recording

import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.canis.hejje.HejjeApp
import com.canis.hejje.data.RawBuffer
import com.canis.hejje.data.TripRepository
import com.canis.hejje.data.db.HejjeDb
import com.canis.hejje.domain.BtDevice
import com.canis.hejje.domain.DriveSim
import com.canis.hejje.domain.Garage
import com.canis.hejje.domain.Vehicle
import com.canis.hejje.domain.VehicleKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.time.Duration

/** Several vehicles: the right one is used, two-wheelers end by standing still, passengers leave no mark. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VehicleFlowTest {
    private val app: HejjeApp get() = ApplicationProvider.getApplicationContext()
    private lateinit var db: HejjeDb
    private lateinit var trips: TripRepository
    private lateinit var dir: File
    private var now = DriveSim.T0
    private val grace = 25_000L
    private val car = Vehicle(1, "Swift", VehicleKind.CAR, listOf(BtDevice("AA:01", "Swift")))
    private val bike = Vehicle(2, "Pulsar", VehicleKind.MOTORBIKE)

    @Before fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        db = HejjeDb.create(app, inMemory = true)
        trips = TripRepository(db) { app.container.settings.current.vehicles }
        dir = File(app.cacheDir, "raw-vehicles").apply { deleteRecursively() }
        app.getSharedPreferences("recording", 0).edit().clear().commit()
        runBlocking { app.container.settings.reset() }
        setSettings { it.copy(vehiclesJson = Garage.encode(listOf(car, bike)), lastVehicleId = 2) }
    }

    @After fun tearDown() {
        db.close()
        runBlocking { app.container.settings.reset() }
    }

    private fun controller() = RecordingController(
        app, app.container.settings, RawBuffer(dir, db.raw()), db.raw(),
        TripFinalizer(app, db.raw(), trips, app.container.settings, null, db.zones()),
        CoroutineScope(SupervisorJob() + Dispatchers.Default), clock = { now }, graceMs = grace,
    )

    private fun eventually(what: String, condition: () -> Boolean) {
        repeat(400) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(15)
        }
        throw AssertionError("Timed out waiting for: $what")
    }

    private fun RecordingController.feed(sim: DriveSim, from: Int = 0) {
        for (p in sim.points.drop(from)) {
            now = p.t
            onLocation(p)
        }
    }

    private fun setSettings(change: (com.canis.hejje.data.SettingsData) -> com.canis.hejje.data.SettingsData) {
        val target = change(app.container.settings.current)
        runBlocking { app.container.settings.update(change) }
        eventually("settings applied") { app.container.settings.current == target }
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun all() = runBlocking { trips.all() }

    @Test fun bikeRide_endsAfterFifteenStillMinutes_atTheMomentItStopped() {
        val c = controller()
        c.manualStart()
        idle()
        assertTrue(c.isRecording)
        // Started by hand with no vehicle's Bluetooth connected: not set until chosen, never a guess.
        assertEquals(Vehicle.UNSET_ID, c.live.value!!.vehicleId)
        c.setTripVehicle(2)
        idle()
        assertEquals(2L, c.live.value!!.vehicleId)
        val ride = DriveSim(t = now).drive(300, 12f).drive(8, 0f, accel = 3f)
        c.feed(ride)
        val stoppedAt = ride.points.last { it.speed * 3.6f >= 10f }.t
        // Parked: the phone keeps reporting the same spot for 16 minutes.
        c.feed(DriveSim(t = now, lat = ride.lat, lon = ride.lon).idle(16 * 60))
        eventually("ride saved") { all().size == 1 }
        assertFalse(c.isRecording)
        val trip = all().single()
        assertEquals(2L, trip.vehicleId)
        assertTrue("ends when it stopped, not 15 min later", trip.endTime - stoppedAt in 0..10_000)
        assertTrue(trip.distanceM > 3_000)
    }

    @Test fun startedButNeverMoved_savesNothing() {
        val c = controller()
        c.manualStart()
        idle()
        c.feed(DriveSim(t = now).drive(16 * 60, 1.2f)) // walking it around the yard
        eventually("recording ended") { !c.isRecording }
        Thread.sleep(200)
        idle()
        assertEquals(0, all().size)
    }

    @Test fun passengerTrip_isMarked_andLeavesTheParkedSpotAlone() {
        setSettings { it.copy(lastVehicleId = 1, parkedAt = 42L, parkedLat = 1.0, parkedLon = 2.0) }
        val c = controller()
        c.manualStart()
        idle()
        c.setTripPassenger(true)
        idle()
        assertTrue(c.live.value!!.passenger)
        c.feed(DriveSim(t = now).drive(200, 14f).drive(8, 0f, accel = 3f))
        c.manualStop()
        eventually("trip saved") { all().size == 1 }
        val trip = all().single()
        assertTrue(trip.passenger)
        // Not chosen: a passenger trip in an unknown vehicle, not the last one used.
        assertEquals(Vehicle.UNSET_ID, trip.vehicleId)
        Thread.sleep(200)
        assertEquals(42L, app.container.settings.current.parkedAt)
    }

    @Test fun carAfterBike_withinTheJoinGap_staysTwoTrips() {
        val c = controller()
        c.manualStart()
        idle()
        c.setTripVehicle(2)
        idle()
        val ride = DriveSim(t = now).drive(200, 12f).drive(8, 0f, accel = 3f)
        c.feed(ride)
        c.manualStop()
        eventually("bike ride") { all().size == 1 }
        now += 10 * 60_000L
        // The car's Bluetooth picks the car, whatever was used last.
        c.carConnected(address = "aa:01")
        idle()
        assertEquals(1L, c.live.value!!.vehicleId)
        c.feed(DriveSim(t = now, lat = ride.lat, lon = ride.lon).drive(200, 15f).drive(8, 0f, accel = 3f))
        c.carDisconnected(address = "AA:01")
        now += grace
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(grace))
        eventually("car trip") { all().size == 2 }
        assertEquals(setOf(1L, 2L), all().map { it.vehicleId }.toSet())
    }

    @Test fun handStartedTrip_notSet_staysUnset_andLeavesTheParkedSpotAlone() {
        setSettings { it.copy(parkedAt = 42L, parkedLat = 1.0, parkedLon = 2.0) }
        val c = controller()
        c.manualStart()
        idle()
        c.feed(DriveSim(t = now).drive(200, 14f).drive(8, 0f, accel = 3f))
        c.manualStop()
        eventually("trip saved") { all().size == 1 }
        val trip = all().single()
        assertEquals(Vehicle.UNSET_ID, trip.vehicleId)
        assertFalse(trip.passenger)
        Thread.sleep(200)
        // Which vehicle's spot would it be? None is moved until the vehicle is chosen.
        assertEquals(42L, app.container.settings.current.parkedAt)
    }
}
