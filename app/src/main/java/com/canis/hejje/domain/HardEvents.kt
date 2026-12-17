package com.canis.hejje.domain

/** One hard braking or hard acceleration: when (epoch ms), how hard (g), where, and the speed then (m/s). */
data class HardEvent(val brake: Boolean, val at: Long, val g: Float, val lat: Double, val lon: Double, val speed: Float)

object HardEvents {
    /** Every hard braking and acceleration of [segments], in time order. */
    fun of(segments: List<Segment>, vehicle: Vehicle = Vehicle.DEFAULT): List<HardEvent> = segments.flatMap { s ->
        val r = s.data.route
        s.data.events.filter { StatsCalculator.counts(it.brake, it.peak, vehicle) }.map { e ->
            val speed = if (r.size == 0) 0f else r.indexAt(e.tMs / 1000f).let { fi ->
                val i = fi.toInt().coerceIn(0, r.size - 1)
                val j = minOf(i + 1, r.size - 1)
                r.v[i] + (r.v[j] - r.v[i]) * (fi - i)
            }
            HardEvent(e.brake, s.start + e.tMs, e.peak / StatsCalculator.G, e.lat, e.lon, speed)
        }
    }.sortedBy { it.at }
}
