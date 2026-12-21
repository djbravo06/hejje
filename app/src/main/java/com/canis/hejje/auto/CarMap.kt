package com.canis.hejje.auto

import android.app.Presentation
import android.content.Context
import android.graphics.Point
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.widget.FrameLayout
import androidx.car.app.SurfaceContainer
import com.canis.hejje.domain.Geo
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point as GeoPoint
import kotlin.math.ln

/** One of the user's places on the car map. */
internal data class CarPlace(val name: String, val lat: Double, val lon: Double)

/** Where the car map is centred: the vehicle, which way it points, and how fast it goes. */
internal data class CarFix(val lat: Double, val lon: Double, val heading: Float?, val speed: Float, val t: Long)

/**
 * The car map: a MapLibre map drawn on the Android Auto surface (through a virtual display), with
 * [overlay] on top. It follows the vehicle, heading-up and tilted by default or north-up, until the
 * driver pans; it then stays put until [recenter]. It also reads which road and area the car is on
 * from the map's own data, so no address lookups are needed.
 */
internal class CarMap(private val context: Context) {
    private var display: VirtualDisplay? = null
    private var presentation: Presentation? = null
    private var view: MapView? = null
    private var map: MapLibreMap? = null
    private var style: Style? = null
    private var styleKey: String? = null
    var overlay: CarMapOverlay? = null
        private set

    private var size = Point()
    private var visible: Rect? = null
    private var fix: CarFix? = null
    private var lastHeading = 0f
    private var route: List<Pair<Double, Double>> = emptyList()
    private var guide: List<Pair<Double, Double>> = emptyList()
    private var places: List<CarPlace> = emptyList()
    var northUp = false
        set(value) { field = value; follow(animate = true) }
    /** The driver moved the map: it stops following until [recenter]. */
    var browsing = false
        private set
    /** The zoom while following: only the driver changes it (buttons, pinch). */
    var zoom = DEFAULT_ZOOM
        set(value) { field = value.coerceIn(MIN_ZOOM, MAX_ZOOM) }
    /** Called when the driver changes [zoom], to keep it for next time. */
    var onZoom: ((Double) -> Unit)? = null
    /** The tilt while following heading-up, degrees: only the driver changes it (3D view). */
    var tilt = TILT
        set(value) { field = value.coerceIn(0.0, MAX_TILT) }
    var onTilt: ((Double) -> Unit)? = null
    /** Dragging adjusts the 3D view (up and down tilts, sideways turns) instead of moving the map. */
    var adjust3d = false

    /** The road and area under the vehicle, as last read from the map (each confirmed twice). */
    var road: String? = null
        private set
    var area: String? = null
        private set
    private var roadCandidate: String? = null
    private var areaReadAt = 0L
    /** Called on the main thread whenever [road], [area] or the vehicle's place on screen change. */
    var onChanged: (() -> Unit)? = null

    fun attach(container: SurfaceContainer) {
        val surface = container.surface ?: return
        detach()
        if (container.width <= 0 || container.height <= 0) return
        MapLibre.getInstance(context.applicationContext)
        size = Point(container.width, container.height)
        val dm = context.getSystemService(DisplayManager::class.java) ?: return
        val vd = dm.createVirtualDisplay(
            "HejjeCarMap", container.width, container.height, container.dpi, surface, DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY,
        ) ?: return
        display = vd
        val p = Presentation(context, vd.display)
        val options = MapLibreMapOptions.createFromAttributes(p.context)
            .textureMode(true).compassEnabled(false).logoEnabled(false).attributionEnabled(false)
        val mv = MapView(p.context, options)
        val top = CarMapOverlay(p.context).also { it.density = container.dpi / 160f; it.visible = visible }
        overlay = top
        val root = FrameLayout(p.context)
        root.addView(mv, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        root.addView(top, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        p.setContentView(root)
        runCatching { p.show() }.onFailure { detach(); return }
        presentation = p
        view = mv
        mv.onCreate(null)
        mv.onStart()
        mv.onResume()
        mv.addOnDidFinishRenderingFrameListener { _, _, _ -> onChanged?.invoke() }
        mv.getMapAsync { m ->
            map = m
            m.uiSettings.setAllGesturesEnabled(false)
            m.addOnCameraIdleListener { readPlace() }
            pending?.let { (key, json) -> load(key, json) }
            follow(animate = false)
        }
    }

    fun detach() {
        view?.let { runCatching { it.onPause(); it.onStop(); it.onDestroy() } }
        runCatching { presentation?.dismiss() }
        display?.release()
        view = null; map = null; style = null; styleKey = null; presentation = null; display = null; overlay = null
    }

    fun setVisibleArea(area: Rect) {
        visible = Rect(area)
        overlay?.visible = visible
        follow(animate = false)
    }

    private var pending: Pair<String, String>? = null

    /** Shows [skin]; [key] tells when it changed (skin, day or night, 3D). */
    fun setStyle(key: String, json: String) {
        pending = key to json
        if (key != styleKey) load(key, json)
    }

    private fun load(key: String, json: String) {
        val m = map ?: return
        styleKey = key
        m.setStyle(Style.Builder().fromJson(json)) { s ->
            style = s
            pushRoute()
            pushGuide()
            pushPlaces()
        }
    }

    fun setRoute(points: List<Pair<Double, Double>>) {
        route = points
        pushRoute()
    }

    /** The old trip being followed (empty: none). */
    fun setGuide(points: List<Pair<Double, Double>>) {
        guide = points
        pushGuide()
    }

    private fun pushGuide() {
        val src = style?.getSourceAs<GeoJsonSource>(CarMapStyle.GUIDE) ?: return
        val pts = guide.map { GeoPoint.fromLngLat(it.second, it.first) }
        src.setGeoJson(FeatureCollection.fromFeatures(if (pts.size >= 2) listOf(Feature.fromGeometry(LineString.fromLngLats(pts))) else emptyList()))
    }

    fun setPlaces(list: List<CarPlace>) {
        if (list == places) return
        places = list
        pushPlaces()
    }

    private fun pushRoute() {
        val src = style?.getSourceAs<GeoJsonSource>(CarMapStyle.ROUTE) ?: return
        val pts = route.map { GeoPoint.fromLngLat(it.second, it.first) }
        src.setGeoJson(FeatureCollection.fromFeatures(if (pts.size >= 2) listOf(Feature.fromGeometry(LineString.fromLngLats(pts))) else emptyList()))
    }

    private fun pushPlaces() {
        val src = style?.getSourceAs<GeoJsonSource>(CarMapStyle.PLACES) ?: return
        src.setGeoJson(FeatureCollection.fromFeatures(places.map { p ->
            Feature.fromGeometry(GeoPoint.fromLngLat(p.lon, p.lat)).also { it.addStringProperty("name", p.name) }
        }))
    }

    fun setFix(f: CarFix) {
        fix = f
        f.heading?.let { lastHeading = it }
        follow(animate = true)
    }

    fun zoomBy(steps: Double) {
        if (browsing) map?.easeCamera(CameraUpdateFactory.zoomBy(steps), 300)
        else { zoom += steps; onZoom?.invoke(zoom); follow(animate = true) }
    }

    fun scroll(dx: Float, dy: Float) {
        if (adjust3d) { view3d(map, dx, dy); return }
        val m = map ?: return
        browsing = true
        m.scrollBy(-dx, -dy)
    }

    /**
     * Tilts (drag up and down) and turns (drag sideways) the map. Tilting while following keeps
     * following at the new tilt (kept for next time); turning, or tilting north-up, frees the view
     * until [recenter].
     */
    private fun view3d(m: MapLibreMap?, dx: Float, dy: Float) {
        val d = overlay?.density ?: 1f
        val dTilt = dy / d * TILT_PER_DP
        val dTurn = -dx / d * TURN_PER_DP
        val turning = kotlin.math.abs(dx) > kotlin.math.abs(dy) * 1.5f
        if (!browsing && !northUp && !turning) {
            tilt += dTilt
            onTilt?.invoke(tilt)
            follow(animate = false)
            return
        }
        browsing = true
        val c = m?.cameraPosition ?: run { onChanged?.invoke(); return }
        val pos = CameraPosition.Builder(c)
            .tilt((c.tilt + if (turning) 0.0 else dTilt).coerceIn(0.0, MAX_TILT))
            .bearing(c.bearing + if (turning) dTurn else 0.0)
            .build()
        m.moveCamera(CameraUpdateFactory.newCameraPosition(pos))
        onChanged?.invoke()
    }

    fun scale(focusX: Float, focusY: Float, factor: Float) {
        if (factor <= 0f || !factor.isFinite()) return
        val steps = ln(factor.toDouble()) / ln(2.0)
        if (browsing) map?.moveCamera(CameraUpdateFactory.zoomBy(steps, Point(focusX.toInt(), focusY.toInt())))
        else { zoom += steps; onZoom?.invoke(zoom); follow(animate = false) }
    }

    fun recenter() {
        browsing = false
        follow(animate = true)
    }

    /** Moves the camera to the vehicle at the driver's [zoom], the vehicle low on screen when heading-up. */
    private fun follow(animate: Boolean) {
        val m = map ?: return
        val f = fix ?: return
        if (browsing) { onChanged?.invoke(); return }
        val v = visible ?: Rect(0, 0, size.x, size.y)
        // Heading-up: the vehicle about two thirds down the free area, so more of the road ahead shows.
        val ahead = if (northUp) 0.0 else v.height() * 0.32
        val pos = CameraPosition.Builder()
            .target(LatLng(f.lat, f.lon))
            .zoom(zoom)
            .bearing(if (northUp) 0.0 else lastHeading.toDouble())
            .tilt(if (northUp) 0.0 else tilt)
            .padding(v.left.toDouble(), v.top + ahead, (size.x - v.right).toDouble(), (size.y - v.bottom).toDouble())
            .build()
        val update = CameraUpdateFactory.newCameraPosition(pos)
        if (animate) m.easeCamera(update, EASE_MS, false) else m.moveCamera(update)
    }

    /** The vehicle on screen and which way its arrow points, or null before the map or a position. */
    fun puck(): Pair<PointF, Float>? {
        val m = map ?: return null
        val f = fix ?: return null
        val pt = m.projection.toScreenLocation(LatLng(f.lat, f.lon))
        return pt to (lastHeading - m.cameraPosition.bearing.toFloat())
    }

    /** Reads the road under the vehicle (kept until another one shows twice) and, every few seconds, the nearest area. */
    private fun readPlace() {
        val m = map ?: return
        val f = fix ?: return
        if (style == null) return
        val (pt, _) = puck() ?: return
        val r = 20f * (overlay?.density ?: 1f)
        val roads = runCatching { m.queryRenderedFeatures(RectF(pt.x - r, pt.y - r, pt.x + r, pt.y + r), CarMapStyle.ROAD_QUERY) }.getOrNull().orEmpty()
            .mapNotNull(::roadName).distinct()
        val next = when {
            road != null && road in roads -> road
            roads.isEmpty() -> null
            else -> roads.first()
        }
        var changed = false
        if (next != road) {
            if (next == roadCandidate || road == null) { road = next; changed = true } else roadCandidate = next
        } else roadCandidate = null
        if (f.t - areaReadAt >= AREA_EVERY_MS || area == null) {
            areaReadAt = f.t
            val v = visible ?: Rect(0, 0, size.x, size.y)
            val found = runCatching { m.queryRenderedFeatures(RectF(v), CarMapStyle.AREA_QUERY) }.getOrNull().orEmpty()
            val a = nearestArea(found.mapNotNull(::areaOf), f.lat, f.lon)
            if (a != area) { area = a; changed = true }
        }
        if (changed) onChanged?.invoke()
    }

    private fun roadName(f: Feature): String? =
        (f.getStringProperty("name:latin") ?: f.getStringProperty("name") ?: f.getStringProperty("ref"))?.trim()?.takeIf { it.isNotEmpty() }

    private fun areaOf(f: Feature): MapArea? {
        val p = f.geometry() as? GeoPoint ?: return null
        val name = (f.getStringProperty("name:latin") ?: f.getStringProperty("name"))?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return MapArea(name, f.getStringProperty("class").orEmpty(), p.latitude(), p.longitude())
    }

    private companion object {
        const val TILT = 50.0
        const val MAX_TILT = 60.0
        /** Degrees of tilt and turn per dp dragged in the 3D view. */
        const val TILT_PER_DP = 0.25
        const val TURN_PER_DP = 0.35
        const val DEFAULT_ZOOM = 16.5
        const val MIN_ZOOM = 4.0
        const val MAX_ZOOM = 19.5
        const val EASE_MS = 950
        const val AREA_EVERY_MS = 5_000L
    }
}

/** A named area the map knows (suburb, village, town, city) at its centre point. */
internal data class MapArea(val name: String, val kind: String, val lat: Double, val lon: Double)

/**
 * The area to name for a vehicle at [lat], [lon]: the nearest suburb or village within 3 km, else
 * the nearest town within 12 km, else the nearest city within 40 km; null when none is that close.
 */
internal fun nearestArea(areas: List<MapArea>, lat: Double, lon: Double): String? {
    fun near(kinds: Set<String>, withinM: Double) = areas.filter { it.kind in kinds }
        .map { it to Geo.distance(lat, lon, it.lat, it.lon) }
        .filter { it.second <= withinM }.minByOrNull { it.second }?.first?.name
    return near(setOf("suburb", "neighbourhood", "quarter", "village", "hamlet"), 3_000.0)
        ?: near(setOf("town"), 12_000.0)
        ?: near(setOf("city"), 40_000.0)
}
