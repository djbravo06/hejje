package com.canis.hejje.auto

import java.util.Locale
import kotlin.math.floor

/**
 * What the trip card in the host panel shows: four tiles (six with the OBD adapter), laid out and centred by Android Auto.
 * Android Auto refreshes this panel only every few seconds, so it holds figures that change
 * slowly; speed and driving time are drawn on the compass, which updates freely.
 */
internal data class CarCard(
    /** Trip distance in the user's unit; shown as completed tenths, like an odometer. */
    val odometer: Float,
    val distanceUnit: String,
    val elevation: String,
    /** Average speed of the drive so far ("42 km/h"), or "–". */
    val average: String,
    /** The drive's top speed ("78 km/h"), or "–". */
    val top: String,
    val tripLabel: String,
    val elevationLabel: String,
    val averageLabel: String,
    val topLabel: String,
    /**
     * With the OBD adapter in use: the trip's fuel economy and coolant take the average speed's and
     * elevation's places, and idle time and fuel used follow as tiles five and six.
     */
    val obd: Boolean = false,
    val fuel: String = "–",
    val coolant: String = "–",
    val idle: String = "–",
    val fuelUsed: String = "–",
    val fuelLabel: String = "",
    val coolantLabel: String = "",
    val idleLabel: String = "",
    val fuelUsedLabel: String = "",
    /** What the car reports: tiles for readings it never gives make way for GPS ones. */
    val reports: com.canis.hejje.obd.ObdReports = com.canis.hejje.obd.ObdReports.ALL,
) {
    /** "012.4 km": three whole digits (four from 1000 up) and the tenth, as the odometer reads. */
    val trip: String get() {
        val tenths = floor(odometer * 10f + 0.001f).toLong().coerceAtLeast(0L)
        val whole = (tenths / 10).toString().padStart(3, '0')
        return "$whole.${tenths % 10} ${distanceUnit.lowercase(Locale.ROOT)}"
    }
}
