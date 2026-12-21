package com.canis.hejje.domain

import kotlinx.serialization.Serializable

/** One GPS fix as it arrives from the phone. Missing values are NaN. */
data class RawPoint(
    val t: Long,
    val lat: Double,
    val lon: Double,
    val alt: Float = Float.NaN,
    val speed: Float = Float.NaN,
    val acc: Float = Float.NaN,
    val pressure: Float = Float.NaN,
    val speedAcc: Float = Float.NaN,
    /** Phone-sensor summary since the previous fix (m/s²; NaN when the phone was not settled). */
    val sLon: Float = Float.NaN,
    val sMin: Float = Float.NaN,
    val sMax: Float = Float.NaN,
    val sLat: Float = Float.NaN,
    /** Direction of travel from GPS, degrees from north (live only; not stored). */
    val bearing: Float = Float.NaN,
    /** Fused speed at this fix (m/s), metres since the previous fix (NaN across a gap), and [MotionState] ordinal (-1: none). */
    val fSpeed: Float = Float.NaN,
    val fDist: Float = Float.NaN,
    val fState: Int = -1,
)

/** Simplified route line. [t] is seconds from the segment start, [v] is speed in m/s. */
@Serializable
class Route(val lat: DoubleArray, val lon: DoubleArray, val t: IntArray, val v: FloatArray) {
    val size: Int get() = lat.size

    /** Fractional index of the position at [tSec] (linear interpolation between points). */
    fun indexAt(tSec: Float): Float {
        if (size == 0) return 0f
        if (tSec <= t[0]) return 0f
        if (tSec >= t[size - 1]) return (size - 1).toFloat()
        var lo = 0
        var hi = size - 1
        while (hi - lo > 1) {
            val mid = (lo + hi) / 2
            if (t[mid] <= tSec) lo = mid else hi = mid
        }
        val span = (t[hi] - t[lo]).coerceAtLeast(1)
        return lo + (tSec - t[lo]) / span
    }

    fun latAt(index: Float): Double = lerp(lat, index)
    fun lonAt(index: Float): Double = lerp(lon, index)

    private fun lerp(a: DoubleArray, index: Float): Double {
        if (a.isEmpty()) return 0.0
        val i = index.toInt().coerceIn(0, a.size - 1)
        val j = (i + 1).coerceAtMost(a.size - 1)
        val f = (index - i).coerceIn(0f, 1f)
        return a[i] + (a[j] - a[i]) * f
    }

    companion object {
        val EMPTY = Route(DoubleArray(0), DoubleArray(0), IntArray(0), FloatArray(0))
    }
}

/**
 * Fixed-interval summary of a segment. Every statistic is recomputed from this, so edits
 * (trim, split, merge) stay exact without keeping the raw GPS points.
 * Per window: metres driven, milliseconds moving, top speed, altitude (NaN if unknown) and
 * the sum of squared acceleration x seconds (for the smoothness score).
 */
@Serializable
class Profile(
    val stepMs: Int,
    val dist: FloatArray,
    val moving: IntArray,
    val vmax: FloatArray,
    val alt: FloatArray,
    val a2: FloatArray,
    /** Per window: ms measured by the phone's sensors (empty for trips without sensor data). */
    val sensorMs: IntArray = IntArray(0),
    /** Per window: mean forward acceleration from the sensors, m/s². */
    val sacc: FloatArray = FloatArray(0),
    /** Per window: peak sideways acceleration from the sensors, m/s². */
    val lat: FloatArray = FloatArray(0),
) {
    val size: Int get() = dist.size
    val hasSensors: Boolean get() = sensorMs.size == dist.size && dist.isNotEmpty()

    /** Whether window [i] was measured by the sensors for most of the time the car moved. */
    fun sensed(i: Int): Boolean = hasSensors && moving[i] > 0 && sensorMs[i] >= moving[i] * 0.8f

    /** Average moving speed in window [i], m/s. */
    fun speed(i: Int): Float = if (moving[i] > 0) dist[i] / (moving[i] / 1000f) else 0f
}

@Serializable
data class DriveEvent(val brake: Boolean, val tMs: Int, val lat: Double, val lon: Double, val peak: Float)

@Serializable
class SegmentData(
    val route: Route,
    val profile: Profile,
    val events: List<DriveEvent> = emptyList(),
    val baro: Boolean = false,
    /** The car's own data (OBD adapter), on the profile's windows; null when none was recorded. */
    val obd: com.canis.hejje.obd.ObdTrack? = null,
    /** Approximate lean in the harder turns, degrees, from GPS ([LeanAngle]); null when not enough turning. */
    val lean: Float? = null,
    /** Recording began after the drive set off (started by motion): what was not recorded. Null: it began at the start. */
    val startGap: StartGap? = null,
    /**
     * The route and distances follow the roads ([com.canis.hejje.domain.roads.RoadSnap]): what the
     * GPS recorded is kept here. Null: not matched to the roads (yet).
     */
    val roads: RoadFit? = null,
) {
    fun copy(route: Route = this.route, profile: Profile = this.profile, roads: RoadFit? = this.roads) =
        SegmentData(route, profile, events, baro, obd, lean, startGap, roads)
}

/**
 * How a segment was matched to the roads: algorithm [ver], the share of its distance on roads,
 * and the GPS route and per-window distances it had before (null: unchanged by the matching).
 */
@Serializable
class RoadFit(val ver: Int, val share: Float, val gpsRoute: Route? = null, val gpsDist: FloatArray? = null)

/** One continuous recording (Bluetooth connect to disconnect). Times are epoch milliseconds. */
class Segment(val start: Long, val end: Long, val data: SegmentData) {
    val durationMs: Long get() = end - start
}

data class Stop(val start: Long, val durationMs: Long, val lat: Double, val lon: Double, val parked: Boolean)

data class TripStats(
    val start: Long,
    val end: Long,
    val distanceM: Double,
    val movingMs: Long,
    val idleMs: Long,
    val stoppedMs: Long,
    val maxSpeed: Float,
    val stops: List<Stop>,
    val elevGain: Float,
    val elevLoss: Float,
    val altMin: Float,
    val altMax: Float,
    val hardBrakes: Int,
    val hardAccels: Int,
    /** The hardest braking and the hardest acceleration, in g; NaN when there were none. */
    val hardestBrakeG: Float = Float.NaN,
    val hardestAccelG: Float = Float.NaN,
    /** Fluidity, 0-100 (stored under its earlier name). */
    val smoothness: Int,
    val bandsMs: LongArray,
    /** Cruising speed, m/s: the speed held for the most time while moving (NaN when too little driving). */
    val cruising: Float = Float.NaN,
    val nightShare: Float,
    /** Typical peak sideways acceleration in turns, m/s²; NaN without enough sensor data. */
    val cornering: Float = Float.NaN,
    /** Share of the driving time measured with the phone's sensors, 0-1. */
    val sensorShare: Float = 0f,
    /** How directly and how twistily the route went. */
    val shape: RouteShape = RouteShape.NONE,
    /** Two-wheelers: approximate lean in the harder turns, degrees (NaN when unknown or not a two-wheeler). */
    val lean: Float = Float.NaN,
    /** What the stats were worked out for. */
    val kind: VehicleKind = VehicleKind.CAR,
) {
    val totalMs: Long get() = end - start
    val avgMovingSpeed: Float get() = if (movingMs > 0) (distanceM / (movingMs / 1000.0)).toFloat() else 0f
    val stopMs: Long get() = stops.sumOf { it.durationMs }
}

data class Zone(val lat: Double, val lon: Double, val radiusM: Double)
