package com.canis.hejje.auto

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import androidx.car.app.CarContext
import androidx.car.app.model.Action
import androidx.car.app.model.ListTemplate
import androidx.car.app.navigation.model.MessageInfo
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.navigation.model.RoutingInfo
import androidx.car.app.testing.TestCarContext
import androidx.car.app.versioning.CarAppApiLevels
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.canis.hejje.HejjeApp
import com.canis.hejje.domain.DriveSim
import com.canis.hejje.obd.ObdSample
import com.canis.hejje.recording.LiveState
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CarMapTest {
    private val app: HejjeApp get() = ApplicationProvider.getApplicationContext()

    private fun car(level: Int = CarAppApiLevels.LEVEL_7) = TestCarContext.createCarContext(app).apply {
        CarContext::class.java.getDeclaredField("mCarAppApiLevel").apply { isAccessible = true }.setInt(this, level)
    }

    private fun idle() = repeat(10) { shadowOf(android.os.Looper.getMainLooper()).idle(); Thread.sleep(20) }

    @Test fun everySkin_isAValidStyle_withTheRouteAndPlaces() {
        for (skin in CarSkin.entries) for (dark in listOf(false, true)) for (threeD in listOf(false, true)) {
            val style = JSONObject(CarMapStyle.json(skin.colors(dark), threeD))
            val layers = (0 until style.getJSONArray("layers").length()).map { style.getJSONArray("layers").getJSONObject(it) }
            val ids = layers.map { it.getString("id") }
            assertEquals("${skin.key}: ids unique", ids.size, ids.toSet().size)
            for (id in listOf("route", "route-casing", "place-dot", CarMapStyle.PLACE_NAME, CarMapStyle.ROAD_QUERY, CarMapStyle.AREA_QUERY, "road-name")) {
                assertTrue("${skin.key} has $id", id in ids)
            }
            // The drive and the places draw over the roads; places last, so their names are never hidden.
            assertTrue(ids.indexOf("route") > ids.indexOf("motorway"))
            assertEquals(CarMapStyle.PLACE_NAME, ids.last())
            assertEquals(threeD, layers.single { it.getString("id") == "building" }.getString("type") == "fill-extrusion")
            val sources = style.getJSONObject("sources")
            assertTrue(sources.has(CarMapStyle.ROUTE) && sources.has(CarMapStyle.PLACES) && sources.has("ofm"))
            assertEquals(skin == CarSkin.TERRAIN, sources.has("dem"))
            assertEquals(skin == CarSkin.TERRAIN, "hills" in ids)
        }
        // The styles as files, to look at in a browser with real tiles (build/screens/car-styles).
        val out = File("build/screens/car-styles").apply { mkdirs() }
        for (skin in CarSkin.entries) for (dark in listOf(false, true)) File(out, "${skin.key}${if (dark) "-night" else ""}.json").writeText(CarMapStyle.json(skin.colors(dark), true))
        // Every style has a day and a night version, and follows the car.
        for (skin in CarSkin.entries) {
            assertFalse(skin.colors(false).dark)
            assertTrue(skin.colors(true).dark)
        }
        assertEquals(CarSkin.HEJJE, CarSkin.of("gone"))
        assertEquals(CarSkin.HEJJE, CarSkin.of("radar"))
        assertEquals(CarSkin.HEJJE, CarSkin.of("night"))
    }

    @Test fun nearestArea_prefersTheLocalName_thenTownThenCity() {
        val here = 12.9121 to 77.6446
        val areas = listOf(
            MapArea("HSR Layout", "suburb", 12.9116, 77.6474),
            MapArea("Bengaluru", "city", 12.9716, 77.5946),
            MapArea("Far suburb", "suburb", 13.1, 77.7),
        )
        assertEquals("HSR Layout", nearestArea(areas, here.first, here.second))
        assertEquals("Bengaluru", nearestArea(areas.filter { it.kind == "city" }, here.first, here.second))
        assertNull(nearestArea(listOf(MapArea("Mysuru", "city", 12.29, 76.64)), here.first, here.second))
    }

    @Test fun carSpeed_isThePhonesSmoothedSpeed_andBlankWithoutGps() {
        val now = 1_000_000L
        val fix = DriveSim(lat = 13.05, lon = 77.7).drive(2, 20f).points.last().copy(speed = 40f)
        val live = LiveState(startedAt = 0, manual = false, hasFix = true, lastFixAt = now - 1_000, last = fix, speed = 12f)
        assertEquals(12f, carSpeed(live, now))
        assertNull(carSpeed(live.copy(gap = true), now))
        assertNull(carSpeed(live.copy(hasFix = false), now))
        assertNull(carSpeed(live, now + 20_000))
    }

    @Test fun carScreen_isAFullMap_withStyleTurnAndMapButtons() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        val screen = CarMapScreen(car())
        idle()
        val t = screen.onGetTemplate() as NavigationTemplate
        val actions = t.actionStrip!!.actions
        assertEquals(4, actions.size)
        assertEquals("Style", actions[0].title.toString())
        assertEquals("Drive again", actions[1].title.toString())
        assertEquals("3D", actions[3].title.toString())
        val map = t.mapActionStrip!!.actions
        assertEquals(Action.TYPE_PAN, map[0].type)
        assertEquals(3, map.size) // pan, zoom in, zoom out; "back to the vehicle" only after panning
        // Older cars without map buttons still get the map and the two buttons.
        assertNull((CarMapScreen(car(CarAppApiLevels.LEVEL_1)).onGetTemplate() as NavigationTemplate).mapActionStrip)
    }

    @Test fun driveAgain_listsRecentTrips_andGuidanceGivesTurnsAndOffRoute() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        val sim = DriveSim(t = System.currentTimeMillis() - 3_600_000L)
        sim.drive(60, 14f).drive(8, 8f, turnPerSec = 11.0).drive(80, 14f).drive(5, 0f, accel = 2f)
        val seg = sim.segment()
        val id = runBlocking { app.container.trips.insertTrip("follow", listOf(seg), "", "Home", "Office", emptyList()) }

        val pick = DriveAgainScreen(car())
        idle()
        val list = pick.onGetTemplate() as ListTemplate
        assertEquals("Recent trips", list.sectionedLists.last().header.toString())
        assertEquals("Home → Office", (list.sectionedLists.last().itemList.items[0] as androidx.car.app.model.Row).title.toString())

        val scope = MainScope()
        val g = CarGuidance(car(), app.container, scope)
        g.voice = false
        var started = false
        g.start(id, false) { started = it }
        repeat(30) { if (!started) idle() }
        assertTrue(started)
        // At the start of the trip: the next turn, with the distance to it.
        val r = seg.data.route
        g.onFix(r.lat[1], r.lon[1], 10f)
        val info = g.navigationInfo()
        assertTrue("expected a turn, got $info", info is RoutingInfo)
        assertTrue(g.estimate() != null)
        // Far from the trip, twice: "off the trip", with the way back.
        g.onFix(r.lat[1] + 0.003, r.lon[1], 10f)
        g.onFix(r.lat[1] + 0.003, r.lon[1], 10f)
        assertTrue(g.navigationInfo() is MessageInfo)
        // Back on it: turns again.
        g.onFix(r.lat[2], r.lon[2], 10f)
        g.onFix(r.lat[2], r.lon[2], 10f)
        assertTrue(g.navigationInfo() is RoutingInfo)
        g.release()
        scope.cancel()
    }

    @Test fun navigateTo_followsADrivenTrip_postsTheNotification_andTestDrives() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        app.container.notifier.createChannels()
        val sim = DriveSim(t = System.currentTimeMillis() - 3_600_000L)
        sim.drive(60, 14f).drive(8, 8f, turnPerSec = 11.0).drive(80, 14f).drive(5, 0f, accel = 2f)
        val seg = sim.segment()
        runBlocking { app.container.trips.insertTrip("to-office", listOf(seg), "", "Home", "Office", emptyList()) }
        val r = seg.data.route
        val screen = CarMapScreen(car())
        idle()
        screen.navigateTo(android.content.Intent(CarContext.ACTION_NAVIGATE, android.net.Uri.parse("geo:${r.lat.last()},${r.lon.last()}")))
        repeat(30) { if (!screen.guidance.active) idle() }
        assertTrue(screen.guidance.active)
        val t = screen.onGetTemplate() as NavigationTemplate
        assertEquals("End", t.actionStrip!!.actions[0].title.toString())
        // Test drive: the trip drives itself, and the turn shows in an ongoing navigation notification.
        screen.simulate()
        repeat(40) { idle(); Thread.sleep(30) }
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(3))
        val nm = app.getSystemService(android.app.NotificationManager::class.java)
        val n = shadowOf(nm).allNotifications.single { it.channelId == "navigation" }
        assertEquals(android.app.Notification.CATEGORY_NAVIGATION, n.category)
        assertTrue(n.flags and android.app.Notification.FLAG_ONGOING_EVENT != 0)
        assertTrue(screen.guidance.progress != null)
        screen.guidance.release()
    }

    @Test fun navigateTo_somewhereNeverDriven_saysSo() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        val screen = CarMapScreen(car())
        idle()
        screen.navigateTo(android.content.Intent(CarContext.ACTION_NAVIGATE, android.net.Uri.parse("geo:0,0?q=Goa")))
        repeat(10) { idle() }
        assertFalse(screen.guidance.active)
        val top = screen.screenManager.top
        assertTrue("got $top", top is NoTripScreen)
        val m = (top as NoTripScreen).onGetTemplate() as androidx.car.app.model.MessageTemplate
        assertEquals("No trip to Goa yet", m.title.toString())
    }

    @Test fun mode3d_tiltsAndTurns_andResetViewFollowsAgain() {
        val m = CarMap(car())
        m.tilt = 40.0
        var saved = -1.0
        m.onTilt = { saved = it }
        m.adjust3d = true
        m.scroll(0f, -40f) // drag: tilts
        assertTrue("tilt changed: ${m.tilt}", m.tilt != 40.0)
        assertEquals(m.tilt, saved, 0.001)
        assertFalse(m.browsing)
        m.scroll(60f, 0f) // sideways: turns the map, so it stops following the heading
        assertTrue(m.browsing)
        m.adjust3d = false
        m.recenter()
        assertFalse(m.browsing)
        assertTrue(m.tilt in 0.0..60.0)
    }

    @Test fun zoom_staysWhereTheDriverLeavesIt_andIsKept() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        runBlocking { app.container.settings.update { it.copy(carZoom = 14f) } }
        val map = CarMap(app)
        val kept = ArrayList<Double>()
        map.onZoom = { kept += it }
        map.zoom = 14.0
        map.setFix(CarFix(12.91, 77.64, 30f, 25f, 0L)) // fast: the zoom does not change with speed
        assertEquals(14.0, map.zoom, 0.0)
        map.zoomBy(1.0); map.zoomBy(1.0)
        assertEquals(16.0, map.zoom, 0.0)
        map.scale(0f, 0f, 0.5f) // pinch out: one step back
        assertEquals(15.0, map.zoom, 1e-9)
        repeat(30) { map.zoomBy(1.0) }
        assertEquals(19.5, map.zoom, 0.0) // as close as the map goes
        assertEquals(listOf(15.0, 16.0, 15.0), kept.take(3))
        // The car screen starts at the kept zoom.
        CarMapScreen(car())
        idle()
        assertEquals(14f, app.container.settings.current.carZoom)
    }

    @Test fun styleScreen_listsEverySkin_andSavesTheChoice() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        runBlocking { app.container.settings.update { it.copy(carSkin = "sunset") } }
        val screen = CarSkinScreen(car())
        val list = (screen.onGetTemplate() as ListTemplate).singleList!!
        assertEquals(CarSkin.entries.size, list.items.size)
        assertEquals(CarSkin.entries.indexOf(CarSkin.SUNSET), list.selectedIndex)
        list.onSelectedDelegate!!.sendSelected(CarSkin.entries.indexOf(CarSkin.ATLAS), object : androidx.car.app.OnDoneCallback {})
        idle()
        assertEquals("atlas", app.container.settings.current.carSkin)
    }


    /** A plain stand-in for the map: the skin's ground, water, a road and the drive (MapLibre does not draw in tests). */
    private fun ground(c: Canvas, w: Int, h: Int, s: SkinColors) {
        c.drawColor(Color.parseColor(s.background))
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = Color.parseColor(s.water); c.drawCircle(w * .15f, h * .2f, h * .3f, p)
        p.strokeCap = Paint.Cap.ROUND
        p.color = Color.parseColor(s.roadMajor); p.strokeWidth = 34f; c.drawLine(w * .55f, h * 1f, w * .5f, 0f, p)
        p.color = Color.parseColor(s.route); p.strokeWidth = 16f; c.drawLine(w * .55f, h * 1f, w * .53f, h * .68f, p)
    }

    @Test fun overlay_fitsTheFreeArea_atEverySize() {
        val dir = File("build/screens").apply { mkdirs() }
        // Common car screens (px) and what the host leaves free, at their densities.
        val sizes = listOf(
            Triple("wide", Rect(0, 0, 1920, 720), 2f),
            Triple("standard", Rect(0, 0, 1280, 720), 1.5f),
            Triple("small", Rect(0, 0, 800, 480), 1f),
        )
        val cases = listOf(
            "day" to OverlayState(CarSkin.HEJJE.colors(false), "42", "km/h", "12.4 km · 24 min", null, false, "Hosur Road", "HSR Layout"),
            "neon-obd" to OverlayState(CarSkin.NEON.colors(true), "68", "km/h", "48.2 km · 1 h 05 min", "2,100 rpm", false,
                "Outer Ring Road", "Marathahalli"),
            "atlas-warn" to OverlayState(CarSkin.ATLAS.colors(false), "0", "km/h", "3.1 km · 9 min", "850 rpm", true,
                "Sarjapur Main Road", "Bellandur"),
            "parked" to OverlayState(CarSkin.HEJJE.colors(true), null, "km/h", "Not recording", null, false, null, "Koramangala",
                puckFresh = false),
            "long-names" to OverlayState(CarSkin.NEON.colors(true), "54", "km/h", "212.8 km · 3 h 41 min", null, false,
                "Bengaluru–Mysuru Access-Controlled Expressway", "Kumbalgodu Industrial Area"),
            "elevation-3d" to OverlayState(CarSkin.SUNSET.colors(false), "36", "km/h", "18.0 km · 41 min", null, false, "Kanakapura Road", "Thalaghattapura",
                alt = "▲ 912 m", hint = "Drag to tilt and turn the map"),
        )
        val boxes = HashMap<String, android.util.Size>()
        for ((size, full, d) in sizes) for ((name, base) in cases) {
            val w = full.width(); val h = full.height()
            // The host keeps the top-right buttons and the map buttons on the right.
            val free = Rect((12 * d).toInt(), (64 * d).toInt(), w - (76 * d).toInt(), h - (8 * d).toInt())
            val o = CarMapOverlay(app).apply { density = d; visible = free; record = mutableListOf() }
            o.state = base.copy(puck = PointF(w * .53f, h * .68f), puckAngle = 8f)
            val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = Canvas(bitmap)
            ground(c, w, h, base.colors)
            o.drawOn(c, w, h)
            File(dir, "auto-map-$size-$name.png").outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            if (size == "standard" && name == "neon-obd") {
                // The overlay alone, to lay over a real map render for the README.
                val clear = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                CarMapOverlay(app).apply { density = d; visible = free; state = base.copy(puck = PointF(w * .5f, h * .62f), puckAngle = 0f, road = "17th Cross Road", area = "HSR Layout") }
                    .drawOn(Canvas(clear), w, h)
                File(dir, "auto-map-overlay.png").outputStream().use { clear.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            val drawn = o.record!!
            val box = drawn.single { it.what == "box" }.rect
            // One fixed shape: the same box whatever it shows.
            val bs = android.util.Size(box.width().toInt(), box.height().toInt())
            assertEquals("$size $name: fixed box", boxes.getOrPut(size) { bs }, bs)
            val inside = RectF(free)
            drawn.singleOrNull { it.what == "hint" }?.let { hint ->
                assertTrue("$size $name: hint inside", inside.contains(hint.rect))
                assertFalse("$size $name: hint clear of the box", RectF.intersects(hint.rect, box))
            }
            assertTrue("$size $name: box inside the free area", inside.contains(box))
            drawn.filter { it.text && it.what != base.hint }.forEach { assertTrue("$size $name: '${it.what}' inside the box", RectF(box).apply { inset(-1f, -1f) }.contains(it.rect)) }
            drawn.singleOrNull { it.what == "pill" }?.let { pill ->
                assertTrue("$size $name: pill inside", inside.contains(pill.rect))
                assertFalse("$size $name: pill clear of the box", RectF.intersects(pill.rect, box))
            }
            // Readable at a glance: the speed at least 30 dp.
            drawn.filter { it.text && it.what == (base.speed ?: "–") }.forEach { assertTrue(it.size >= 30f * d) }
        }
    }
}
