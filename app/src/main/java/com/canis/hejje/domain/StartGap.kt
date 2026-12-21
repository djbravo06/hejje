package com.canis.hejje.domain

import kotlinx.serialization.Serializable

/**
 * A drive whose recording began after it set off (started by motion): where it probably began,
 * when that is known. Shown as "not recorded", never added to the recorded figures.
 *
 * @param from [PARKED] (where the vehicle was parked), [HOME], or [UNKNOWN] (lat/lon null).
 */
@Serializable
data class StartGap(val lat: Double? = null, val lon: Double? = null, val from: Int = UNKNOWN) {
    val known: Boolean get() = lat != null && lon != null

    /** Straight line from the probable start to the first GPS position, times [ROAD_FACTOR]: roads are rarely straight. */
    fun estimatedM(firstLat: Double, firstLon: Double): Double? =
        if (lat == null || lon == null) null else Geo.distance(lat, lon, firstLat, firstLon) * ROAD_FACTOR

    companion object {
        const val UNKNOWN = 0
        const val PARKED = 1
        const val HOME = 2
        /** Usual ratio of road distance to the straight line over short town distances. */
        const val ROAD_FACTOR = 1.3
        /** Closer than this to the first position: nothing worth mentioning was missed. */
        const val MIN_M = 100.0
        /** Farther than this (more than a minute or two of driving): too far to say it started there. */
        const val MAX_M = 1_500.0

        /**
         * The probable start for a drive whose first GPS position is [firstLat], [firstLon]: where the
         * vehicle was parked ([parked]), else Home, whichever is nearest within [MAX_M]. Null when
         * it is so close that nothing was missed.
         */
        fun probable(firstLat: Double, firstLon: Double, parked: Pair<Double, Double>?, homes: List<NamedPlace>): StartGap? {
            val candidates = listOfNotNull(parked?.let { StartGap(it.first, it.second, PARKED) }) +
                homes.map { StartGap(it.lat, it.lon, HOME) }
            val near = candidates.map { it to Geo.distance(it.lat!!, it.lon!!, firstLat, firstLon) }.minByOrNull { it.second }
            return when {
                near == null || near.second > MAX_M -> StartGap()
                near.second < MIN_M -> null
                else -> near.first
            }
        }
    }
}
