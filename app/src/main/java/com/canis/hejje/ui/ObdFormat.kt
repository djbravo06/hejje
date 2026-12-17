package com.canis.hejje.ui

import java.util.Locale
import kotlin.math.roundToInt

/** How OBD figures read on screen; shared by the phone and the car screens. */
object ObdFormat {
    /** RPM band label such as "1,400–2,800 rpm", from the band edges [l] ([com.canis.hejje.obd.ObdStats.rpmEdges]). */
    fun rpmBand(i: Int, l: IntArray): String {
        return when (i) {
            0 -> "0–%,d rpm".format(l[0])
            l.size -> "%,d+ rpm".format(l.last())
            else -> "%,d–%,d rpm".format(l[i - 1], l[i])
        }
    }

    /** RPM band label as a share of the highest RPM: "0–20%", "80%+" (bands of several vehicles together). */
    fun rpmShareBand(i: Int): String {
        val step = 100 / com.canis.hejje.obd.ObdStats.RPM_BAND_COUNT
        return if (i == com.canis.hejje.obd.ObdStats.RPM_BAND_COUNT - 1) "${i * step}%+" else "${i * step}–${(i + 1) * step}%"
    }

    /** Distance per unit of fuel: "15.8 km/L", "37.2 mpg", "22.0 km/kg". */
    fun economy(kmPerUnit: Float, unit: String, miles: Boolean): String = when {
        kmPerUnit.isNaN() || kmPerUnit <= 0f -> "–"
        miles && unit == "L" -> String.format(Locale.getDefault(), "%.1f mpg", kmPerUnit * 2.352146f)
        miles -> String.format(Locale.getDefault(), "%.1f mi/%s", kmPerUnit / 1.609344f, unit)
        else -> String.format(Locale.getDefault(), "%.1f km/%s", kmPerUnit, unit)
    }

    /** A fuel colour scale's two ends as its legend shows them: "25" and "7 km/L" ("59" and "16 mpg"). */
    fun scaleEnds(frugal: Float, thirsty: Float, unit: String, miles: Boolean): Pair<String, String> =
        "${wholeEconomy(frugal, unit, miles).first}" to wholeEconomy(thirsty, unit, miles).let { (v, u) -> "$v $u" }

    /** Economy as a whole number and its unit: 25 and "km/L", 59 and "mpg", 16 and "mi/kg". */
    fun wholeEconomy(kmPerUnit: Float, unit: String, miles: Boolean): Pair<Int, String> = when {
        miles && unit == "L" -> (kmPerUnit * 2.352146f).roundToInt() to "mpg"
        miles -> (kmPerUnit / 1.609344f).roundToInt() to "mi/$unit"
        else -> kmPerUnit.roundToInt() to "km/$unit"
    }

    /** "≈ 1.8 L" (or kg). */
    fun fuel(amount: Float, unit: String): String =
        if (amount < 0.1f) String.format(Locale.getDefault(), "≈ %.2f %s", amount, unit)
        else if (amount < 10f) String.format(Locale.getDefault(), "≈ %.1f %s", amount, unit) else String.format(Locale.getDefault(), "≈ %d %s", amount.roundToInt(), unit)

    /** Fuel used so far on the car screen: "0.42 L", "3.8 L", "–" when unknown. */
    fun used(amount: Float, unit: String): String = when {
        amount.isNaN() -> "–"
        amount < 1f -> String.format(Locale.getDefault(), "%.2f %s", amount, unit)
        else -> String.format(Locale.getDefault(), "%.1f %s", amount, unit)
    }

    fun flow(perHour: Float, unit: String): String = if (perHour.isNaN()) "–" else String.format(Locale.getDefault(), "%.1f %s/h", perHour, unit)

    fun rpm(rpm: Float): String = if (rpm.isNaN()) "–" else String.format(Locale.getDefault(), "%,d rpm", rpm.roundToInt())

    fun temp(c: Float): String = if (c.isNaN()) "–" else "${c.roundToInt()} °C"

    fun volts(v: Float): String = if (v.isNaN()) "–" else String.format(Locale.getDefault(), "%.1f V", v)
}
