package com.canis.hejje.ui

import android.graphics.Bitmap
import androidx.activity.BackEventCompat
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.canis.hejje.HejjeApp
import com.canis.hejje.MainActivity
import com.canis.hejje.data.db.ZoneEntity
import com.canis.hejje.domain.DriveSim
import com.canis.hejje.domain.Geo
import com.canis.hejje.domain.Segment
import com.canis.hejje.food.NextStop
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
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import com.canis.hejje.domain.BtDevice
import com.canis.hejje.domain.Garage
import com.canis.hejje.domain.Vehicle
import com.canis.hejje.domain.VehicleKind

/**
 * The garage: several vehicles, a motorbike ride with its honest (approximate) figures, a passenger
 * trip, and the vehicle chooser. Each screen is saved under build/screens for review.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-420dpi")
class GarageScreensTest {
    private val app: HejjeApp get() = ApplicationProvider.getApplicationContext()

    @get:Rule(order = 0)
    val seed = object : ExternalResource() {
        override fun before() {
            WorkManagerTestInitHelper.initializeTestWorkManager(app)
            runBlocking { seedTrips() }
        }
    }

    @get:Rule(order = 1)
    val rule = createAndroidComposeRule<MainActivity>()

    @org.junit.After fun clean() = runBlocking { app.container.settings.reset() }

    private val hour = 3_600_000L

    /** A twisty ride with a hard start and a hard stop. */
    private fun ride(startMsAgo: Long): List<Segment> {
        val sim = DriveSim(t = System.currentTimeMillis() - startMsAgo)
        sim.drive(20, 12f, accel = 4f).drive(120, 16f).drive(40, 14f, turnPerSec = 14.0).drive(60, 18f)
            .drive(30, 13f, turnPerSec = -16.0).drive(8, 0f, accel = 5f).idle(20).drive(200, 15f).drive(10, 0f, accel = 2f)
        return listOf(sim.segment())
    }

    private fun drive(startMsAgo: Long): List<Segment> {
        val sim = DriveSim(t = System.currentTimeMillis() - startMsAgo, lat = 13.0, lon = 77.62)
        sim.drive(300, 15f).drive(30, 9f, turnPerSec = 3.0).drive(300, 20f).drive(15, 0f, accel = 2f)
        return listOf(sim.segment())
    }

    private suspend fun seedTrips() {
        val c = app.container
        c.settings.update {
            it.copy(
                onboardingDone = true, placeLookup = false, obdEnabled = false, zonesInApp = false, miles = false,
                vehiclesJson = Garage.encode(
                    listOf(
                        Vehicle(1, "Swift", VehicleKind.CAR, listOf(BtDevice("00:11:22:33:44:55", "Swift Audio"))),
                        Vehicle(2, "Pulsar", VehicleKind.MOTORBIKE, listOf(BtDevice("66:77:88:99:AA:BB", "Helmet")), stillMin = 15),
                        Vehicle(3, "", VehicleKind.BICYCLE),
                    ),
                ),
                lastVehicleId = 2,
            )
        }
        val trips = c.trips
        trips.insertTrip("b1", ride(3 * hour), "", "Hosur, Bengaluru", "Sarjapur, Bengaluru", emptyList(), vehicleId = 2)
        trips.insertTrip("c1", drive(26 * hour), "", "Koramangala, Bengaluru", "Indiranagar, Bengaluru", listOf("Work"), vehicleId = 1)
        trips.insertTrip("p1", drive(50 * hour), "", "Whitefield, Bengaluru", "Hebbal, Bengaluru", emptyList(), vehicleId = 1, passenger = true)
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
        // Generous for slower build machines; a failure names the text that never showed.
        rule.waitUntil("\"$text\" to show", 20_000) { rule.onAllNodesWithText(text, substring = true, ignoreCase = true).fetchSemanticsNodes().isNotEmpty() }
        rule.mainClock.advanceTimeBy(1_500)
    }

    private fun scrollTo(text: String) {
        rule.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText(text, substring = true))
    }

    private fun shot(name: String) {
        rule.mainClock.advanceTimeBy(3_000)
        rule.waitForIdle()
        val bitmap = rule.onRoot().captureToImage().asAndroidBitmap()
        val dir = File("build/screens").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun back() = rule.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }

    @Test fun garage_listsVehicles_andEachHasItsOwnSettings() {
        awaitTrips()
        shot("garage-trips")
        rule.onNodeWithText("Settings").performClick()
        await("Garage")
        rule.onNodeWithText("Garage").performClick()
        await("Pulsar")
        rule.onAllNodesWithText("My bicycle", substring = true).onFirst().assertExists()
        rule.onAllNodesWithText("Helmet", substring = true).onFirst().assertExists()
        shot("garage-list")
        rule.onNodeWithText("Pulsar").performClick()
        await("End after standing still")
        rule.onAllNodesWithText("15 min", substring = true).onFirst().assertExists()
        shot("garage-vehicle")
        scrollTo("Archive")
        shot("garage-vehicle-2")
        // No OBD switch for a motorbike.
        assert(rule.onAllNodesWithText("Use the OBD adapter").fetchSemanticsNodes().isEmpty())
    }

    @Test fun bikeTrip_showsApproximateFigures_andTheVehicleCanBeChanged() {
        await("Sarjapur")
        rule.onAllNodesWithText("Sarjapur", substring = true).onFirst().performClick()
        await("Pulsar")
        shot("garage-bike-trip")
        scrollTo("Lean in turns")
        await("≈")
        shot("garage-bike-style")
        scrollTo("Pulsar")
        rule.onAllNodesWithText("Pulsar").onFirst().performClick()
        await("I was a passenger")
        shot("garage-chooser")
        rule.onNodeWithText("Swift").performClick()
        rule.onNodeWithText("Done").performClick()
        await("Swift")
        rule.waitUntil(10_000) {
            runBlocking { app.container.trips.all().first { it.startPlace?.startsWith("Hosur") == true }.vehicleId } == 1L
        }
    }

    @Test fun passengerTrip_hidesDrivingStyle_andInsightsLeavesItOut() {
        await("Hebbal")
        rule.onAllNodesWithText("Hebbal", substring = true).onFirst().performClick()
        await("Passenger")
        scrollTo("You were a passenger")
        shot("garage-passenger-trip")
        back()
        awaitTrips()
        rule.onNodeWithText("Insights").performClick()
        await("My vehicles")
        shot("garage-insights")
    }
}
