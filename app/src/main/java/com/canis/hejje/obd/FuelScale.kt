package com.canis.hejje.obd

import com.canis.hejje.domain.Segment
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max

/**
 * The ends of the route's fuel colours, km per unit of fuel: green at [frugal] and better, red at
 * [thirsty] and worse. Set by hand ([of], 25 and 7 unless changed) the same on every trip; or
 * auto-adjusted by [learn] to the car's own driving, so the colours show better or worse than usual.
 */
data class FuelScale(val frugal: Float, val thirsty: Float, val learned: Boolean = false) {
    companion object {
        /** The ends unless set otherwise, km per unit of fuel. */
        const val GREEN = 25
        const val RED = 7
        /** The same for motorbikes and scooters, which go much further on a litre. */
        const val BIKE_GREEN = 55
        const val BIKE_RED = 25

        val FIXED = FuelScale(GREEN.toFloat(), RED.toFloat())

        /** The ends set by hand can be from [LOWEST] to [HIGHEST], green at least [MIN_GAP] above red. */
        const val LOWEST = 3
        const val HIGHEST = 80
        /** The highest a car's green is offered (bikes go up to [HIGHEST]). */
        const val CAR_HIGHEST = 40
        const val MIN_GAP = 2

        /** Green at [green], red at [red] (set by hand); the defaults when they don't make a scale. */
        fun of(green: Int, red: Int): FuelScale =
            if (red >= LOWEST && green <= HIGHEST && green - red >= MIN_GAP) FuelScale(green.toFloat(), red.toFloat()) else FIXED

        /** The most recent trips with fuel figures that the scale is learned from. */
        const val TRIPS = 30

        /** Driving with fuel figures needed before a learned scale is used, metres. */
        const val MIN_METRES = 30_000.0

        /** Green and red at the best and the worst tenth of the driving, by distance. */
        const val SHARE = 0.1

        /** A learned scale's ends are at least this far apart (km per unit), so small wobbles don't turn red. */
        const val MIN_SPREAD = 4f

        /**
         * The scale from [segments]' driving in [unit] of fuel, measured the way the route is
         * coloured ([ObdTrack.economyAround]) and weighted by distance; null with under
         * [MIN_METRES] of it. Ends are whole numbers, the thirsty end rounded down and the frugal
         * end up.
         */
        fun learn(segments: List<Segment>, unit: String): FuelScale? {
            val values = ArrayList<Float>()
            val metres = ArrayList<Float>()
            for (s in segments) {
                val t = s.data.obd ?: continue
                val p = s.data.profile
                if (!t.hasFuel || t.fuelUnit != unit || t.size != p.size) continue
                val e = t.economyAround(p)
                for (i in 0 until t.size) {
                    if (e[i].isNaN() || t.covered[i] < p.stepMs * .8f || p.dist[i] <= 0f) continue
                    values += e[i]
                    metres += p.dist[i]
                }
            }
            val total = metres.sumOf { it.toDouble() }
            if (total < MIN_METRES) return null
            val order = values.indices.sortedBy { values[it] }
            fun at(share: Double): Float {
                var sum = 0.0
                for (k in order) {
                    sum += metres[k]
                    if (sum >= share * total) return values[k]
                }
                return values[order.last()]
            }
            var thirsty = max(1f, floor(at(SHARE)))
            var frugal = ceil(at(1 - SHARE))
            if (frugal - thirsty < MIN_SPREAD) {
                thirsty = max(1f, floor((frugal + thirsty) / 2f - MIN_SPREAD / 2f))
                frugal = thirsty + MIN_SPREAD
            }
            return FuelScale(frugal, thirsty, learned = true)
        }
    }
}
