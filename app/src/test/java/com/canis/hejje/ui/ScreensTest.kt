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

/**
 * Runs the real app (activity, navigation, database) on the JVM with sample trips and walks
 * through its screens. Each screen is also saved as an image under build/screens for review.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-420dpi")
class ScreensTest {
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

    private fun drive(startMsAgo: Long, shape: Int): List<Segment> {
        val sim = DriveSim(t = System.currentTimeMillis() - startMsAgo, pressureAtStart = 915f)
        sim.drive(240, 14f).drive(30, 9f, turnPerSec = 3.0).drive(300, 22f, climbPerSec = 0.1f).drive(8, 0f, accel = 4.2f).idle(70)
            .drive(200, 16f, turnPerSec = -0.4 * shape).drive(25, 8f, turnPerSec = -3.0).drive(260, 27f, climbPerSec = -0.05f).drive(20, 0f, accel = 1.6f)
        val first = sim.segment()
        if (shape != 2) return listOf(first)
        // A second segment after a 25-minute stop with the engine off.
        val again = DriveSim(t = sim.t + 25 * 60_000L, lat = sim.lat, lon = sim.lon, pressureAtStart = 915f)
        again.heading = 200.0
        again.drive(400, 18f, turnPerSec = 0.2).drive(20, 0f, accel = 1.5f)
        return listOf(first, again.segment())
    }

    private suspend fun seedTrips() {
        val c = app.container
        val hour = 3_600_000L
        val trips = c.trips
        trips.insertTrip("t1", drive(2 * hour, 1), "Picked up the cake", "Indiranagar, Bengaluru", "MG Road, Bengaluru", listOf("Errand"))
        trips.insertTrip("t2", drive(7 * hour, 2), "", "Koramangala, Bengaluru", "Indiranagar, Bengaluru", listOf("Commute", "Work"))
        trips.insertTrip("t3", drive(27 * hour, 3), "", null, null, emptyList())
        trips.insertTrip("t4", drive(4 * 24 * hour, 1), "", "Hebbal, Bengaluru", "MG Road, Bengaluru", listOf("Work"))
        trips.insertTrip("t5", drive(9 * 24 * hour, 2), "", "MG Road, Bengaluru", "Nandi Hills", listOf("Road trip"))
        trips.insertTrip("t6", drive(10 * 24 * hour, 3), "", "Nandi Hills", "MG Road, Bengaluru", listOf("Road trip"))
        c.db.zones().upsert(ZoneEntity(0, "Home", 12.9716, 77.5946, 300.0, icon = "home"))
        c.db.zones().upsert(ZoneEntity(0, "Office", 12.99, 77.61, 250.0, icon = "work", hide = false, tag = "Work"))
        val h = System.currentTimeMillis() - 2 * hour
        listOf(
            com.canis.hejje.data.db.LogEntity(0, h - 1_800_000, "CAR_CONNECTED", "companion"),
            com.canis.hejje.data.db.LogEntity(0, h - 1_799_000, "REC_STARTED", "auto"),
            com.canis.hejje.data.db.LogEntity(0, h - 1_793_000, "FIRST_FIX", "6"),
            com.canis.hejje.data.db.LogEntity(0, h - 1_200_000, "GPS_LOST", ""),
            com.canis.hejje.data.db.LogEntity(0, h - 1_170_000, "GPS_REGAINED", "30"),
            com.canis.hejje.data.db.LogEntity(0, h - 1_000, "CAR_DISCONNECTED", "companion"),
            com.canis.hejje.data.db.LogEntity(0, h, "TRIP_SAVED", "20700", c.trips.all().last().id),
        ).forEach { c.db.log().insert(it) }
        c.settings.update {
            // No place-name lookups over the internet in tests.
            it.copy(onboardingDone = true, placeLookup = false, parkedLat = 12.975, parkedLon = 77.605, parkedAt = System.currentTimeMillis() - 2 * hour, carName = "My Car", carAddress = "00:11:22:33:44:55", obdEnabled = false, zonesInApp = false, miles = false)
        }
    }

    /** "Today" or "Yesterday": the newest seeded trip started 2 hours ago, which is yesterday just after midnight. */
    private fun newestDay(): String {
        val zone = java.time.ZoneId.systemDefault()
        val newest = runBlocking { app.container.trips.all().maxOf { it.startTime } }
        return if (com.canis.hejje.domain.Insights.dayOf(newest, zone) == java.time.LocalDate.now(zone)) "Today" else "Yesterday"
    }

    /** Waits until [text] is on screen (also lets the splash fade and transitions finish). */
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

    @Test fun tripsList_showsSummaryAndGroupedTrips() {
        awaitTrips()
        rule.onNodeWithText("This week", substring = true, ignoreCase = true).assertIsDisplayed()
        rule.onNodeWithText(newestDay()).assertIsDisplayed()
        rule.onNodeWithText("Parked", substring = true).assertIsDisplayed()
        assertEquals(6, runBlocking { app.container.trips.all().size })
        shot("trips-light")
    }

    @Test @Config(qualifiers = "+night") fun tripsList_dark() {
        awaitTrips()
        shot("trips-dark")
    }

    /** A small phone with large text (130%): where layouts clip or wrap badly first. */
    @Test @Config(qualifiers = "w360dp-h640dp-xhdpi", fontScale = 1.3f) fun smallPhone_largeText_staysTidy() {
        awaitTrips()
        shot("small-trips")
        rule.onAllNodesWithText("Home", substring = true).onFirst().performClick()
        await("Distance")
        shot("small-detail")
        scrollTo("Timeline")
        shot("small-timeline")
        rule.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        awaitTrips()
        rule.onNodeWithText("Insights").performClick()
        await("Per trip")
        shot("small-insights")
        rule.onNodeWithText("Settings").performClick()
        await("Places and privacy")
        shot("small-settings")
        // The live cluster, recording.
        rule.onNodeWithText("Trips").performClick()
        awaitTrips()
        val controller = app.container.controller
        rule.runOnUiThread { controller.manualStart() }
        val sim = DriveSim(t = System.currentTimeMillis(), lat = 13.05, lon = 77.7).apply { heading = 30.0 }.drive(60, 14f)
        rule.runOnUiThread { sim.points.forEach { controller.onLocation(it) } }
        rule.waitUntil(5_000) { rule.onAllNodesWithContentDescription("This trip, ", substring = true).fetchSemanticsNodes().isNotEmpty() }
        shot("small-live")
        rule.runOnUiThread { controller.manualStop() }
    }

    @Test fun tripNote_typedThenBackAtOnce_isSaved() {
        awaitTrips()
        rule.onAllNodesWithText("Home → Indiranagar").onFirst().performClick()
        await("Distance")
        scrollTo("Add a note")
        rule.mainClock.autoAdvance = false
        rule.onNode(hasSetTextAction()).performTextInput("Fuel at Hebbal")
        rule.mainClock.advanceTimeByFrame()
        rule.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        rule.mainClock.autoAdvance = true
        rule.waitUntil(10_000) { runBlocking { app.container.trips.all().any { it.note == "Fuel at Hebbal" } } }
    }

    @Test fun motionStartedTrip_saysWhatWasntRecorded() {
        // A drive started by motion: recording began 700 m after where it was parked.
        val segs = listOf(
            com.canis.hejje.domain.DriveSim(t = System.currentTimeMillis() - 26 * 3_600_000L, lat = 12.97, lon = 77.75)
                .drive(300, 14f).drive(200, 20f, turnPerSec = 0.3).drive(8, 0f, accel = 3f).segment(),
        )
        val r = segs.first().data.route
        val gap = com.canis.hejje.domain.StartGap(r.lat[0] - 700.0 / 111_320, r.lon[0], com.canis.hejje.domain.StartGap.PARKED)
        val withGap = segs.mapIndexed { i, s -> if (i == 0) Segment(s.start, s.end, com.canis.hejje.domain.SegmentData(s.data.route, s.data.profile, s.data.events, s.data.baro, s.data.obd, s.data.lean, gap)) else s }
        runBlocking { app.container.trips.insertTrip("motion", withGap, "", "Whitefield, Bengaluru", "Marathahalli, Bengaluru", emptyList()) }
        awaitTrips()
        rule.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText("Whitefield", substring = true))
        rule.onAllNodesWithText("Whitefield", substring = true).onFirst().performClick()
        await("Distance")
        rule.onNodeWithText("wasn't recorded and isn't in these figures", substring = true).assertExists()
        shot("detail-motion-gap")
    }

    @Test fun tripDetail_showsStats_andEditsCanBeUndone() {
        awaitTrips()
        rule.onAllNodesWithText("Home → Indiranagar").onFirst().performClick()
        await("Distance")
        shot("detail-light-1")
        scrollTo("Timeline")
        await("Parked")
        shot("detail-timeline")
        // Name the parked stop with your own purpose; it becomes a stop with a reminder bell.
        scrollTo("Name")
        rule.onNodeWithText("Name").performClick()
        await("What was this stop?")
        rule.onNodeWithText("What for?", substring = true).performTextInput("Fuel")
        shot("detail-name-sheet")
        rule.onNodeWithText("Save").performClick()
        rule.waitUntil(10_000) { runBlocking { app.container.db.zones().all().any { it.purpose == "Fuel" } } }
        rule.waitUntil(10_000) { rule.onAllNodesWithContentDescription("Reminder on", substring = true).fetchSemanticsNodes().isNotEmpty() }
        shot("detail-timeline-bell")
        scrollTo("Time by speed")
        shot("detail-light-2")
        scrollTo("Elevation")
        shot("detail-light-3")
        // Delete from the menu, then bring it back with Undo.
        rule.onNodeWithContentDescription("More options").performClick()
        shot("detail-menu")
        await("Delete")
        rule.onNodeWithText("Delete").performClick()
        rule.waitUntil(5_000) { runBlocking { app.container.trips.all().size } == 5 }
        await("Undo")
        rule.onNodeWithText("Undo").performClick()
        rule.waitUntil(5_000) { runBlocking { app.container.trips.all().size } == 6 }
        val restored = runBlocking { app.container.trips.all().first { it.uuid == "t2" } }
        assertEquals(2, restored.segmentCount)
        assertEquals(listOf("Commute", "Work"), runBlocking { app.container.trips.tagNames(restored.id) }.sorted())
    }

    @Test @Config(qualifiers = "+night") fun tripDetail_dark() {
        awaitTrips()
        rule.onAllNodesWithText("Home → MG Road").onFirst().performClick()
        await("Distance")
        shot("detail-dark-1")
        scrollTo("Elevation")
        shot("detail-dark-2")
        // The elevation chart sits under the speed chart.
        scrollTo("Lowest point")
        shot("detail-dark-elevation")
    }

    @Test fun insights_showsTotalsCalendarAndTags() {
        awaitTrips()
        rule.onNodeWithText("Insights").performClick()
        await("Per trip")
        shot("insights-light-1")
        // Every section follows the period: all time has every tag.
        rule.onNodeWithText("All").performClick()
        await("Since")
        scrollTo("By tag")
        shot("insights-light-2")
        scrollTo("Segments")
        shot("insights-light-3")
        // Step back a week, then a month.
        scrollTo("Week")
        rule.onNodeWithText("Week").performClick()
        rule.onNodeWithContentDescription("Earlier period").performClick()
        await("Last week")
        rule.onNodeWithText("Month").performClick()
        shot("insights-month")
    }

    @Test @Config(qualifiers = "+night") fun insights_dark() {
        awaitTrips()
        rule.onNodeWithText("Insights").performClick()
        await("Per trip")
        shot("insights-dark")
    }

    @Test fun settings_andRecordingHealth() {
        awaitTrips()
        rule.onNodeWithText("Settings").performClick()
        await("Places and privacy")
        shot("settings-light-1")
        rule.onNodeWithText("Backup").performClick()
        await("Delete all data")
        shot("settings-light-2")
        rule.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        rule.onNodeWithText("Recording").performClick()
        scrollTo("Recording health")
        rule.onNodeWithText("Recording health").performClick()
        await("Battery: unrestricted")
        shot("health-light")
        scrollTo("Share log")
        shot("health-activity")
    }

    @Test fun githubBackup_sendAndBring_andDeletionsToConfirm() {
        // Set as if connected (the phone's key store is not there in tests), with two trips deleted on another phone.
        app.getSharedPreferences("github-backup", android.content.Context.MODE_PRIVATE).edit()
            .putString("repo", "me/hejje-backup").putString("token", "sealed").putInt("pull", com.canis.hejje.data.PullFrequency.DAILY.ordinal)
            .putLong("at", System.currentTimeMillis() - 3_600_000).putBoolean("ok", true).putInt("count", 6)
            .putString("pending", """{"trips":{"t5":"MG Road → Nandi Hills","t6":"Nandi Hills → MG Road"}}""").commit()
        app.container.github.reload()
        awaitTrips()
        rule.onNodeWithText("Settings").performClick()
        await("Places and privacy")
        rule.onNodeWithText("Backup").performClick()
        await("GitHub backup")
        rule.onNodeWithText("GitHub backup").performClick()
        rule.onNodeWithText("Deleted on another phone").performScrollTo()
        await("2 items were deleted on another phone")
        shot("github-pending")
        rule.onNodeWithText("Bring changes from GitHub").performScrollTo()
        rule.onNodeWithText("Daily").assertExists()
        rule.onNodeWithText("Sync now").performScrollTo()
        shot("github-sync")
        rule.onNodeWithText("Send to GitHub").performClick()
        await("Monthly")
        shot("github-push-choices")
        app.getSharedPreferences("github-backup", android.content.Context.MODE_PRIVATE).edit().clear().commit()
        app.container.github.reload()
    }

    @Test fun settings_fuelColours_pickingAValueTurnsAutoAdjustOff() {
        runBlocking { app.container.settings.update { it.copy(obdEnabled = true, fuelLearned = true) } }
        awaitTrips()
        rule.onNodeWithText("Settings").performClick()
        // Each car has its own fuel colours, on its page in the Garage.
        await("Garage")
        rule.onNodeWithText("Garage").performClick()
        await("My car")
        rule.onNodeWithText("My car").performClick()
        scrollTo("Fuel colour red")
        // Auto-adjust is on: the values set by hand say when they apply.
        rule.onNodeWithText("25 km/L and better · when auto-adjust is off").assertIsDisplayed()
        rule.onNodeWithText("7 km/L and worse · when auto-adjust is off").assertIsDisplayed()
        shot("settings-fuel-colours")
        rule.onNodeWithText("Fuel colour green").performClick()
        await("25 km/L (default)")
        rule.onNodeWithText("30 km/L").performScrollTo().performClick()
        rule.waitUntil(5_000) { app.container.settings.data.value.car(1).fuelGreen == 30 }
        val s = app.container.settings.data.value.car(1)
        assertEquals(7, s.fuelRed)
        assertEquals(false, s.fuelLearned)
        rule.mainClock.advanceTimeBy(1_000)
        rule.onNodeWithText("30 km/L and better").assertIsDisplayed()
        shot("settings-fuel-colours-set")
    }

    @Test fun places_listAndEditor() {
        awaitTrips()
        rule.onNodeWithText("Settings").performClick()
        await("Places and privacy")
        rule.onNodeWithText("Places and privacy").performClick()
        await("Places")
        rule.onNodeWithText("Places").performClick()
        await("Name the places you drive to")
        shot("places")
        rule.onNodeWithText("Office").performClick()
        await("Tag trips that end here")
        shot("place-editor")
    }

    @Test fun stretch_comparesEveryDriveBetweenTwoPoints() {
        awaitTrips()
        rule.onNodeWithText("Insights").performClick()
        await("Per trip")
        // New segments start from the Segments section at the end of Insights.
        scrollTo("New segment")
        rule.onNodeWithText("New segment").performClick()
        await("Tap where the segment starts")
        rule.waitUntil(10_000) { rule.onAllNodesWithContentDescription("Map of the roads", substring = true).fetchSemanticsNodes().isNotEmpty() }
        rule.mainClock.advanceTimeBy(1_000)
        // Without the map engine (as in tests) the map is drawn on a canvas that frames the latest drives.
        val tracks = runBlocking { app.container.trips.tracks() }
        val at = mapPoint(tracks.take(15).flatMap { t -> t.segments.map { it.data.route } })
        val map = rule.onNodeWithContentDescription("Map of the roads", substring = true)
        // Every seeded drive starts with the same straight road: measure from 1 to 3 minutes into it.
        val r = tracks.last().segments.first().data.route
        val i1 = r.t.indexOfFirst { it >= 60 }
        val i2 = r.t.indexOfFirst { it >= 180 }
        map.performTouchInput { click(at(r.lat[i1], r.lon[i1])) }
        await("Now tap where it ends")
        map.performTouchInput { click(at(r.lat[i2], r.lon[i2])) }
        await("6 drives")
        rule.onNodeWithText("Typical").assertExists()
        rule.onNodeWithText("Vs straight line").assertExists()
        shot("stretch")
        // Save it; it is listed in Insights with its usual time.
        rule.onNodeWithContentDescription("Save segment").performClick()
        await("Hosur Road to office")
        rule.onNode(hasSetTextAction()).performTextInput("Gate to junction")
        rule.onNodeWithText("Save").performClick()
        rule.waitUntil(10_000) { runBlocking { app.container.db.roadSegments().all().any { it.name == "Gate to junction" } } }
        rule.waitUntil(10_000) { rule.onAllNodesWithContentDescription("Remove from saved", substring = true).fetchSemanticsNodes().isNotEmpty() }
        // Each drive opens that part of its trip, with the full set of stats.
        scrollTo("Each drive")
        rule.onAllNodesWithText(newestDay() + ",", substring = true).onFirst().performClick()
        await("Open the whole trip")
        shot("section")
        scrollTo("Route")
        shot("section-2")
    }

    @Test fun dashboard_whileRecording_isAnInstrumentCluster() = liveCluster("dashboard-live")

    @Test @Config(qualifiers = "+night") fun dashboard_whileRecording_dark() = liveCluster("dashboard-live-dark")

    /** The Trips card grows into the live cluster, and its trip odometer counts the drive straight away. */
    private fun liveCluster(name: String) {
        awaitTrips()
        val controller = app.container.controller
        app.container.food.showNext(NextStop("Café Coffee Day, Hosur Road Highway Outlet", "coffee", 4_200.0, 0.0))
        rule.runOnUiThread { controller.manualStart() }
        val sim = DriveSim(t = System.currentTimeMillis(), lat = 13.05, lon = 77.7).apply { heading = 10.0 }.drive(60, 15f)
            .apply { heading = 40.0 }.drive(60, 24f, turnPerSec = 0.4)
        rule.runOnUiThread { sim.points.forEach { controller.onLocation(it) } }
        fun trip() = rule.onAllNodesWithContentDescription("This trip, ", substring = true).fetchSemanticsNodes()
        rule.waitUntil(5_000) { trip().isNotEmpty() && !trip().first().config[androidx.compose.ui.semantics.SemanticsProperties.ContentDescription].first().contains(" 0 ") }
        val shown = trip().first().config[androidx.compose.ui.semantics.SemanticsProperties.ContentDescription].first()
        val km = shown.substringAfter("This trip, ").substringBefore(" ").toDouble()
        assertEquals(controller.live.value!!.distanceM / 1000, km, 0.1)
        rule.onNodeWithText("Café Coffee Day", substring = true).assertIsDisplayed()
        rule.waitForIdle()
        shot(name)
        rule.runOnUiThread { controller.manualStop() }
        app.container.food.showNext(null)
    }

    @Test fun insights_findsSegmentsInTheDrives_andStarringOneSavesIt() {
        awaitTrips()
        rule.onNodeWithText("Insights").performClick()
        await("Per trip")
        scrollTo("New segment")
        // Every seeded drive leaves Home on the same road: that stretch is found on the phone.
        rule.waitUntil(30_000) { rule.mainClock.advanceTimeBy(500); rule.onAllNodesWithText("Found in your drives").fetchSemanticsNodes().isNotEmpty() }
        scrollTo("Found in your drives")
        rule.onAllNodesWithText("Home", substring = true).onFirst().assertExists()
        shot("insights-found-segments")
        rule.onAllNodesWithText(" drives  ·  usually", substring = true).onFirst().performClick()
        await("Typical")
        shot("found-segment")
        rule.onNodeWithContentDescription("Save segment").performClick()
        await("Save segment")
        // The name is suggested from the places at its ends.
        val name = rule.onNode(hasSetTextAction()).fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.EditableText].text
        assertTrue("suggested name: $name", name.contains("Home"))
        rule.onNodeWithText("Save").performClick()
        rule.waitUntil(10_000) { runBlocking { app.container.db.roadSegments().all().any { it.name == name } } }
    }

    @Test fun tripSearch_ranksMatches_withTypos_andSaysWhy() {
        awaitTrips()
        rule.onNodeWithContentDescription("Search trips").performClick()
        // Before typing: the places driven to most.
        awaitAny("Places")
        shot("search-start")
        rule.onNode(hasSetTextAction()).performTextInput("nandi hils")
        awaitAny("2 trips")
        rule.onAllNodesWithText("Nandi Hills", substring = true).onFirst().assertExists()
        shot("search-typo")
        rule.onNode(hasSetTextAction()).performTextClearance()
        rule.onNode(hasSetTextAction()).performTextInput("cake")
        awaitAny("Note: Picked up the cake")
        shot("search-note")
        // Keyboard Search also looks on the map; there is no internet in tests, which it says plainly.
        rule.onNode(hasSetTextAction()).performImeAction()
        rule.waitUntil(20_000) { rule.mainClock.advanceTimeBy(300); rule.onAllNodesWithText("On the map").fetchSemanticsNodes().isNotEmpty() &&
            rule.onAllNodesWithText("Looking for", substring = true).fetchSemanticsNodes().isEmpty() }
        shot("search-map")
        // Filters work without typing: a distance range.
        rule.onNode(hasSetTextAction()).performTextClearance()
        rule.onNodeWithText("Any distance").performClick()
        rule.onAllNodesWithText("Under 5 km").onFirst().performClick()
        awaitAny("Under 5 km")
        shot("search-filter")
    }

    private fun awaitAny(text: String) {
        rule.waitUntil(10_000) { rule.mainClock.advanceTimeBy(200); rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun tripMenu_aPartAcrossAStopWithTheEngineOff_isFound() {
        awaitTrips()
        rule.onAllNodesWithText("Home → Indiranagar").onFirst().performClick()
        await("Distance")
        rule.onNodeWithContentDescription("More options").performClick()
        await("Select a segment")
        rule.onNodeWithText("Select a segment").performClick()
        await("Tap where the segment starts")
        rule.waitUntil(10_000) { rule.onAllNodesWithContentDescription("Map of the roads", substring = true).fetchSemanticsNodes().isNotEmpty() }
        rule.mainClock.advanceTimeBy(1_000)
        // This trip was recorded in two pieces, 25 minutes apart: start in the first, end in the second.
        val trip = runBlocking { app.container.trips.all().first { it.uuid == "t2" } }
        val segments = runBlocking { app.container.trips.segments(trip.id) }
        assertEquals(2, segments.size)
        val at = mapPoint(segments.map { it.data.route })
        val map = rule.onNodeWithContentDescription("Map of the roads", substring = true)
        val r1 = segments[0].data.route
        val r2 = segments[1].data.route
        val p = r1.t.indexOfFirst { it >= 700 }
        val q = r2.t.indexOfFirst { it >= 250 }
        map.performTouchInput { click(at(r1.lat[p], r1.lon[p])) }
        await("Now tap where it ends")
        map.performTouchInput { click(at(r2.lat[q], r2.lon[q])) }
        await("Show stats")
        shot("part-across-stop")
    }

    @Test fun tripMenu_statsForAPartPickedOnTheMap() {
        awaitTrips()
        rule.onAllNodesWithText("Home → Indiranagar").onFirst().performClick()
        await("Distance")
        rule.onNodeWithContentDescription("More options").performClick()
        await("Select a segment")
        rule.onNodeWithText("Select a segment").performClick()
        await("Tap where the segment starts")
        rule.waitUntil(10_000) { rule.onAllNodesWithContentDescription("Map of the roads", substring = true).fetchSemanticsNodes().isNotEmpty() }
        rule.mainClock.advanceTimeBy(1_000)
        val trip = runBlocking { app.container.trips.all().first { it.uuid == "t2" } }
        val segments = runBlocking { app.container.trips.segments(trip.id) }
        val at = mapPoint(segments.map { it.data.route })
        val map = rule.onNodeWithContentDescription("Map of the roads", substring = true)
        val r = segments.first().data.route
        val early = r.t.indexOfFirst { it >= 60 }
        val later = r.t.indexOfFirst { it >= 200 }
        // Tapped end first: the order does not matter within one trip.
        map.performTouchInput { click(at(r.lat[later], r.lon[later])) }
        await("Now tap where it ends")
        map.performTouchInput { click(at(r.lat[early], r.lon[early])) }
        await("Show stats")
        shot("part-picked")
        // Fine-tune: drag the start back as far as the slider goes (the part as long again before it, or 5 min, within the trip).
        rule.onNodeWithText("Drag either end", substring = true).assertExists()
        val before = rule.onAllNodesWithText(" – ", substring = true).fetchSemanticsNodes().first().config[androidx.compose.ui.semantics.SemanticsProperties.Text].first().text
        rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress)).onFirst().performSemanticsAction(SemanticsActions.SetProgress) { it(0f) }
        rule.mainClock.advanceTimeBy(1_000)
        val after = rule.onAllNodesWithText(" – ", substring = true).fetchSemanticsNodes().first().config[androidx.compose.ui.semantics.SemanticsProperties.Text].first().text
        assertTrue("start moved earlier: $before → $after", after.substringBefore(" –") < before.substringBefore(" –") || after.substringBefore(" –") == app.formatter().time(segments.first().start))
        shot("part-fine-tuned")
        // The same two points on every drive.
        rule.onNodeWithText("All drives", substring = true).performClick()
        // Every drive is searched off the main thread, a moment after the points settle.
        rule.waitUntil(60_000) { rule.mainClock.advanceTimeBy(500); rule.waitForIdle(); rule.onAllNodesWithText("Typical").fetchSemanticsNodes().isNotEmpty() }
        shot("segment-all-drives")
        scrollTo("Each drive")
        scrollTo("This drive")
        rule.onNodeWithText("This drive").performClick()
        await("Show stats")
        rule.onNodeWithText("Show stats").performClick()
        await("Open the whole trip")
        rule.onNodeWithText("Part of", substring = true).assertExists()
    }

    /**
     * Where a point is drawn on the plain map canvas (used when the map engine is unavailable, as
     * in tests), which frames [routes] the same way.
     */
    private fun mapPoint(routes: List<com.canis.hejje.domain.Route>): (Double, Double) -> Offset {
        val lats = routes.flatMap { it.lat.asList() }
        val lons = routes.flatMap { it.lon.asList() }
        val lat0 = (lats.min() + lats.max()) / 2
        val lon0 = (lons.min() + lons.max()) / 2
        val spanX = maxOf(1.0, Geo.x(lons.max(), lon0, lat0) - Geo.x(lons.min(), lon0, lat0))
        val spanY = maxOf(1.0, Geo.y(lats.max(), lat0) - Geo.y(lats.min(), lat0))
        val size = rule.onNodeWithContentDescription("Map of the roads", substring = true).fetchSemanticsNode().size
        val pad = with(rule.density) { 40.dp.toPx() }
        val scale = minOf((size.width - 2 * pad) / spanX, (size.height - 2 * pad) / spanY)
        return { lat, lon ->
            Offset((size.width / 2 + Geo.x(lon, lon0, lat0) * scale).toFloat(), (size.height / 2 - Geo.y(lat, lat0) * scale).toFloat())
        }
    }

    @Test fun backGesture_looksLikeAndroidsOwn() {
        awaitTrips()
        rule.onAllNodesWithText("Home → Indiranagar").onFirst().performClick()
        await("Distance")
        // Midway through the back swipe: the trip shrinks, with the list waiting behind it under a scrim.
        rule.runOnUiThread {
            val back = rule.activity.onBackPressedDispatcher
            back.dispatchOnBackStarted(BackEventCompat(0f, 900f, 0f, BackEventCompat.EDGE_LEFT))
            back.dispatchOnBackProgressed(BackEventCompat(160f, 900f, 0.22f, BackEventCompat.EDGE_LEFT))
        }
        rule.mainClock.advanceTimeBy(500)
        rule.waitForIdle()
        val bitmap = rule.onRoot().captureToImage().asAndroidBitmap()
        File("build/screens").apply { mkdirs() }.resolve("back-gesture.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        awaitTrips()
    }

    @Test fun parkedCar_offersNavigation() {
        awaitTrips()
        rule.onNodeWithText("Parked", substring = true).performClick()
        await("Navigate back")
        shot("parked-light")
    }
}

/** First launch: the permission guide is shown instead of the app. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-420dpi")
class OnboardingTest {
    @get:Rule(order = 0)
    val fresh = object : ExternalResource() {
        override fun before() {
            val app = ApplicationProvider.getApplicationContext<HejjeApp>()
            WorkManagerTestInitHelper.initializeTestWorkManager(app)
            // Settings are kept in one store for the whole test run, so start from a clean slate.
            runBlocking { app.container.settings.reset() }
        }
    }

    @get:Rule(order = 1)
    val rule = createAndroidComposeRule<MainActivity>()

    @Test fun firstLaunch_showsGuide_andCanBeSkippedThrough() {
        val dir = File("build/screens").apply { mkdirs() }
        fun await(text: String) {
            rule.mainClock.advanceTimeBy(1_500)
            rule.waitUntil(10_000) { rule.onAllNodesWithText(text, substring = true, ignoreCase = true).fetchSemanticsNodes().isNotEmpty() }
            rule.mainClock.advanceTimeBy(1_500)
            rule.waitForIdle()
        }
        fun shot(name: String) = File(dir, "$name.png").outputStream().use {
            rule.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        await("Every drive, recorded for you")
        shot("onboarding-1")
        rule.onNodeWithText("Get started").performClick()
        await("Allow location")
        shot("onboarding-2")
        // Skip every step; the app must still be usable without any permission.
        var guard = 0
        while (rule.onAllNodesWithText("This week").fetchSemanticsNodes().isEmpty() && guard++ < 12) {
            // The background-location notice Play reviews, shot so its wording can be checked.
            if (rule.onAllNodesWithText("Allow it all the time").fetchSemanticsNodes().isNotEmpty()) shot("onboarding-background")
            if (rule.onAllNodesWithText("Add your vehicle").fetchSemanticsNodes().isNotEmpty()) shot("onboarding-vehicle")
            if (rule.onAllNodesWithText("Start by motion").fetchSemanticsNodes().isNotEmpty()) shot("onboarding-motion")
            rule.mainClock.advanceTimeBy(600)
            rule.waitForIdle()
            val skip = listOf("Skip for now", "Not now", "Choose later", "Continue", "Open the app").firstOrNull { rule.onAllNodesWithText(it).fetchSemanticsNodes().isNotEmpty() }
            if (skip == null) break
            // On slower runners the screen transition can finish between checking and clicking.
            runCatching { rule.onAllNodesWithText(skip).onFirst().performClick() }
            rule.mainClock.advanceTimeBy(600)
            rule.waitForIdle()
        }
        await("This week")
        rule.waitUntil(10_000) { rule.onAllNodesWithText("No trips yet", substring = true).fetchSemanticsNodes().isNotEmpty() }
        shot("trips-empty")
    }
}
