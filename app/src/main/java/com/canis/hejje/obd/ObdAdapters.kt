package com.canis.hejje.obd

import com.canis.hejje.domain.HejjeJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

/**
 * An OBD adapter set up in Settings › OBD. Cars in the Garage each pick one (or none); several
 * cars may share one adapter that is moved between them.
 */
@Serializable
data class ObdAdapter(
    val id: Long,
    val address: String,
    val name: String,
    /** "classic" or "ble": how it talks. */
    val transport: String? = null,
    /** The checked [ObdProfile], as JSON. */
    val profile: String? = null,
    val checkedAt: Long = 0,
) {
    fun profile(): ObdProfile? = profile?.let { runCatching { HejjeJson.decodeFromString(ObdProfile.serializer(), it) }.getOrNull() }
}

object ObdAdapters {
    private val serializer = ListSerializer(ObdAdapter.serializer())

    fun encode(list: List<ObdAdapter>): String = HejjeJson.encodeToString(serializer, list)

    /** The list, or null when never saved (then the adapter of earlier versions, if any, is the one). */
    fun decode(text: String?): List<ObdAdapter>? =
        text?.let { runCatching { HejjeJson.decodeFromString(serializer, it) }.getOrNull() }

    fun nextId(list: List<ObdAdapter>): Long = (list.maxOfOrNull { it.id } ?: 0L) + 1
}

/**
 * One car's engine settings, with the values of earlier versions (one set for the whole app)
 * where the car has none of its own yet.
 */
data class CarSetup(
    val fuel: FuelType,
    val engineCc: Int,
    val cylinders: Int,
    val maxRpm: Int,
    val fuelLearned: Boolean,
    val fuelGreen: Int,
    val fuelRed: Int,
    /** Wheel speed correction learned from GPS, and from how many readings. */
    val speedScale: Float,
    val speedScaleCount: Int,
    /** A motorbike or scooter (higher revs, more km per litre). */
    val twoWheeler: Boolean = false,
) {
    val fuelScale: FuelScale get() = FuelScale.of(fuelGreen, fuelRed)
    val rpmLimit: Float get() = RpmLimit.of(maxRpm, twoWheeler)
    /** The highest RPM the RPM bands and the rev bar are measured against. */
    val rpmTop: Float get() = RpmLimit.top(maxRpm, twoWheeler)

    companion object {
        /** A motorbike's engine size until one is set, cc. */
        const val BIKE_CC = 150
    }
}
