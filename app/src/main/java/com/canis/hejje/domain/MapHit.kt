package com.canis.hejje.domain

import kotlin.math.cos
import kotlin.math.sqrt

/** A place or road found on the map: its name, centre, size, and for a road its lines (lat, lon, lat, lon…). */
class MapHit(
    val name: String,
    /** Where it is, e.g. "Bengaluru, Karnataka", to tell places of the same name apart. */
    val area: String?,
    val lat: Double,
    val lon: Double,
    val road: Boolean,
    val lines: List<DoubleArray> = emptyList(),
    /** Half the diagonal of its outline, metres: about how big the place is. */
    val sizeM: Double = 0.0,
) {
    /** The points to measure from: a road's lines, or the place's centre. */
    val target: List<DoubleArray> get() = if (road && lines.isNotEmpty()) lines else listOf(doubleArrayOf(lat, lon))

    /** Distances to offer, and the one to start with: from the road itself, or from about the place's size. */
    val radii: List<Double> get() = if (road) listOf(50.0, 300.0, 1_000.0) else listOf(300.0, 1_000.0, 5_000.0)
    val radius: Double get() = if (road) 50.0 else radii.minBy { kotlin.math.abs(it - sizeM.coerceIn(300.0, 5_000.0)) }

    companion object {
        /** About how big an outline is: half its diagonal, metres. */
        fun size(south: Double, north: Double, west: Double, east: Double): Double {
            val h = (north - south) * 111_320.0
            val w = (east - west) * cos(Math.toRadians((north + south) / 2)) * 111_320.0
            return sqrt(h * h + w * w) / 2
        }
    }
}
