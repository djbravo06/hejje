package com.canis.hejje.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import androidx.car.app.CarContext
import androidx.car.app.model.GridItem
import androidx.car.app.model.GridTemplate
import androidx.car.app.navigation.model.MapWithContentTemplate
import androidx.car.app.testing.TestCarContext
import androidx.car.app.versioning.CarAppApiLevels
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
import com.canis.hejje.auto.ClusterScreen
import com.canis.hejje.domain.DriveSim
import com.canis.hejje.domain.HejjeJson
import com.canis.hejje.obd.ObdProfile
import com.canis.hejje.obd.ObdStatus
import com.canis.hejje.obd.Pid
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * A whole drive with OBD on and an adapter saved, but the adapter never answers (switched off).
 * The real connection loop runs: there is no Bluetooth in tests, so every attempt fails, as it
 * would with the adapter off. Screens are saved under build/screens/no-adapter-*.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-420dpi")
class ObdNoAdapterTest {
    private val app: HejjeApp get() = ApplicationProvider.getApplicationContext()

    @get:Rule(order = 0)
    val seed = object : ExternalResource() {
        override fun before() {
            WorkManagerTestInitHelper.initializeTestWorkManager(app)
            val profile = ObdProfile("ELM327 v2.2", "6", listOf(Pid.STATUS, Pid.LOAD, Pid.COOLANT, Pid.RPM, Pid.SPEED, Pid.MAF, Pid.VOLTS), null, 12.6f, 6.4f, true)
            runBlocking {
                app.container.settings.update {
                    it.copy(
                        onboardingDone = true, placeLookup = false, carName = "My Car", carAddress = "00:11:22:33:44:55",
                        // The car (from the old single-car settings), whatever another test left behind.
                        vehiclesJson = null, lastVehicleId = com.canis.hejje.domain.Vehicle.FIRST_ID,
                        obdEnabled = true, obdAuto = true, obdAddress = "00:1D:A5:68:98:8B", obdName = "IOS-Vlink", obdTransport = "ble",
                        obdProfile = HejjeJson.encodeToString(ObdProfile.serializer(), profile), obdCheckedAt = System.currentTimeMillis(),
                    )
                }
            }
        }
    }

    @get:Rule(order = 1)
    val rule = createAndroidComposeRule<MainActivity>()

    private fun await(text: String) {
        rule.mainClock.advanceTimeBy(1_500)
        rule.waitUntil(15_000) { rule.onAllNodesWithText(text, substring = true, ignoreCase = true).fetchSemanticsNodes().isNotEmpty() }
        rule.mainClock.advanceTimeBy(1_500)
    }

    private fun shot(name: String) {
        rule.mainClock.advanceTimeBy(2_000)
        rule.waitForIdle()
        val dir = File("build/screens").apply { mkdirs() }
        File(dir, "no-adapter-$name.png").outputStream().use { rule.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun carScreen(): ClusterScreen {
        val car = TestCarContext.createCarContext(app).apply {
            CarContext::class.java.getDeclaredField("mCarAppApiLevel").apply { isAccessible = true }.setInt(this, CarAppApiLevels.LEVEL_7)
        }
        return ClusterScreen(car)
    }

    /** The real Android Auto template's four tiles, drawn as the car shows them (value over label). */
    private fun carTiles(name: String, screen: ClusterScreen) {
        repeat(20) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle(); Thread.sleep(50) }
        val template = screen.onGetTemplate() as MapWithContentTemplate
        val tiles = (template.contentTemplate as GridTemplate).singleList!!.items.map { it as GridItem }
        val bitmap = Bitmap.createBitmap(1000, 260, Bitmap.Config.ARGB_8888)
        val c = Canvas(bitmap).apply { drawColor(Color.rgb(18, 20, 24)) }
        val box = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(36, 39, 46) }
        val title = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 44f; textAlign = Paint.Align.CENTER; isFakeBoldText = true }
        val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(170, 174, 182); textSize = 28f; textAlign = Paint.Align.CENTER }
        tiles.forEachIndexed { i, t ->
            val x = 20f + i * 245f
            c.drawRoundRect(RectF(x, 30f, x + 225f, 230f), 24f, 24f, box)
            c.drawText(t.title.toString(), x + 112f, 135f, title)
            c.drawText(t.text.toString(), x + 112f, 185f, label)
        }
        File(File("build/screens"), "no-adapter-$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("car tiles ($name): " + tiles.joinToString { "${it.title} / ${it.text}" })
        // Never connected: the GPS tiles stay, no empty engine tiles.
        org.junit.Assert.assertEquals(listOf("Trip", "Avg speed", "Elevation", "Top speed"), tiles.map { it.text.toString() })
    }

    @Test fun handStartedDrive_searchesQuietly_andGoesOnWithoutObd() {
        await("This week")
        val controller = app.container.controller
        val obd = app.container.obd
        rule.runOnIdle { controller.manualStart() }
        rule.waitUntil(5_000) { obd.live.value.status == ObdStatus.CONNECTING }
        // Three tries (2 s apart), then nothing: no warning, the drive goes on with GPS.
        rule.waitUntil(20_000) { obd.live.value.status == ObdStatus.OFF }
        org.junit.Assert.assertEquals(0, rule.onAllNodesWithText("OBD adapter not found", substring = true).fetchSemanticsNodes().size)
        org.junit.Assert.assertTrue(controller.live.value != null)
        val notFound = runBlocking { app.container.log.recent() }.filter { it.kind == "OBD_NOT_FOUND" }
        org.junit.Assert.assertEquals(1, notFound.size)
        rule.runOnIdle { controller.manualStop() }
    }

    @Test fun wholeDrive_adapterNeverAnswers() {
        await("This week")
        val controller = app.container.controller
        val obd = app.container.obd
        val start = System.currentTimeMillis()
        // Started by the car's Bluetooth: the adapter is expected, so it keeps trying and says so.
        rule.runOnIdle { controller.carConnected("test", "00:11:22:33:44:55") }
        // A 100 s drive fed in real time, so the connection loop's real retries happen during it.
        val sim = DriveSim(t = start, lat = 13.05, lon = 77.7).apply { heading = 30.0 }
        sim.drive(25, 14f).drive(10, 9f, turnPerSec = 6.0).drive(30, 24f).idle(10).drive(20, 16f, turnPerSec = -2.0).drive(5, 0f, accel = 1.6f)
        var fed = 0
        fun driveUntil(secondsIn: Int) {
            while (System.currentTimeMillis() < start + secondsIn * 1000L) {
                val now = System.currentTimeMillis()
                val due = sim.points.drop(fed).takeWhile { it.t <= now }
                // Only between frames: changing the trips list mid-layout trips Compose's lazy list in tests.
                if (due.isNotEmpty()) rule.runOnIdle { due.forEach { controller.onLocation(it) } }
                fed += due.size
                rule.waitForIdle()
                Thread.sleep(200)
            }
        }

        driveUntil(6)
        rule.waitUntil(10_000) { obd.live.value.status == ObdStatus.LOST }
        await("OBD adapter not found")
        rule.onAllNodesWithText("is the adapter switched on", substring = true, useUnmergedTree = true).onFirst().assertExists()
        shot("1-drive-start")
        val screen = carScreen()
        driveUntil(12)
        carTiles("2-car-tiles", screen)

        driveUntil(60)
        shot("3-drive-later")
        println("attempt after 60 s: ${obd.live.value.attempt}")

        driveUntil(102)
        // The trip is saved while another screen is open: the trips list changing shape while it is
        // laid out (the first trip replacing "no trips yet") trips Compose's lazy list in tests.
        rule.onNodeWithText("Settings").performClick()
        await("Places and privacy")
        rule.runOnIdle { controller.manualStop() }
        rule.waitUntil(15_000) { obd.live.value.status == ObdStatus.OFF }
        rule.waitUntil(20_000) { runBlocking { app.container.db.trips().all().size } == 1 }
        rule.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }

        await("This week")
        rule.waitUntil(20_000) { rule.onAllNodesWithText("km", substring = true).fetchSemanticsNodes().size >= 2 }
        shot("4-trip-list")
        rule.onAllNodesWithText("Drive").onFirst().performClick()
        await("Distance")
        shot("5-detail-top")
        rule.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText("Vs straight line"))
        shot("6-detail-bottom")
        println("OBD section on detail: " + rule.onAllNodesWithText("Engine").fetchSemanticsNodes().isNotEmpty())

        rule.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        await("This week")
        rule.onNodeWithText("Settings").performClick()
        await("Places and privacy")
        rule.onNodeWithText("Recording").performClick()
        rule.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText("Recording health"))
        rule.onNodeWithText("Recording health").performClick()
        await("Battery")
        rule.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText("Share log"))
        shot("7-health-log")
        val lost = runBlocking { app.container.log.recent() }.count { it.kind == "OBD_LOST" }
        val notFound = runBlocking { app.container.log.recent() }.count { it.kind == "OBD_NOT_FOUND" }
        println("OBD log entries in ${(System.currentTimeMillis() - start) / 1000} s: not found $notFound, lost $lost")
        org.junit.Assert.assertEquals(1, notFound)
        org.junit.Assert.assertEquals(0, lost)
    }
}
