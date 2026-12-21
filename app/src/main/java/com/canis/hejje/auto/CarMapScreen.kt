package com.canis.hejje.auto

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Rect
import android.content.Intent
import android.location.Location
import android.os.Looper
import androidx.car.app.AppManager
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarIcon
import androidx.car.app.model.Template
import androidx.car.app.navigation.NavigationManager
import androidx.car.app.navigation.NavigationManagerCallback
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.versioning.CarAppApiLevels
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.canis.hejje.HejjeApp
import com.canis.hejje.R
import com.canis.hejje.domain.VehicleKind
import com.canis.hejje.domain.nav.Destinations
import com.canis.hejje.domain.roads.RoadNet
import com.canis.hejje.domain.roads.TileKey
import com.canis.hejje.data.SettingsData
import com.canis.hejje.obd.ObdLive
import com.canis.hejje.obd.ObdStatus
import com.canis.hejje.recording.LiveState
import com.canis.hejje.recording.TraceState
import com.canis.hejje.ui.ObdFormat
import com.canis.hejje.ui.formatter
import com.canis.hejje.ui.trips.elapsed
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The Android Auto screen: Hejje's own map over the whole car screen. It follows the vehicle
 * (heading-up, or north-up), draws the drive so far and the user's places, and keeps a small box
 * at the bottom right with the speed, the drive and RPM or elevation. The buttons switch the map's
 * style and how it turns; the map buttons pan, zoom and return to the vehicle.
 */
internal class CarMapScreen(carContext: CarContext) : Screen(carContext), SurfaceCallback {
    private val container = (carContext.applicationContext as HejjeApp).container
    private val map = CarMap(carContext)
    private var now = Snapshot()
    private var lastFix: Location? = null
    private var zoomSave: Job? = null
    private var tiltSave: Job? = null
    internal val guidance = CarGuidance(carContext, container, lifecycleScope)
    private val roadLine = LiveRoadLine()
    private var roadJob: Job? = null
    private var arrivedAt = 0L
    /** The car asked for a simulated drive ("test drive"): guidance then drives itself along the trip. */
    private var autoDrive = false
    private var simJob: Job? = null

    private data class Snapshot(
        val live: LiveState? = null,
        val trace: TraceState = TraceState.EMPTY,
        val settings: SettingsData = SettingsData(),
        val obd: ObdLive = ObdLive(),
    )

    private val location = runCatching { LocationServices.getFusedLocationProviderClient(carContext) }.getOrNull()
    private val onLocation = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            if (simJob?.isActive == true) return
            result.lastLocation?.let(::onFix)
        }
    }

    init {
        carContext.getCarService(AppManager::class.java).setSurfaceCallback(this)
        // The host (or the user, from elsewhere) can end the guidance.
        runCatching {
            nav().setNavigationManagerCallback(object : NavigationManagerCallback {
                override fun onStopNavigation() = endGuidance()
                override fun onAutoDriveEnabled() {
                    autoDrive = true
                    if (guidance.active) simulate()
                }
            })
        }
        guidance.voice = container.settings.current.carVoice
        guidance.onChanged = {
            map.setGuide(guidance.line)
            if (guidance.active) runCatching { guidance.trip()?.let(nav()::updateTrip) }
            invalidate()
        }
        map.tilt = container.settings.current.carTilt.toDouble()
        map.onTilt = { t ->
            tiltSave?.cancel()
            tiltSave = lifecycleScope.launch { delay(800); container.settings.update { it.copy(carTilt = t.toFloat()) } }
        }
        map.onChanged = { refreshOverlay() }
        map.zoom = container.settings.current.carZoom.toDouble()
        // Kept for next time, a moment after the driver stops zooming.
        map.onZoom = { z ->
            zoomSave?.cancel()
            zoomSave = lifecycleScope.launch { delay(800); container.settings.update { it.copy(carZoom = z.toFloat()) } }
        }
        lifecycleScope.launch {
            combine(container.controller.live, container.controller.trace.state, container.settings.data, container.obd.live, ::Snapshot)
                .collect { s ->
                    val styleChanged = s.settings.carSkin != now.settings.carSkin || s.settings.car3d != now.settings.car3d
                    val turnChanged = s.settings.carNorthUp != now.settings.carNorthUp
                    val traceChanged = s.trace !== now.trace
                    val roadsChanged = s.settings.followRoads != now.settings.followRoads
                    now = s
                    if (roadsChanged) roadLine.reset()
                    if (styleChanged) applyStyle()
                    if (turnChanged) { map.northUp = s.settings.carNorthUp; invalidate() }
                    if (traceChanged) pushRoute()
                    refreshOverlay()
                }
        }
        lifecycleScope.launch {
            container.db.zones().observe().combine(container.settings.data) { zones, settings ->
                zones.filter { it.id !in settings.carHiddenPlaces }.map { CarPlace(it.name, it.lat, it.lon) }
            }.collect(map::setPlaces)
        }
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) = startLocation()
            override fun onStop(owner: LifecycleOwner) = stopLocation()
            override fun onDestroy(owner: LifecycleOwner) {
                if (guidance.active) runCatching { nav().navigationEnded() }
                guidance.release()
                map.detach()
            }
        })
        map.northUp = now.settings.carNorthUp
    }

    override fun onGetTemplate(): Template {
        val northUp = now.settings.carNorthUp
        val strip = ActionStrip.Builder()
        if (guidance.active) {
            strip.addAction(Action.Builder().setTitle(carContext.getString(R.string.car_end)).setOnClickListener { endGuidance() }.build())
            strip.addAction(Action.Builder().setIcon(icon(if (guidance.voice) R.drawable.ic_car_voice else R.drawable.ic_car_mute)).setOnClickListener {
                val on = !guidance.voice
                guidance.voice = on
                lifecycleScope.launch { container.settings.update { it.copy(carVoice = on) } }
                invalidate()
            }.build())
        } else {
            strip.addAction(Action.Builder().setTitle(carContext.getString(R.string.car_style)).setOnClickListener {
                screenManager.push(CarSkinScreen(carContext))
            }.build())
            strip.addAction(Action.Builder().setTitle(carContext.getString(R.string.car_drive_again)).setOnClickListener {
                screenManager.pushForResult(DriveAgainScreen(carContext)) { r -> (r as? FollowChoice)?.let(::startGuidance) }
            }.build())
        }
        strip.addAction(Action.Builder().setIcon(icon(if (northUp) R.drawable.ic_car_heading else R.drawable.ic_car_north)).setOnClickListener {
            lifecycleScope.launch { container.settings.update { it.copy(carNorthUp = !northUp) } }
        }.build())
        strip.addAction(Action.Builder().setTitle(carContext.getString(if (map.adjust3d) R.string.car_3d_done else R.string.car_3d)).setOnClickListener {
            map.adjust3d = !map.adjust3d
            refreshOverlay(); invalidate()
        }.build())
        val builder = NavigationTemplate.Builder().setActionStrip(strip.build())
        if (guidance.active) {
            guidance.navigationInfo()?.let(builder::setNavigationInfo)
            guidance.estimate()?.let(builder::setDestinationTravelEstimate)
        }
        if (carContext.carAppApiLevel >= CarAppApiLevels.LEVEL_2) {
            val mapStrip = ActionStrip.Builder().addAction(Action.PAN)
                .addAction(Action.Builder().setIcon(icon(R.drawable.ic_car_zoom_in)).setOnClickListener { map.zoomBy(1.0) }.build())
                .addAction(Action.Builder().setIcon(icon(R.drawable.ic_car_zoom_out)).setOnClickListener { map.zoomBy(-1.0) }.build())
            if (map.browsing || map.adjust3d) {
                // Reset view: back to following the vehicle, with the saved zoom and tilt.
                mapStrip.addAction(Action.Builder().setIcon(icon(R.drawable.ic_car_recenter)).setOnClickListener {
                    map.adjust3d = false
                    map.recenter(); refreshOverlay(); invalidate()
                }.build())
            }
            builder.setMapActionStrip(mapStrip.build())
        }
        return builder.build()
    }

    private fun nav() = carContext.getCarService(NavigationManager::class.java)

    private fun startGuidance(c: FollowChoice) {
        guidance.start(c.tripId, c.reversed) { ok ->
            if (!ok) return@start
            arrivedAt = 0L
            runCatching { nav().navigationStarted() }
            lastFix?.let { guidance.onFix(it.latitude, it.longitude, if (it.hasSpeed()) it.speed else 0f) }
            if (autoDrive) simulate()
            invalidate()
        }
    }

    /** Test drive: moves along the followed trip at its recorded pace, a fix a second. */
    internal fun simulate() {
        val r = guidance.route ?: return
        simJob?.cancel()
        simJob = lifecycleScope.launch {
            var along = 0.0
            while (guidance.active) {
                val ahead = (along + SIM_LOOK_M).coerceAtMost(r.length)
                val dt = r.timeAt(ahead) - r.timeAt(along)
                val v = if (ahead > along && dt > 0) ((ahead - along) / dt).coerceIn(SIM_MIN_MS, SIM_MAX_MS) else SIM_MIN_MS
                val (lat, lon) = r.latLonAt(along)
                onFix(
                    Location("test-drive").apply {
                        latitude = lat; longitude = lon; speed = v.toFloat(); time = System.currentTimeMillis()
                        if (ahead > along) bearing = r.bearing(along, ahead).toFloat()
                    },
                )
                delay(1000)
                along = (along + v).coerceAtMost(r.length)
            }
        }
    }

    /**
     * "Navigate to X" from Google Assistant, Gemini or another app: follows a trip the user drove to
     * X, or says there is none yet.
     */
    fun navigateTo(intent: Intent) {
        if (intent.action != CarContext.ACTION_NAVIGATE) return
        val wanted = Destinations.parse(intent.dataString) ?: return showNoTrip(null)
        lifecycleScope.launch {
            val places = container.db.zones().all().map { Destinations.Place(it.name, it.lat, it.lon, it.radiusM) }
            val trips = container.trips.all().filter { !it.passenger && it.distanceM >= MIN_FOLLOW_M }.map {
                Destinations.Candidate(it.id, it.startTime, it.startLat, it.startLon, it.endLat, it.endLon, it.startPlace, it.endPlace)
            }
            val here = lastFix?.let { it.latitude to it.longitude }
                ?: now.settings.parkedLat?.let { lat -> now.settings.parkedLon?.let { lat to it } }
            val choice = Destinations.pick(wanted, places, trips, here) ?: return@launch showNoTrip(wanted.query)
            screenManager.popToRoot()
            endGuidance()
            startGuidance(FollowChoice(choice.tripId, choice.reversed))
        }
    }

    private fun showNoTrip(name: String?) {
        screenManager.popToRoot()
        screenManager.push(NoTripScreen(carContext, name))
    }

    private fun endGuidance() {
        if (!guidance.active) return
        runCatching { nav().navigationEnded() }
        simJob?.cancel()
        guidance.stop()
        arrivedAt = 0L
        invalidate()
    }

    private fun icon(res: Int) = CarIcon.Builder(IconCompat.createWithResource(carContext, res)).build()

    fun onCarConfigurationChanged() {
        // Every style has a day and a night version; the car says which.
        applyStyle()
        refreshOverlay()
    }

    private fun colors() = CarSkin.of(now.settings.carSkin).colors(carContext.isDarkMode)

    private fun applyStyle() {
        val skin = CarSkin.of(now.settings.carSkin)
        val c = colors()
        map.setStyle("${skin.key}:${c.dark}:${now.settings.car3d}", CarMapStyle.json(c, now.settings.car3d))
    }

    /** The drive so far, on the roads when the map knows them; returns where the vehicle is on the road. */
    private fun pushRoute(): Pair<Double, Double>? {
        val t = now.trace
        if (now.live == null) { map.setRoute(emptyList()); roadLine.reset(); return null }
        // Up to where the vehicle is now, so the line reaches the arrow.
        val here = lastFix?.let { it.latitude to it.longitude }
        if (!now.settings.followRoads) {
            val pts = ArrayList<Pair<Double, Double>>(t.lat.size + 1)
            for (i in t.lat.indices) pts += t.lat[i] to t.lon[i]
            here?.let { pts += it }
            map.setRoute(pts)
            return null
        }
        val line = roadLine.update(t.lat, t.lon, here)
        map.setRoute(line.points)
        return line.onRoad
    }

    /** Keeps the road shapes around the vehicle loaded (from the phone's tile cache, or downloaded). */
    private fun loadRoads(lat: Double, lon: Double) {
        if (!now.settings.followRoads || roadJob?.isActive == true) return
        val want = roadLine.wanted(lat, lon)
        if (TileKey.of(lat, lon) in roadLine.keys && roadLine.keys.containsAll(want)) return
        val bicycle = now.settings.vehicle(vehicleId()).kind == VehicleKind.BICYCLE
        roadJob = lifecycleScope.launch {
            val net = runCatching {
                withContext(Dispatchers.IO) {
                    val tiles = container.roadTiles.get(want)
                    RoadNet.build(tiles, lat, lon, bicycle)
                }
            }.getOrNull() ?: return@launch
            roadLine.setNet(net, want)
            pushRoute()
        }
    }

    private fun startLocation() {
        val client = location ?: return
        if (ContextCompat.checkSelfPermission(carContext, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            fallbackCentre()
            return
        }
        try {
            client.lastLocation.addOnSuccessListener { it?.let(::onFix) ?: fallbackCentre() }
            client.requestLocationUpdates(LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 1000L).build(), onLocation, Looper.getMainLooper())
        } catch (_: SecurityException) {
            fallbackCentre()
        }
    }

    private fun stopLocation() {
        location?.removeLocationUpdates(onLocation)
    }

    /** No position yet: start where the vehicle was parked. */
    private fun fallbackCentre() {
        if (lastFix != null) return
        val s = now.settings
        val lat = s.parkedLat ?: return
        val lon = s.parkedLon ?: return
        map.setFix(CarFix(lat, lon, null, 0f, System.currentTimeMillis()))
    }

    private fun onFix(l: Location) {
        lastFix = l
        val speed = if (l.hasSpeed()) l.speed else 0f
        val heading = l.bearing.takeIf { l.hasBearing() && speed > 1.5f } ?: now.trace.heading
        loadRoads(l.latitude, l.longitude)
        // On a road the arrow sits on it, where the drive line ends.
        val onRoad = if (now.live != null) pushRoute() else null
        val (lat, lon) = onRoad ?: (l.latitude to l.longitude)
        map.setFix(CarFix(lat, lon, heading, speed, l.time))
        if (guidance.active) {
            guidance.onFix(l.latitude, l.longitude, speed)
            if (guidance.progress?.arrived == true) {
                if (arrivedAt == 0L) arrivedAt = l.time
                else if (l.time - arrivedAt >= ARRIVED_END_MS) endGuidance()
            }
        }
        refreshOverlay()
    }

    private fun vehicleId() = now.live?.vehicleId ?: now.settings.lastVehicleId

    private fun refreshOverlay() {
        val o = map.overlay ?: return
        val f = carContext.formatter(now.settings.miles)
        val time = System.currentTimeMillis()
        val live = now.live
        val fix = lastFix
        val speed = live?.let { carSpeed(it, time) }
            ?: fix?.takeIf { time - it.time <= FIX_FRESH_MS && it.hasSpeed() }?.speed
        val obdLive = live != null && now.obd.status == ObdStatus.LIVE
        val sample = now.obd.sample.takeIf { obdLive }
        val rpm = sample?.rpm?.takeIf { it.isFinite() && now.obd.reports.rpm }?.let(ObdFormat::rpm)
        val hot = sample?.coolant?.let { it.isFinite() && it >= HOT_C } == true
        val (pt, angle) = map.puck() ?: (null to 0f)
        o.state = OverlayState(
            colors = colors(),
            speed = speed?.let(f::speedValue),
            speedUnit = f.speedUnit,
            line = if (live != null) "${f.distance(live.distanceM)} · ${elapsed(time - live.startedAt)}" else carContext.getString(R.string.car_not_recording),
            rpm = rpm,
            alt = fix?.takeIf { it.hasAltitude() && time - it.time <= FIX_FRESH_MS }?.let { "▲ ${f.height(it.altitude.toFloat())}" },
            hint = if (map.adjust3d) carContext.getString(R.string.car_3d_hint) else null,
            warn = (obdLive && now.obd.mil) || hot,
            // While guiding, the car's own directions name the road.
            road = map.road.takeUnless { guidance.active },
            area = map.area.takeUnless { guidance.active },
            puck = pt,
            puckAngle = angle,
            puckFresh = fix != null && time - fix.time <= FIX_FRESH_MS,
        )
    }

    override fun onSurfaceAvailable(surfaceContainer: SurfaceContainer) {
        map.attach(surfaceContainer)
        applyStyle()
        map.northUp = now.settings.carNorthUp
        pushRoute()
        refreshOverlay()
    }

    override fun onVisibleAreaChanged(visibleArea: Rect) {
        map.setVisibleArea(visibleArea)
    }

    override fun onSurfaceDestroyed(surfaceContainer: SurfaceContainer) {
        map.detach()
    }

    override fun onScroll(distanceX: Float, distanceY: Float) {
        val was = map.browsing
        map.scroll(distanceX, distanceY)
        if (!was && map.browsing) invalidate()
    }

    override fun onScale(focusX: Float, focusY: Float, scaleFactor: Float) {
        map.scale(focusX, focusY, scaleFactor)
    }

    private companion object {
        const val HOT_C = 105f
        /** Test drive: pace from the trip, within these speeds (m/s), looking this far ahead. */
        const val SIM_MIN_MS = 4.0
        const val SIM_MAX_MS = 30.0
        const val SIM_LOOK_M = 30.0
        /** Shorter trips are not offered for following. */
        const val MIN_FOLLOW_M = 1_000.0
        /** Guidance ends this long after arriving. */
        const val ARRIVED_END_MS = 15_000L
    }
}

private const val FIX_FRESH_MS = 10_000L

/**
 * The speed the phone shows (GPS and motion sensors combined), or null while there is none to
 * trust: no recent fix, or GPS lost for too long to estimate one.
 */
internal fun carSpeed(live: LiveState, time: Long): Float? =
    live.speed.takeIf { live.hasFix && !live.gap && time - live.lastFixAt <= FIX_FRESH_MS && it.isFinite() && it >= 0f }
