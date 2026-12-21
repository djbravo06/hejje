package com.canis.hejje.ui

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.canis.hejje.HejjeApp
import com.canis.hejje.MainActivity
import com.canis.hejje.domain.DriveSim
import com.canis.hejje.domain.VehicleKind
import com.canis.hejje.domain.Vehicle
import com.canis.hejje.domain.HejjeJson
import com.canis.hejje.domain.Segment
import com.canis.hejje.domain.SegmentData
import com.canis.hejje.obd.FuelType
import com.canis.hejje.obd.ObdHealth
import com.canis.hejje.obd.ObdLive
import com.canis.hejje.obd.ObdProfile
import com.canis.hejje.obd.ObdSample
import com.canis.hejje.obd.ObdStatus
import com.canis.hejje.obd.ObdTrack
import com.canis.hejje.obd.Pid
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** The OBD parts of the app, with OBD on and a trip recorded with the adapter; saved under build/screens. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-420dpi")
class ObdScreensTest {
    private val app: HejjeApp get() = ApplicationProvider.getApplicationContext()

    @get:Rule(order = 0)
    val seed = object : ExternalResource() {
        override fun before() {
            WorkManagerTestInitHelper.initializeTestWorkManager(app)
            org.robolectric.Shadows.shadowOf(app).grantPermissions(*com.canis.hejje.obd.ObdScanner.permissions())
            runBlocking { seed() }
        }
    }

    @get:Rule(order = 1)
    val rule = createAndroidComposeRule<MainActivity>()

    private fun withObd(s: Segment, bare: Boolean = false): Segment {
        val p = s.data.profile
        val samples = ArrayList<ObdSample>()
        var t = s.start
        while (t < s.end) {
            val i = ((t - s.start) / p.stepMs).toInt().coerceAtMost(p.size - 1)
            val v = p.speed(i) * 3.6f
            val moving = p.moving[i] > 0
            samples += ObdSample(
                t, 0, speed = if (moving) v else 0f, rpm = if (moving) 1400f + v * 25f else 780f,
                coolant = minOf(92f, 45f + (t - s.start) / 6_000f), maf = if (moving) 4f + v / 8f else 2.2f,
                volts = if (t == s.start) 12.4f else 14.1f,
            ).let { if (bare) it.copy(coolant = Float.NaN, maf = Float.NaN) else it }
            t += 1_000
        }
        val track = ObdTrack.build(samples, s.start, p.stepMs, p.size, FuelType.PETROL, 1200, ObdHealth(false, emptyList()))
        val d = s.data
        return Segment(s.start, s.end, SegmentData(d.route, d.profile, d.events, d.baro, track))
    }

    private suspend fun seed() {
        val c = app.container
        val sim = DriveSim(t = System.currentTimeMillis() - 3_600_000L, pressureAtStart = 915f)
        sim.drive(240, 14f).drive(30, 9f, turnPerSec = 3.0).drive(300, 22f).idle(70).drive(200, 16f, turnPerSec = -0.4).drive(20, 0f, accel = 1.6f)
        c.trips.insertTrip("obd1", listOf(withObd(sim.segment())), "", "Home", "Indiranagar", emptyList())
        val profile = ObdProfile("ELM327 v1.5", "6", listOf(Pid.STATUS, Pid.LOAD, Pid.COOLANT, Pid.RPM, Pid.SPEED, Pid.MAF, Pid.THROTTLE, Pid.VOLTS), "MA3EWDE1S00123456", 12.6f, 14.2f, true)
        c.settings.update {
            it.copy(
                onboardingDone = true, placeLookup = false, carName = "My Car", carAddress = "00:11:22:33:44:55",
                obdEnabled = true, obdAddress = "00:1D:A5:68:98:8B", obdName = "OBDII", obdTransport = "classic",
                obdProfile = HejjeJson.encodeToString(ObdProfile.serializer(), profile), obdCheckedAt = System.currentTimeMillis(),
                obdScale = 0.97f, obdScaleCount = 120,
            )
        }
    }

    /** Waits for the Trips tab with its list fully loaded, so taps and navigation don't race the list. */
    private fun awaitTrips() {
        await("This week")
        rule.waitUntil("the trip list to load", 20_000) {
            rule.onAllNodes(androidx.compose.ui.test.hasTestTag(com.canis.hejje.ui.trips.TRIPS_READY)).fetchSemanticsNodes().isNotEmpty()
        }
        rule.waitForIdle()
    }

    private fun await(text: String) {
        rule.mainClock.advanceTimeBy(1_500)
        rule.waitUntil(10_000) { rule.onAllNodesWithText(text, substring = true, ignoreCase = true).fetchSemanticsNodes().isNotEmpty() }
        rule.mainClock.advanceTimeBy(1_500)
    }

    private fun scrollTo(text: String) {
        rule.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText(text))
    }

    private fun shot(name: String) {
        rule.mainClock.advanceTimeBy(3_000)
        rule.waitForIdle()
        val bitmap = rule.onRoot().captureToImage().asAndroidBitmap()
        val dir = File("build/screens").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun tripList_and_detail_showTheCarsFigures() {
        awaitTrips()
        rule.onNodeWithText("L", substring = true).assertExists()
        shot("obd-trips")
        rule.onAllNodesWithText("Home → Indiranagar").onFirst().performClick()
        await("Distance")
        scrollTo("Engine")
        await("Fuel used")
        shot("obd-detail-1")
        scrollTo("Car health")
        shot("obd-detail-2")
    }

    @Test fun theEngine_restsAtTheEndOfTheTripPage_andOfInsights() = engine("engine")

    @Test @Config(qualifiers = "+night") fun theEngine_atNight() = engine("engine-dark")

    private fun engine(name: String) {
        awaitTrips()
        rule.onAllNodesWithText("Home → Indiranagar").onFirst().performClick()
        await("Distance")
        scrollTo("Tap a mood to see the moment")
        await("The engine")
        shot("$name-trip")
        back()
        awaitTrips()
        rule.onNodeWithText("Insights").performClick()
        await("Per trip")
        scrollTo("I rode along on one drive.")
        await("I rode along")
        shot("$name-insights")
    }

    @Test fun insights_showIdleTimeAndTimeBySpeedAndRpm() {
        awaitTrips()
        rule.onNodeWithText("Insights").performClick()
        await("Per trip")
        rule.onNodeWithText("All").performClick()
        rule.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText("5,600+ rpm"))
        await("5,600+ rpm")
        shot("obd-insights")
    }

    @Test fun settings_showsTheAdapter() {
        awaitTrips()
        rule.onNodeWithText("Settings").performClick()
        await("Car data (OBD)")
        rule.onNodeWithText("Car data (OBD)").performClick()
        // The adapter, and the car that uses it.
        await("Used by My car")
        shot("obd-settings")
        rule.onNodeWithText("Check again").performClick()
        await("Checking OBDII")
        // No Bluetooth in tests: the first step fails and says what to try.
        rule.waitUntil(30_000) { rule.onAllNodesWithText("Could not connect", substring = true).fetchSemanticsNodes().isNotEmpty() }
        shot("obd-check-failed")
    }

    @Test fun impossibleRpm_isLeftOutOfAnOldTrip_andTheSettingSaysWhereTheLimitIs() {
        // A trip stored by an older version, with one 11,162 rpm reading (an adapter error) in it.
        runBlocking {
            val seg = DriveSim(t = System.currentTimeMillis() - 5_400_000L, lat = 12.93, lon = 77.62).drive(300, 12f).segment()
            val p = seg.data.profile
            val samples = ArrayList<ObdSample>()
            var t = seg.start
            while (t < seg.end) {
                samples += ObdSample(t, 0, speed = 43f, rpm = if (t == seg.start + 150_000) 11_162f else 1_800f, coolant = 88f, maf = 7f)
                t += 1_000
            }
            val track = ObdTrack.build(samples, seg.start, p.stepMs, p.size, FuelType.PETROL, 1200, null, rpmLimit = Float.POSITIVE_INFINITY)
            assertTrue(track!!.rpmMax.any { it > 11_000f })
            val d = seg.data
            app.container.trips.insertTrip("obd2", listOf(Segment(seg.start, seg.end, SegmentData(d.route, d.profile, d.events, d.baro, track))), "", "Office", "Koramangala", emptyList())
            app.container.settings.update { it.copy(maxRpm = 5_500) }
        }
        await("Office → Koramangala")
        rule.onAllNodesWithText("Office → Koramangala").onFirst().performClick()
        await("Distance")
        scrollTo("Average / top RPM")
        await("1,800 / 1,800")
        assertTrue("the impossible reading is not shown", rule.onAllNodesWithText("11,162", substring = true).fetchSemanticsNodes().isEmpty())
        scrollTo("RPM readings over 6,050 were left out as adapter errors.")
        shot("obd-detail-left-out")
        rule.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        awaitTrips()
        rule.onNodeWithText("Settings").performClick()
        await("Car data (OBD)")
        // The highest RPM is the car's own: on its page in the Garage.
        rule.onNodeWithText("Garage").performClick()
        await("My car")
        rule.onNodeWithText("My car").performClick()
        scrollTo("Highest RPM")
        await("5,500 rpm · readings over 6,050 are adapter errors and are left out")
        shot("obd-settings-max-rpm")
    }

    @org.junit.After fun resetCars() = runBlocking { app.container.settings.update { it.copy(vehiclesJson = null, obdAdaptersJson = null) } }

    @Test fun twoAdapters_carsShareOneOrHaveTheirOwn_withTheirOwnEngine() {
        runBlocking {
            val c = app.container
            val first = c.settings.current.adapters.single()
            val profile = first.profile()!!
            // A second adapter, added for Dad's car; the Swift shares the first with My car.
            c.settings.update { it.withVehicle(Vehicle(2, "Dad's car", VehicleKind.CAR)).withVehicle(Vehicle(3, "Swift", VehicleKind.CAR)) }
            val vlink = c.obd.use("11:22:33:44:55:66", "Vlink", com.canis.hejje.obd.ObdTransport.BLE, profile, forVehicle = 2)
            c.settings.update { it.withVehicle(3) { v -> v.copy(fuelType = FuelType.DIESEL.ordinal, maxRpm = 4_500, cylinders = 3) } }
            val s = c.settings.current
            assertEquals(2, s.adapters.size)
            assertEquals(first.id, s.adapterFor(1)?.id)
            assertEquals(first.id, s.adapterFor(3)?.id)
            assertEquals(vlink, s.adapterFor(2)?.id)
            // Each car keeps its own engine; what a car has not set is what was set before.
            assertEquals(FuelType.DIESEL, s.car(3).fuel)
            assertEquals(4_500, s.car(3).maxRpm)
            assertEquals(FuelType.PETROL, s.car(1).fuel)
            assertEquals(0.97f, s.car(1).speedScale)
        }
        awaitTrips()
        rule.onNodeWithText("Settings").performClick()
        await("Car data (OBD)")
        rule.onNodeWithText("Car data (OBD)").performClick()
        await("Used by My car, Swift")
        await("Used by Dad's car")
        shot("obd-adapters")
        back()
        await("Garage")
        rule.onNodeWithText("Garage").performClick()
        await("Swift")
        rule.onNodeWithText("Swift").performClick()
        scrollTo("Fuel colour red")
        await("OBDII · shared with My car")
        await("Diesel")
        shot("obd-car-engine")

        // Removing the first adapter leaves its cars without one; Dad's car keeps its own.
        runBlocking { app.container.obd.forget(app.container.settings.current.adapters.first().id) }
        val s = app.container.settings.current
        assertEquals(null, s.adapterFor(1))
        assertEquals(null, s.adapterFor(3))
        assertEquals("Vlink", s.adapterFor(2)?.name)
    }

    @Test fun bikes_pickAnAdapter_withBikeEngineSettings_andHandStartedDrivesSearch() {
        runBlocking {
            val c = app.container
            val first = c.settings.current.adapters.single()
            c.settings.update {
                it.withVehicle(Vehicle(4, "Pulsar", VehicleKind.MOTORBIKE))
                    .withVehicle(Vehicle(5, "Cycle", VehicleKind.BICYCLE, adapterId = first.id))
                    .withVehicle(Vehicle(6, "Activa", VehicleKind.SCOOTER))
            }
            var s = c.settings.current
            // A bike uses an adapter only once one is picked for it; a bicycle never.
            assertEquals(null, s.adapterFor(4))
            assertEquals(null, s.adapterFor(5))
            // Unset, a bike's engine is a small single: no car values carried over.
            assertEquals(1, s.car(4).cylinders)
            assertEquals(com.canis.hejje.obd.CarSetup.BIKE_CC, s.car(4).engineCc)
            assertEquals(1f, s.car(4).speedScale)
            assertEquals(com.canis.hejje.obd.RpmLimit.BIKE_UNSET, s.car(4).rpmLimit)
            c.settings.update { it.withVehicle(4) { v -> v.copy(adapterId = first.id, maxRpm = 11_000, cylinders = 2) } }
            s = c.settings.current
            assertEquals(first.id, s.adapterFor(4)?.id)
            assertEquals(12_100f, s.car(4).rpmLimit)

            // A drive started by hand looks for the saved adapters: never on a bicycle.
            assertTrue(com.canis.hejje.obd.ObdSearch.searches(s, 4))
            assertTrue(com.canis.hejje.obd.ObdSearch.searches(s, 6))
            assertEquals(false, com.canis.hejje.obd.ObdSearch.searches(s, 5))
            assertEquals(listOf(first.id), com.canis.hejje.obd.ObdSearch.candidates(s, 6).map { it.id })
            // The adapter answering tells the vehicle: the scooter's drive moves to My car; the Pulsar's stays.
            assertEquals(1L, com.canis.hejje.obd.ObdSearch.owner(s, first.id, 6))
            assertEquals(null, com.canis.hejje.obd.ObdSearch.owner(s, first.id, 4))
            assertEquals(null, com.canis.hejje.obd.ObdSearch.owner(s, first.id, 1))
        }
        awaitTrips()
        rule.onNodeWithText("Settings").performClick()
        await("Garage")
        rule.onNodeWithText("Garage").performClick()
        await("Pulsar")
        rule.onNodeWithText("Pulsar").performClick()
        scrollTo("Fuel colour red")
        await("OBDII · shared with My car")
        await("11,000 rpm")
        shot("obd-bike-engine")
        rule.onNodeWithText("Cylinders").performClick()
        await("4")
        rule.onAllNodesWithText("1").onFirst().assertExists()
        shot("obd-bike-cylinders")
    }

    @Test fun bikeAdapter_withoutCoolantOrFuel_leavesThoseOut() {
        runBlocking {
            val c = app.container
            c.settings.update { it.withVehicle(Vehicle(4, "Pulsar", VehicleKind.MOTORBIKE)) }
            // An air-cooled bike's adapter: speed and RPM, no coolant, nothing to work out fuel from.
            val basic = ObdProfile("ELM327 v1.5", "6", listOf(Pid.STATUS, Pid.RPM, Pid.SPEED, Pid.THROTTLE), null, 12.6f, 8f, true)
            c.obd.use("22:33:44:55:66:77", "Bike OBD", com.canis.hejje.obd.ObdTransport.BLE, basic, forVehicle = 4)
            val sim = DriveSim(t = System.currentTimeMillis() - 7_200_000L, pressureAtStart = 915f)
            sim.drive(240, 14f).idle(40).drive(200, 16f).drive(20, 0f, accel = 1.6f)
            c.trips.insertTrip("bike1", listOf(withObd(sim.segment(), bare = true)), "", "Home", "Koramangala", emptyList(), vehicleId = 4)
        }
        awaitTrips()
        rule.onAllNodesWithText("Home → Koramangala").onFirst().performClick()
        await("Distance")
        scrollTo("Engine")
        await("Idling, engine on")
        org.junit.Assert.assertEquals(0, rule.onAllNodesWithText("Coolant peak").fetchSemanticsNodes().size)
        org.junit.Assert.assertEquals(0, rule.onAllNodesWithText("Fuel used", substring = true).fetchSemanticsNodes().size)
        shot("obd-bike-limited-trip")
        back()
        awaitTrips()
        rule.onNodeWithText("Settings").performClick()
        await("Garage")
        rule.onNodeWithText("Garage").performClick()
        await("Pulsar")
        rule.onNodeWithText("Pulsar").performClick()
        scrollTo("Cylinders")
        await("Not reported by this engine: coolant temperature, fuel use.")
        org.junit.Assert.assertEquals(0, rule.onAllNodesWithText("Fuel colour green").fetchSemanticsNodes().size)
        shot("obd-bike-limited-garage")
    }

    private fun back() = rule.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }

    @Test fun liveCluster_withEngineTiles_andLostBanner() = live("obd-live")

    @Test @Config(qualifiers = "+night") fun liveCluster_dark() = live("obd-live-dark")

    @Test @Config(qualifiers = "w360dp-h640dp-xhdpi", fontScale = 1.3f) fun liveCluster_smallPhone_largeText() = live("obd-live-small")

    private fun live(name: String) {
        awaitTrips()
        // Robolectric's Bluetooth keeps state between tests, so the real connection loop is kept out:
        // the adapter's states are shown directly.
        runBlocking { app.container.settings.update { it.copy(obdAuto = false) } }
        val controller = app.container.controller
        rule.runOnUiThread { controller.manualStart() }
        val sim = DriveSim(t = System.currentTimeMillis(), lat = 13.05, lon = 77.7).apply { heading = 30.0 }.drive(60, 24f)
        rule.runOnUiThread { sim.points.forEach { controller.onLocation(it) } }
        val sample = ObdSample(System.currentTimeMillis(), 0, speed = 86f, rpm = 2140f, coolant = 88f, maf = 9f, volts = 14.1f)
        app.container.obd.showForTest(ObdLive(ObdStatus.LIVE, sample, 0, 6.2f, 15.8f, "L"))
        rule.mainClock.advanceTimeBy(1_000)
        shot(name)
        rule.onAllNodesWithText("2,140 rpm", substring = true, useUnmergedTree = true).onFirst().assertExists()
        app.container.obd.showForTest(ObdLive(ObdStatus.LOST, sample, 2, fuelUnit = "L", connected = true))
        await("OBD adapter lost")
        shot("$name-lost")
        assertTrue(app.container.obd.live.value.status == ObdStatus.LOST)
        rule.runOnUiThread { controller.manualStop() }
    }
}
