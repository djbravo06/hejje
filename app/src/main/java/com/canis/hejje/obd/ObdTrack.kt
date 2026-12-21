package com.canis.hejje.obd

import com.canis.hejje.domain.Profile
import com.canis.hejje.domain.Segment
import kotlinx.serialization.Serializable
import kotlin.math.max
import kotlin.math.roundToInt

/** What the car burns. [unit] is what fuel amounts are counted in. */
enum class FuelType(val afr: Float, val gramsPerUnit: Float, val unit: String) {
    PETROL(14.7f, 745f, "L"),
    DIESEL(14.5f, 832f, "L"),
    CNG(17.2f, 1000f, "kg"),
}

/** Fuel flow estimates from what the car reports. */
object ObdFuel {
    /** Volumetric efficiency assumed when the car has no air flow sensor. */
    const val VE = 0.85f

    /**
     * Fuel flow in [FuelType.unit] per hour, or NaN. In order of trust: the engine's own fuel rate
     * (PID 5E), the air flow sensor ÷ air-fuel ratio, or air flow worked out from manifold pressure,
     * intake temperature, RPM and the engine size ("speed-density"). Diesel runs lean, more so at
     * light load, so its ratio is widened by load.
     */
    fun perHour(s: ObdSample, fuel: FuelType, engineCc: Int): Float {
        if (!s.rpm.isNaN() && s.rpm < ENGINE_ON_RPM) return 0f
        if (!s.fuelRate.isNaN() && fuel != FuelType.CNG) return s.fuelRate
        val air = airGs(s, engineCc)
        if (air.isNaN()) return Float.NaN
        val lambda = if (fuel == FuelType.DIESEL) 1f + 2.5f * (1f - ((if (s.load.isNaN()) 50f else s.load) / 100f).coerceIn(0f, 1f)) else 1f
        return air / (fuel.afr * lambda) / fuel.gramsPerUnit * 3600f
    }

    /**
     * Air into the engine, g/s: the air flow sensor's reading, or else worked out from manifold
     * pressure, intake temperature, rpm and engine size (an estimate). NaN if neither is reported.
     */
    fun airGs(s: ObdSample, engineCc: Int): Float = when {
        !s.maf.isNaN() -> s.maf
        !s.map.isNaN() && !s.iat.isNaN() && !s.rpm.isNaN() && engineCc > 0 ->
            (s.map * 1000f / (287.05f * (s.iat + 273.15f))) * (engineCc / 1e6f) * VE * (s.rpm / 120f) * 1000f
        else -> Float.NaN
    }

    const val ENGINE_ON_RPM = 300f
}

/**
 * The car's side of one segment, on the same windows as its [com.canis.hejje.domain.Profile], so
 * trims and splits cut both at the same place. Empty arrays mean no OBD data at all.
 * Per window: ms with fresh OBD readings, mean RPM with the engine on, peak RPM, mean RPM while
 * moving and ms moving (by wheel speed), ms idling with the engine on, fuel used and of that while
 * idling (thousandths of the fuel's unit), peak coolant °C, last battery voltage, mean OBD speed.
 */
@Serializable
class ObdTrack(
    val covered: IntArray = IntArray(0),
    val rpm: FloatArray = FloatArray(0),
    val rpmMax: FloatArray = FloatArray(0),
    val rpmMoving: FloatArray = FloatArray(0),
    val movingMs: IntArray = IntArray(0),
    val idleMs: IntArray = IntArray(0),
    val fuel: FloatArray = FloatArray(0),
    val idleFuel: FloatArray = FloatArray(0),
    val coolant: FloatArray = FloatArray(0),
    val volts: FloatArray = FloatArray(0),
    val speed: FloatArray = FloatArray(0),
    /** First coolant reading of the segment (for warm-up), NaN if none. */
    val coolantStart: Float = Float.NaN,
    /** First battery voltage of the segment (before the engine charges it), NaN if none. */
    val voltStart: Float = Float.NaN,
    val fuelUnit: String = "L",
    /** Fuel could be estimated (some way of reading air or fuel flow). */
    val hasFuel: Boolean = false,
    val mil: Boolean = false,
    val codes: List<String> = emptyList(),
    /**
     * The engine's mood most of each window ([com.canis.hejje.engine.Lane] ordinal, -1 none), worked
     * out from every reading as the trip was saved. Empty for trips saved before 1.36.0.
     */
    val lane: ByteArray = ByteArray(0),
    /** Ms in each window the engine was labouring (a gear too high). Empty before 1.36.0. */
    val lugMs: IntArray = IntArray(0),
    /** The car reported engine load, without which labouring can't be told. */
    val hasLoad: Boolean = false,
) {
    val size: Int get() = covered.size

    /** The engine's moods were kept for every window. */
    val hasMoods: Boolean get() = lane.size == size && lugMs.size == size && size > 0

    fun slice(from: Int, to: Int): ObdTrack = ObdTrack(
        covered.copyOfRange(from, to), rpm.copyOfRange(from, to), rpmMax.copyOfRange(from, to), rpmMoving.copyOfRange(from, to),
        movingMs.copyOfRange(from, to), idleMs.copyOfRange(from, to), fuel.copyOfRange(from, to), idleFuel.copyOfRange(from, to),
        coolant.copyOfRange(from, to), volts.copyOfRange(from, to), speed.copyOfRange(from, to),
        if (from == 0) coolantStart else coolant.drop(from).firstOrNull { !it.isNaN() } ?: Float.NaN,
        if (from == 0) voltStart else volts.drop(from).firstOrNull { !it.isNaN() } ?: Float.NaN,
        fuelUnit, hasFuel, mil, codes,
        if (hasMoods) lane.copyOfRange(from, to) else ByteArray(0),
        if (hasMoods) lugMs.copyOfRange(from, to) else IntArray(0),
        hasLoad,
    )

    /**
     * Distance per unit of fuel around each window (it and [around] windows either side), for
     * colouring the route: only windows the adapter saw for most of their time count, and NaN
     * where they cover under 50 m (stopped) or no fuel could be worked out.
     */
    fun economyAround(profile: Profile, around: Int = 3): FloatArray {
        if (!hasFuel || size != profile.size) return FloatArray(profile.size) { Float.NaN }
        return FloatArray(size) { i ->
            var metres = 0.0
            var used = 0.0
            for (j in max(0, i - around)..kotlin.math.min(size - 1, i + around)) {
                if (covered[j] < profile.stepMs * .8f) continue
                metres += profile.dist[j]
                used += fuel[j] / 1000.0
            }
            if (metres < 50.0 || used <= 0.0) Float.NaN else (metres / 1000.0 / used).toFloat()
        }
    }

    companion object {
        /** Builds the track from samples recorded between [start] and the profile's windows. */
        fun build(
            samples: List<ObdSample>, start: Long, stepMs: Int, windows: Int, fuel: FuelType, engineCc: Int, health: ObdHealth?,
            rpmLimit: Float = RpmLimit.UNSET, maxRpm: Int = 0,
        ): ObdTrack? {
            val pts = samples.filter { it.t >= start && it.t < start + stepMs.toLong() * windows }.sortedBy { it.t }
                .map { if (it.rpm > rpmLimit) it.copy(rpm = Float.NaN) else it }
            if (pts.size < 2 || windows <= 0) return null
            val covered = IntArray(windows)
            val rpmSum = DoubleArray(windows)
            val rpmMs = IntArray(windows)
            val rpmMax = FloatArray(windows) { Float.NaN }
            val rpmMovSum = DoubleArray(windows)
            val movingMs = IntArray(windows)
            val idleMs = IntArray(windows)
            val fuelUsed = FloatArray(windows)
            val idleFuel = FloatArray(windows)
            val coolant = FloatArray(windows) { Float.NaN }
            val volts = FloatArray(windows) { Float.NaN }
            val speedSum = DoubleArray(windows)
            val speedMs = IntArray(windows)
            var hasFuel = false
            // The engine's moods, by the rules it lived by on the car screen.
            val lanes = com.canis.hejje.engine.Lane.entries.size
            val laneMs = IntArray(windows * lanes)
            val lugMs = IntArray(windows)
            val feel = com.canis.hejje.engine.EngineMood()
            var lastSpeed = Float.NaN
            var lastSpeedT = 0L
            for (i in 0 until pts.size - 1) {
                val a = pts[i]
                val dt = (pts[i + 1].t - a.t).toInt()
                var rate = Float.NaN
                if (!a.speed.isNaN()) {
                    if (!lastSpeed.isNaN() && a.t - lastSpeedT in 1..MAX_GAP_MS) rate = (a.speed - lastSpeed) / ((a.t - lastSpeedT) / 1000f)
                    lastSpeed = a.speed
                    lastSpeedT = a.t
                }
                feel.update(
                    (a.t - start) / 1000f,
                    com.canis.hejje.engine.MoodReadings(a.rpm, a.throttle, a.load, a.coolant, a.speed, false, maxRpm, rate, a.volts),
                )
                if (dt <= 0 || dt > MAX_GAP_MS) continue
                val w = ((a.t - start) / stepMs).toInt().coerceIn(0, windows - 1)
                com.canis.hejje.engine.Lane.of(feel.mood)?.let { laneMs[w * lanes + it.ordinal] += dt }
                if (feel.mood == com.canis.hejje.engine.Mood.LUG) lugMs[w] += dt
                covered[w] += dt
                val on = !a.rpm.isNaN() && a.rpm >= ObdFuel.ENGINE_ON_RPM
                val moving = !a.speed.isNaN() && a.speed >= MOVING_KMH
                if (on) {
                    rpmSum[w] += a.rpm.toDouble() * dt
                    rpmMs[w] += dt
                    if (moving) rpmMovSum[w] += a.rpm.toDouble() * dt
                }
                if (!a.rpm.isNaN()) rpmMax[w] = if (rpmMax[w].isNaN()) a.rpm else max(rpmMax[w], a.rpm)
                if (moving) movingMs[w] += dt
                if (on && !a.speed.isNaN() && !moving) idleMs[w] += dt
                if (!a.speed.isNaN()) { speedSum[w] += a.speed.toDouble() * dt; speedMs[w] += dt }
                val perHour = ObdFuel.perHour(a, fuel, engineCc)
                if (!perHour.isNaN()) {
                    hasFuel = true
                    val used = perHour * dt / 3600f // thousandths of a unit
                    fuelUsed[w] += used
                    if (on && !moving && !a.speed.isNaN()) idleFuel[w] += used
                }
                if (!a.coolant.isNaN()) coolant[w] = if (coolant[w].isNaN()) a.coolant else max(coolant[w], a.coolant)
                if (!a.volts.isNaN()) volts[w] = a.volts
            }
            if (covered.all { it == 0 }) return null
            return ObdTrack(
                covered,
                FloatArray(windows) { if (rpmMs[it] > 0) (rpmSum[it] / rpmMs[it]).toFloat() else if (rpmMax[it].isNaN()) Float.NaN else 0f },
                rpmMax,
                FloatArray(windows) { if (movingMs[it] > 0) (rpmMovSum[it] / movingMs[it]).toFloat() else Float.NaN },
                movingMs, idleMs, fuelUsed, idleFuel, coolant, volts,
                FloatArray(windows) { if (speedMs[it] > 0) (speedSum[it] / speedMs[it]).toFloat() else Float.NaN },
                pts.firstOrNull { !it.coolant.isNaN() }?.coolant ?: Float.NaN,
                pts.firstOrNull { !it.volts.isNaN() }?.volts ?: Float.NaN,
                fuel.unit, hasFuel, health?.mil ?: false, health?.codes.orEmpty(),
                ByteArray(windows) { w ->
                    var best = -1
                    var most = 0
                    for (l in 0 until lanes) if (laneMs[w * lanes + l] > most) { most = laneMs[w * lanes + l]; best = l }
                    best.toByte()
                },
                lugMs,
                pts.any { !it.load.isNaN() },
            )
        }

        /** Samples further apart than this are a dropout: the time between is not counted. */
        const val MAX_GAP_MS = 3_000
        const val MOVING_KMH = 1f
    }
}

/**
 * The highest RPM reading believed. Above it the engine cannot turn: the reading is an adapter
 * error and is left out. The engine's own highest RPM (a setting) with 10% to spare for the rev
 * limiter, or 10,000 when it is not set (no road car's engine turns that fast).
 */
object RpmLimit {
    const val UNSET = 10_000f
    /** The same for motorbikes and scooters, which rev much higher. */
    const val BIKE_UNSET = 16_000f
    const val SPARE = 1.1f

    fun of(maxRpm: Int, twoWheeler: Boolean = false): Float =
        if (maxRpm > 0) maxRpm * SPARE else if (twoWheeler) BIKE_UNSET else UNSET

    /** A typical highest RPM, used while the vehicle's own is not set: a car's and a bike's. */
    const val TYPICAL_TOP = 7_000f
    const val BIKE_TYPICAL_TOP = 11_000f

    /** The highest RPM the bands and the rev bar are measured against. */
    fun top(maxRpm: Int, twoWheeler: Boolean = false): Float =
        if (maxRpm > 0) maxRpm.toFloat() else if (twoWheeler) BIKE_TYPICAL_TOP else TYPICAL_TOP
}

/** A trip's car figures, from all its segments' OBD tracks. Null fields: not known. */
data class ObdStats(
    val fuel: Float?,
    val fuelUnit: String,
    /** Distance per unit of fuel over the windows OBD covered. */
    val economy: Float?,
    /** Idling with the engine on; null when the car reports no RPM or no speed. */
    val idleMs: Long?,
    val idleFuel: Float?,
    val rpmAvg: Float?,
    val rpmMax: Float?,
    val warmUpMs: Long?,
    val coolantMax: Float?,
    val voltStart: Float?,
    val voltEnd: Float?,
    /** Share of the trip's time with OBD readings, 0..1. */
    val share: Float,
    val mil: Boolean,
    val codes: List<String>,
    /** RPM per profile window over the whole trip (NaN where unknown), for the chart. */
    val rpmSeries: FloatArray,
    val stepMs: Int,
    /** Windows whose RPM was left out: an older version stored a reading above the limit there. */
    val rpmLeftOut: Int = 0,
    val rpmLimit: Float = RpmLimit.UNSET,
    /** Fuel used per hour in each profile window over the whole trip (NaN where unknown), for the chart. */
    val fuelSeries: FloatArray = FloatArray(0),
    /** Time in each RPM band (edges [rpmEdges]); null without RPM readings. */
    val rpmBandsMs: LongArray? = null,
    val rpmEdges: IntArray = rpmEdges(RpmLimit.TYPICAL_TOP),
) {
    companion object {
        /** Warm: the coolant at which the engine counts as warmed up. */
        const val WARM_C = 70f

        /** How many RPM bands: each a fifth of the vehicle's highest RPM. */
        const val RPM_BAND_COUNT = 5

        /**
         * Upper limits of the RPM bands for a vehicle whose highest RPM is [top]: a fifth of it
         * each, rounded to 100 rpm; the last band is everything above.
         */
        fun rpmEdges(top: Float): IntArray =
            IntArray(RPM_BAND_COUNT - 1) { i -> (top * (i + 1) / RPM_BAND_COUNT / 100f).roundToInt() * 100 }

        /**
         * Time with OBD readings in each RPM band, by each window's mean RPM with the engine on (windows
         * with an RPM above [rpmLimit] left out, as in [compute]); null when [segments] have no RPM data.
         */
        fun rpmBands(segments: List<Segment>, rpmLimit: Float = RpmLimit.UNSET, edges: IntArray = rpmEdges(RpmLimit.TYPICAL_TOP)): LongArray? {
            val out = LongArray(edges.size + 1)
            var any = false
            for (s in segments) {
                val t = s.data.obd?.takeIf { it.size == s.data.profile.size } ?: continue
                for (i in 0 until t.size) {
                    val r = t.rpm[i]
                    if (r.isNaN() || r < ObdFuel.ENGINE_ON_RPM || !(t.rpmMax[i].isNaN() || t.rpmMax[i] <= rpmLimit) || t.covered[i] <= 0) continue
                    out[edges.indexOfFirst { r < it }.let { if (it < 0) edges.size else it }] += t.covered[i].toLong()
                    any = true
                }
            }
            return if (any) out else null
        }

        /**
         * The figures of [segments]. A window that holds an RPM reading above [rpmLimit] (stored by an
         * older version) has no RPM: its peak is an adapter error and its mean includes it.
         */
        fun compute(segments: List<Segment>, rpmLimit: Float = RpmLimit.UNSET, rpmTop: Float = RpmLimit.TYPICAL_TOP): ObdStats? {
            val edges = rpmEdges(rpmTop)
            val sorted = segments.sortedBy { it.start }
            val tracks = sorted.mapNotNull { s -> s.data.obd?.takeIf { it.size == s.data.profile.size }?.let { s to it } }
            if (tracks.isEmpty()) return null
            var fuel = 0.0
            var idleFuel = 0.0
            var hasFuel = false
            var idleMs = 0L
            var anyRpm = false
            var anySpeed = false
            var rpmMovSum = 0.0
            var movMs = 0L
            var rpmMax = Float.NaN
            var coolantMax = Float.NaN
            var covered = 0L
            var coveredDist = 0.0
            var coveredFuel = 0.0
            var mil = false
            var leftOut = 0
            val codes = LinkedHashSet<String>()
            fun believed(t: ObdTrack, i: Int) = t.rpmMax[i].isNaN() || t.rpmMax[i] <= rpmLimit
            for ((s, t) in tracks) {
                val p = s.data.profile
                for (i in 0 until t.size) {
                    if (!believed(t, i)) leftOut++
                    fuel += t.fuel[i] / 1000.0
                    idleFuel += t.idleFuel[i] / 1000.0
                    idleMs += t.idleMs[i]
                    if (t.rpm.size != t.size || !t.rpm[i].isNaN() || !t.rpmMax[i].isNaN()) anyRpm = true
                    // Tracks stored before speed was kept: counted as before.
                    if (t.speed.size != t.size || !t.speed[i].isNaN()) anySpeed = true
                    if (believed(t, i)) {
                        if (!t.rpmMoving[i].isNaN()) { rpmMovSum += t.rpmMoving[i].toDouble() * t.movingMs[i]; movMs += t.movingMs[i] }
                        if (!t.rpmMax[i].isNaN()) rpmMax = if (rpmMax.isNaN()) t.rpmMax[i] else max(rpmMax, t.rpmMax[i])
                    }
                    if (!t.coolant[i].isNaN()) coolantMax = if (coolantMax.isNaN()) t.coolant[i] else max(coolantMax, t.coolant[i])
                    covered += t.covered[i]
                    // Economy only over windows OBD saw for most of their time.
                    if (t.covered[i] >= p.stepMs * 0.8f) { coveredDist += p.dist[i]; coveredFuel += t.fuel[i] / 1000.0 }
                }
                hasFuel = hasFuel || t.hasFuel
                mil = mil || t.mil
                codes += t.codes
            }
            val first = tracks.first()
            val warm = first.second.let { t ->
                if (t.coolantStart.isNaN() || t.coolantStart >= WARM_C - 10) null
                else (0 until t.size).firstOrNull { !t.coolant[it].isNaN() && t.coolant[it] >= WARM_C }?.let { it.toLong() * first.first.data.profile.stepMs }
            }
            val total = sorted.sumOf { it.durationMs }.coerceAtLeast(1)
            val volts = tracks.flatMap { (_, t) -> t.volts.filter { !it.isNaN() } }
            val step = sorted.first().data.profile.stepMs
            val series = sorted.flatMap { s ->
                val t = s.data.obd
                if (t == null || t.size != s.data.profile.size) List(s.data.profile.size) { Float.NaN }
                else List(t.size) { i -> if (believed(t, i)) t.rpm[i] else Float.NaN }
            }.toFloatArray()
            // Fuel per hour: only where the adapter saw at least half of the window.
            val fuelSeries = sorted.flatMap { s ->
                val t = s.data.obd
                val stepMs = s.data.profile.stepMs
                if (t == null || t.size != s.data.profile.size || !t.hasFuel) List(s.data.profile.size) { Float.NaN }
                else List(t.size) { i -> if (t.covered[i] >= stepMs / 2) t.fuel[i] / 1000f / (t.covered[i] / 3_600_000f) else Float.NaN }
            }.toFloatArray()
            return ObdStats(
                fuel = if (hasFuel) fuel.toFloat() else null,
                fuelUnit = first.second.fuelUnit,
                economy = if (hasFuel && coveredFuel > 0.01) (coveredDist / 1000.0 / coveredFuel).toFloat() else null,
                // Idling needs the engine (RPM) and standing still (speed): unknown without either.
                idleMs = if (anyRpm && anySpeed) idleMs else null,
                idleFuel = if (hasFuel) idleFuel.toFloat() else null,
                rpmAvg = if (movMs > 0) (rpmMovSum / movMs).toFloat() else null,
                rpmMax = rpmMax.takeUnless { it.isNaN() },
                warmUpMs = warm,
                coolantMax = coolantMax.takeUnless { it.isNaN() },
                voltStart = first.second.voltStart.takeUnless { it.isNaN() } ?: volts.firstOrNull(),
                voltEnd = volts.lastOrNull(),
                share = (covered.toFloat() / total).coerceIn(0f, 1f),
                mil = mil,
                codes = codes.toList(),
                rpmSeries = series,
                stepMs = step,
                rpmLeftOut = leftOut,
                rpmLimit = rpmLimit,
                rpmBandsMs = rpmBands(segments, rpmLimit, edges),
                rpmEdges = edges,
                fuelSeries = fuelSeries,
            )
        }
    }
}
