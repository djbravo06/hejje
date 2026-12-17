package com.canis.hejje.auto

import android.graphics.Rect
import androidx.car.app.AppManager
import androidx.car.app.CarContext
import androidx.car.app.annotations.ExperimentalCarApi
import androidx.car.app.Screen
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import androidx.car.app.model.CarIcon
import androidx.car.app.model.GridItem
import androidx.car.app.model.GridTemplate
import androidx.car.app.model.Header
import androidx.car.app.model.ItemList
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.MapWithContentTemplate
import androidx.car.app.versioning.CarAppApiLevels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.canis.hejje.HejjeApp
import com.canis.hejje.R
import com.canis.hejje.data.SettingsData
import com.canis.hejje.data.db.RawPointEntity
import com.canis.hejje.domain.Formatter
import com.canis.hejje.data.CarPanel
import com.canis.hejje.obd.ObdLive
import com.canis.hejje.obd.ObdStatus
import com.canis.hejje.recording.LiveState
import com.canis.hejje.ui.ObdFormat
import com.canis.hejje.recording.TraceState
import com.canis.hejje.ui.formatter
import com.canis.hejje.ui.trips.elapsed
import com.canis.hejje.ui.trips.headingLabel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.floor

/**
 * Receives the Android Auto drawing surface and streams the live driving instruments: the compass
 * (or, with the OBD adapter on, an engine that moves with the car's readings) and the driving time
 * are drawn on the surface, which can update every frame. The slower trip figures are tiles in the
 * panel Android Auto draws beside it; the host refreshes that panel only every few seconds.
 */
internal class ClusterScreen(carContext: CarContext) : Screen(carContext), SurfaceCallback {
    private val container = (carContext.applicationContext as HejjeApp).container
    private val renderer = CarClusterRenderer(carContext)
    private var surface: SurfaceContainer? = null
    private var visible: Rect? = null
    private var now = Snapshot()
    private val wake = Channel<Unit>(Channel.CONFLATED)

    // What the drawing shows, eased towards the latest values a little every frame.
    private var turn = 0f
    private var turnKnown = false
    private var shownCard: CarCard? = null
    private val engine = EngineMotion()
    private val chamber = ChamberMotion()
    private var reading: ChamberReading? = null
    private var lastFrameNs = 0L
    private var drawNs = 0L

    // Top speed of the current drive (m/s), picked up from stored fixes when the car screen opens mid-drive.
    private var topStart: Long? = null
    private var topSpeed = 0f

    private data class Snapshot(
        val live: LiveState? = null,
        val trace: TraceState = TraceState.EMPTY,
        val settings: SettingsData = SettingsData(),
        val obd: ObdLive = ObdLive(),
    )

    init {
        carContext.getCarService(AppManager::class.java).setSurfaceCallback(this)
        lifecycleScope.launch {
            combine(container.controller.live, container.controller.trace.state, container.settings.data, container.obd.live, ::Snapshot)
                .collect { snapshot ->
                    val start = snapshot.live?.startedAt
                    if (start != topStart) {
                        topStart = start
                        // The smoothed speed stored with each fix; raw GPS only for fixes recorded without it.
                        topSpeed = if (start == null) 0f else recordedFixes(start).maxOfOrNull { usable(it.fSpeed ?: it.speed) } ?: 0f
                    }
                    snapshot.live?.let { carSpeed(it, System.currentTimeMillis()) }?.let { topSpeed = maxOf(topSpeed, it) }
                    now = snapshot
                    wake.trySend(Unit)
                }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                // Detailed polling only while the car screen is showing.
                try { drawLoop() } finally { container.obd.detail = false }
            }
        }
    }

    private suspend fun recordedFixes(start: Long): List<RawPointEntity> {
        val raw = container.db.raw()
        val session = raw.sessions().filter { (raw.lastTime(it) ?: Long.MIN_VALUE) >= start }.singleOrNull()
        return session?.let { raw.points(it) }.orEmpty()
    }

    private fun usable(speed: Float?): Float = speed?.takeIf { it.isFinite() && it >= 0f } ?: 0f

    private val f: Formatter get() = carContext.formatter(now.settings.miles)

    // Medium tiles (setItemSize) are marked experimental in Car App Library 1.7: hosts that do not
    // support them keep the small default, which is what every car showed before.
    @androidx.annotation.OptIn(markerClass = [ExperimentalCarApi::class])
    override fun onGetTemplate(): Template {
        val card = card(System.currentTimeMillis())
        shownCard = card
        // Trip and top speed, then two more (four tiles, labelled); with the adapter, up to four of the
        // car's own, only those it reports, filled up with GPS ones. Six tiles need three rows: without
        // their labels (the icon and unit say what each is) they fit the panel without scrolling.
        val average = Triple(CarTileIcons.average, card.average, card.averageLabel)
        val elevation = Triple(CarTileIcons.elevation, card.elevation, card.elevationLabel)
        val extra = if (!card.obd) listOf(average, elevation) else buildList {
            val r = card.reports
            if (r.fuel) add(Triple(CarTileIcons.fuel, card.fuel, card.fuelLabel))
            if (r.coolant) add(Triple(CarTileIcons.coolant, card.coolant, card.coolantLabel))
            if (r.idle) add(Triple(CarTileIcons.idle, card.idle, card.idleLabel))
            if (r.fuel) add(Triple(CarTileIcons.fuelUsed, card.fuelUsed, card.fuelUsedLabel))
            if (size < 4) add(average)
            if (size < 4) add(elevation)
        }
        val labelled = extra.size <= 2
        fun tile(icon: CarIcon, value: String, label: String) =
            GridItem.Builder().setImage(icon, GridItem.IMAGE_TYPE_ICON).setTitle(value).apply { if (labelled) setText(label) }.build()
        val tiles = ItemList.Builder().addItem(tile(CarTileIcons.trip, card.trip, card.tripLabel)).apply {
            extra.take(2).forEach { (icon, value, label) -> addItem(tile(icon, value, label)) }
            addItem(tile(CarTileIcons.top, card.top, card.topLabel))
            extra.drop(2).forEach { (icon, value, label) -> addItem(tile(icon, value, label)) }
        }.build()
        // While recording the tiles get the whole panel; otherwise a header says how to start.
        // Medium tiles make the rows taller, so three rows fill the panel instead of leaving a gap
        // under them; the icons are drawn smaller inside their box (see CarTileIcons) to keep their size.
        val newer = carContext.carAppApiLevel >= CarAppApiLevels.LEVEL_7
        val content = GridTemplate.Builder().setSingleList(tiles).apply {
            if (newer) setItemSize(GridTemplate.ITEM_SIZE_MEDIUM)
            if (now.live == null) setHeader(Header.Builder().setTitle(carContext.getString(R.string.car_start_on_phone)).build())
        }.build()
        return if (newer) {
            MapWithContentTemplate.Builder().setContentTemplate(content).build()
        } else {
            content
        }
    }

    /** What the trip card shows at [time]. */
    internal fun card(time: Long): CarCard {
        val live = now.live
        val f = f
        val odometer = live?.let { floor(it.distanceM / if (f.miles) 160.9344 else 100.0).toFloat() / 10f } ?: 0f
        val fix = currentFix(live, time)
        val elevation = fix?.alt?.takeIf { it.isFinite() }?.let(f::height) ?: "–"
        val top = topSpeed.takeIf { live != null && it > 0f }?.let(f::speed) ?: "–"
        val seconds = live?.let { (time - it.startedAt) / 1000.0 } ?: 0.0
        val average = live?.takeIf { seconds >= 60 && it.distanceM >= 100 }
            ?.let { f.speed((it.distanceM / seconds).toFloat()) } ?: "–"
        return CarCard(
            odometer = odometer,
            distanceUnit = f.distanceUnit,
            elevation = elevation,
            average = average,
            top = top,
            tripLabel = carContext.getString(R.string.car_trip),
            elevationLabel = carContext.getString(R.string.detail_elevation),
            averageLabel = carContext.getString(R.string.share_avg_speed),
            topLabel = carContext.getString(R.string.stat_max_speed),
            obd = obdShown(),
            // Estimates carry "≈" in the value itself, since the tiles have no label line for "(est.)".
            fuel = now.obd.let { ObdFormat.economy(it.tripEconomy, it.fuelUnit, f.miles) }.let(::approx),
            coolant = now.obd.sample?.coolant?.let(ObdFormat::temp) ?: "–",
            idle = elapsed(now.obd.tripIdleMs),
            fuelUsed = now.obd.let { ObdFormat.used(it.tripFuel, it.fuelUnit) }.let(::approx),
            fuelLabel = carContext.getString(R.string.obd_car_fuel),
            coolantLabel = carContext.getString(R.string.obd_live_coolant),
            idleLabel = carContext.getString(R.string.obd_car_idle),
            fuelUsedLabel = carContext.getString(R.string.obd_car_fuel_used),
            reports = now.obd.reports,
        )
    }

    /** The OBD tiles while a drive is recorded with the adapter on (also while it reconnects). */
    // The engine tiles only once the adapter has answered this drive; until then the GPS ones stay.
    private fun obdShown() = now.live != null && now.settings.obdEnabled && now.obd.status != ObdStatus.OFF && now.obd.connected

    private enum class Panel { COMPASS, ENGINE, CHAMBER }

    /**
     * What is drawn beside the tiles: with OBD on during a drive, the panel chosen in Settings (the
     * engine by default; the chamber only if the car reports what it needs), faded until the adapter
     * answers; otherwise the compass.
     */
    private fun panel(): Panel {
        if (now.live == null || !now.settings.obdEnabled || now.obd.status == ObdStatus.OFF) return Panel.COMPASS
        return when (CarPanel.of(now.settings.carPanel)) {
            CarPanel.AUTOMATIC, CarPanel.ENGINE -> Panel.ENGINE
            CarPanel.CHAMBER -> if (chamberSupported()) Panel.CHAMBER else Panel.ENGINE
            CarPanel.COMPASS -> Panel.COMPASS
        }
    }

    private var profileJson: String? = null
    private var profileSupports = false
    private fun chamberSupported(): Boolean {
        val json = now.settings.adapterFor(vehicleId())?.profile
        if (json != profileJson) {
            profileJson = json
            profileSupports = ChamberReading.supported(container.obd.profile(now.settings, vehicleId()), fuelType())
        }
        return profileSupports
    }

    /** The car driven (or used last): its adapter and engine settings. */
    private fun vehicleId() = now.live?.vehicleId ?: now.settings.lastVehicleId
    private fun car() = now.settings.car(vehicleId())
    private fun fuelType() = car().fuel

    private fun currentFix(live: LiveState?, time: Long) =
        live?.last?.takeIf { live.hasFix && time - it.t <= FIX_FRESH_MS }

    fun onCarConfigurationChanged() {
        wake.trySend(Unit)
    }

    override fun onSurfaceAvailable(surfaceContainer: SurfaceContainer) {
        surface = surfaceContainer
        wake.trySend(Unit)
    }

    override fun onVisibleAreaChanged(visibleArea: Rect) {
        visible = Rect(visibleArea)
        wake.trySend(Unit)
    }

    override fun onSurfaceDestroyed(surfaceContainer: SurfaceContainer) {
        container.obd.detail = false
        surface = null
        visible = null
    }

    /** Updates the trip card and draws while the compass is moving. */
    private suspend fun drawLoop() {
        var lastMetricSecond = Long.MIN_VALUE
        while (true) {
            val time = System.currentTimeMillis()
            if (time / 1000L != lastMetricSecond) {
                lastMetricSecond = time / 1000L
                if (card(time) != shownCard) invalidate()
            }
            val moving = step() or stepEngine()
            val started = System.nanoTime()
            draw(time)
            // Smoothest where the head unit keeps up; every other frame where drawing is slow.
            drawNs = (drawNs * 7 + (System.nanoTime() - started)) / 8
            when {
                moving -> delay(if (drawNs > SLOW_DRAW_NS) FRAME_MS else FAST_FRAME_MS)
                now.live != null ->
                    withTimeoutOrNull(1000L) { wake.receive() }
                else -> wake.receive()
            }
        }
    }

    /** Moves the engine or chamber on to now; true while it needs more frames. */
    private fun stepEngine(): Boolean {
        val t = System.nanoTime()
        val dt = if (lastFrameNs == 0L) 0f else (t - lastFrameNs) / 1e9f
        lastFrameNs = t
        val panel = panel()
        // Air flow, oxygen and fuel status are polled quickly only while the chamber is on screen.
        container.obd.detail = panel == Panel.CHAMBER
        val sample = now.obd.sample?.takeIf { now.obd.status == ObdStatus.LIVE }
        return when (panel) {
            Panel.COMPASS -> false
            Panel.ENGINE -> { engine.step(dt, sample, car().cylinders, now.obd.mil, car().maxRpm); engine.animating }
            Panel.CHAMBER -> {
                reading = sample?.let { ChamberReading.of(it, fuelType(), car().engineCc, car().cylinders) }
                chamber.step(dt, reading)
                // The engine runs too: it stands in where the screen is too small to read the chamber.
                engine.step(dt, sample, car().cylinders, now.obd.mil, car().maxRpm)
                chamber.animating || engine.animating
            }
        }
    }

    /** Eases the compass towards the latest heading; true while still moving. */
    private fun step(): Boolean {
        val heading = now.trace.heading
        if (heading != null) {
            if (!turnKnown) { turn = heading; turnKnown = true }
            val delta = ((heading - turn) % 360f + 540f) % 360f - 180f
            turn = if (abs(delta) < 0.3f) heading else (turn + delta * 0.18f + 360f) % 360f
        } else turnKnown = false
        return heading != null && turn != heading
    }

    private fun draw(time: Long) {
        val sc = surface ?: return
        val s = sc.surface?.takeIf { it.isValid } ?: return
        val area = visible ?: Rect(0, 0, sc.width, sc.height)
        if (area.width() <= 0 || area.height() <= 0) return
        val live = now.live
        val panel = panel()
        val withPanel = panel != Panel.COMPASS
        val frame = CarFrame(
            turn = turn,
            heading = headingLabel(now.trace.heading),
            trace = now.trace,
            here = live?.last,
            dark = carContext.isDarkMode,
            // Speed and rpm are on the car's own instruments: only the driving time here.
            readout = live?.let { elapsed(time - it.startedAt) }.orEmpty(),
            engine = engine.takeIf { panel == Panel.ENGINE || panel == Panel.CHAMBER },
            cylinders = car().cylinders,
            readoutLabel = if (withPanel) carContext.getString(R.string.car_driving).uppercase() else "",
            // It answered earlier this drive: it dropped, and is being reconnected.
            waiting = if (!withPanel) "" else carContext.getString(if (now.obd.connected) R.string.obd_car_reconnecting else R.string.obd_car_waiting),
            chamber = chamber.takeIf { panel == Panel.CHAMBER },
            reading = reading.takeIf { panel == Panel.CHAMBER },
        )
        val canvas = runCatching { s.lockHardwareCanvas() }.getOrNull() ?: return
        try {
            renderer.draw(canvas, sc.width, sc.height, area, sc.dpi / 160f, frame)
        } finally {
            s.unlockCanvasAndPost(canvas)
        }
    }

    private companion object {
        const val FRAME_MS = 33L
        const val FAST_FRAME_MS = 16L
        const val SLOW_DRAW_NS = 9_000_000L
    }
}

private const val FIX_FRESH_MS = 10_000L

/** "≈ 11.2 km/L"; a dash stays a dash. */
internal fun approx(value: String): String = if (value == "–") value else "≈ $value"

/**
 * The speed the phone shows (GPS and motion sensors combined), or null while there is none to
 * trust: no recent fix, or GPS lost for too long to estimate one.
 */
internal fun carSpeed(live: LiveState, time: Long): Float? =
    live.speed.takeIf { live.hasFix && !live.gap && time - live.lastFixAt <= FIX_FRESH_MS && it.isFinite() && it >= 0f }
