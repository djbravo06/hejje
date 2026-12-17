package com.canis.hejje.domain

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan

/**
 * How far a two-wheeler leaned in its turns, worked out from GPS alone: in a steady turn the lean
 * angle is atan(speed × turn rate / g). The phone's own tilt is not used, so it works with the
 * phone mounted or in a pocket. GPS positions are a few metres off, so this is an approximation
 * and is always shown as one.
 */
object LeanAngle {
    private const val MIN_SPEED = 15f / 3.6f
    private const val MAX_ACC_M = 15f
    private const val MAX_STEP_MS = 2_500L
    private const val MIN_LEG_M = 5.0
    /** Smaller leans are straight riding plus GPS noise, not a turn. */
    private const val TURN_DEG = 5f
    private const val MIN_TURN_SAMPLES = 5
    private const val MAX_DEG = 55f
    private const val G = 9.80665

    /** The lean in the harder turns (95th percentile), degrees; null without enough turning at speed. */
    fun estimate(points: List<RawPoint>): Float? {
        val p = points.filter { !it.speed.isNaN() && it.speed >= MIN_SPEED && (it.acc.isNaN() || it.acc <= MAX_ACC_M) }
        if (p.size < 5) return null
        val raw = FloatArray(p.size) { Float.NaN }
        for (i in 2 until p.size - 2) {
            val a = p[i - 2]
            val m = p[i]
            val b = p[i + 2]
            if (p[i - 1].t - a.t > MAX_STEP_MS || m.t - p[i - 1].t > MAX_STEP_MS ||
                p[i + 1].t - m.t > MAX_STEP_MS || b.t - p[i + 1].t > MAX_STEP_MS
            ) continue
            if (Geo.distance(a.lat, a.lon, m.lat, m.lon) < MIN_LEG_M || Geo.distance(m.lat, m.lon, b.lat, b.lon) < MIN_LEG_M) continue
            var dh = (Geo.bearing(m.lat, m.lon, b.lat, b.lon) - Geo.bearing(a.lat, a.lon, m.lat, m.lon)).toDouble()
            while (dh > 180) dh -= 360
            while (dh < -180) dh += 360
            val dt = (b.t - a.t) / 2000.0
            if (dt <= 0) continue
            val omega = abs(dh) * PI / 180 / dt
            raw[i] = (atan(m.speed * omega / G) * 180 / PI).toFloat()
        }
        // A single jumpy fix makes one sharp "turn": keep only leans its neighbours agree with.
        val turns = ArrayList<Float>()
        for (i in 1 until raw.size - 1) {
            val v = listOf(raw[i - 1], raw[i], raw[i + 1])
            if (v.any { it.isNaN() }) continue
            val median = v.sorted()[1]
            if (median >= TURN_DEG) turns += median
        }
        if (turns.size < MIN_TURN_SAMPLES) return null
        turns.sort()
        return turns[((turns.size - 1) * 0.95).toInt()].coerceAtMost(MAX_DEG)
    }
}
