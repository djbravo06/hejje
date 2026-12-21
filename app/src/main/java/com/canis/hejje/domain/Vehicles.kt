package com.canis.hejje.domain

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

/**
 * What a trip was made in. Ordinals are not stored (names are), but keep the order: pickers list
 * the kinds in it.
 */
enum class VehicleKind(
    /** Upper limits (km/h) of the speed bands; the last band is everything above. */
    val bandsKmh: IntArray,
    /** Hard braking/acceleration thresholds are the car's times this. */
    val eventFactor: Float,
    /** Slower than this (km/h) is walking pace: not riding or driving. */
    val movingKmh: Float,
) {
    CAR(intArrayOf(30, 60, 90, 120), 1f, 10f),
    MOTORBIKE(intArrayOf(30, 60, 90, 120), 1.2f, 10f),
    SCOOTER(intArrayOf(30, 60, 90, 120), 1.2f, 10f),
    BICYCLE(intArrayOf(10, 20, 30, 40), 0.85f, 7f),
    ;

    val twoWheeler: Boolean get() = this != CAR
    val motorised: Boolean get() = this != BICYCLE

    /** Speeds no vehicle of this kind reaches (km/h); a trip faster than this was probably something else. */
    val implausibleKmh: Float get() = if (this == BICYCLE) 60f else Float.MAX_VALUE
}

@Serializable
data class BtDevice(val address: String, val name: String)

/** One vehicle in the garage, and how recording behaves with it. */
@Serializable
data class Vehicle(
    val id: Long,
    val name: String,
    val kind: VehicleKind = VehicleKind.CAR,
    /** Bluetooth devices that mean "in this vehicle": the car's audio, a bike's display, a helmet headset. */
    val devices: List<BtDevice> = emptyList(),
    /** Start recording when one of [devices] connects. */
    val autoStart: Boolean = true,
    /** End the drive when that device disconnects. */
    val endOnDisconnect: Boolean = true,
    /** End the drive after this many minutes without moving (0: never). */
    val stillMin: Int = 15,
    /** Hard braking and acceleration: 0 = low, 1 = normal, 2 = high sensitivity. */
    val sensitivity: Int = 1,
    /** Cars, motorbikes and scooters: connect the OBD adapter (when one is set up) on its drives. */
    val obd: Boolean = true,
    /** Sold or no longer used: kept for its trips, left out of pickers. */
    val archived: Boolean = false,
    /** The adapter from Settings › OBD used on its drives (null: a car uses the first one there, a bike none). */
    val adapterId: Long? = null,
    // The engine, for fuel figures, RPM and the car screen. Null: the value set before cars had
    // their own (see SettingsData.car).
    val fuelType: Int? = null,
    val engineCc: Int? = null,
    val cylinders: Int? = null,
    val maxRpm: Int? = null,
    /** Fuel colours: auto-adjusted to this car's driving, or green and red set by hand. */
    val fuelLearned: Boolean? = null,
    val fuelGreen: Int? = null,
    val fuelRed: Int? = null,
    /** Wheel speed correction learned on this car's drives, and from how many readings. */
    val speedScale: Float? = null,
    val speedScaleCount: Int? = null,
) {
    val brakeThreshold: Float get() = floatArrayOf(3.6f, 3.0f, 2.5f)[sensitivity.coerceIn(0, 2)] * kind.eventFactor
    val accelThreshold: Float get() = floatArrayOf(3.2f, 2.7f, 2.3f)[sensitivity.coerceIn(0, 2)] * kind.eventFactor

    /** A bicycle's acceleration is the rider's legs: never reported as "hard acceleration". */
    val reportsAcceleration: Boolean get() = kind.motorised

    /** Whether an OBD adapter can be used on this vehicle's drives (never on a bicycle). */
    val usesObd: Boolean get() = kind.motorised && obd

    /** A drive whose vehicle nobody knows yet (started by hand or by motion, no device answered). */
    val unset: Boolean get() = id == UNSET_ID

    fun hasDevice(address: String?): Boolean = address != null && devices.any { it.address.equals(address, ignoreCase = true) }

    companion object {
        const val FIRST_ID = 1L
        /** Stored on a trip whose vehicle is not known yet: you are asked, nothing is guessed. */
        const val UNSET_ID = 0L
        val STILL_CHOICES = intArrayOf(10, 15, 30, 0)
        /** The car every earlier trip was made in, before the garage existed. */
        val DEFAULT = Vehicle(FIRST_ID, "", VehicleKind.CAR)
        /** Stands in for the unknown vehicle: its figures are worked out like a car's, but the ones that depend on the vehicle are not shown. */
        val UNSET = Vehicle(UNSET_ID, "", VehicleKind.CAR, obd = false)
    }
}

/** The garage: every vehicle, and how a trip or a Bluetooth device is matched to one. */
object Garage {
    private val serializer = ListSerializer(Vehicle.serializer())

    fun encode(list: List<Vehicle>): String = HejjeJson.encodeToString(serializer, list)

    fun decode(text: String?): List<Vehicle>? =
        text?.takeIf { it.isNotBlank() }?.let { runCatching { HejjeJson.decodeFromString(serializer, it) }.getOrNull() }?.takeIf { it.isNotEmpty() }

    /** The garage before it existed: the one car, with the Bluetooth and settings chosen for it. */
    fun legacy(carAddress: String?, carName: String?, autoRecord: Boolean, sensitivity: Int): List<Vehicle> = listOf(
        Vehicle(
            id = Vehicle.FIRST_ID,
            name = "",
            kind = VehicleKind.CAR,
            devices = if (carAddress != null) listOf(BtDevice(carAddress, carName ?: carAddress)) else emptyList(),
            autoStart = autoRecord,
            sensitivity = sensitivity,
        ),
    )

    /** The vehicle a trip was made in; trips from before the garage, or of a removed vehicle, belong to the first. */
    fun of(list: List<Vehicle>, id: Long?): Vehicle =
        if (id == Vehicle.UNSET_ID) Vehicle.UNSET else list.firstOrNull { it.id == id } ?: list.firstOrNull { it.id == Vehicle.FIRST_ID } ?: list.firstOrNull() ?: Vehicle.DEFAULT

    /** Vehicles to offer in pickers: not archived, plus [keep] (the one already chosen) even if it is. */
    fun active(list: List<Vehicle>, keep: Long? = null): List<Vehicle> = list.filter { !it.archived || it.id == keep }

    /**
     * The vehicle a Bluetooth device means. A device of one vehicle only wins over one shared by
     * several (a helmet headset used on two bikes); among those, the one used last.
     */
    fun forDevice(list: List<Vehicle>, address: String?, lastUsed: Long): Vehicle? {
        val matches = list.filter { !it.archived && it.hasDevice(address) }
        if (matches.size <= 1) return matches.firstOrNull()
        return matches.firstOrNull { it.id == lastUsed } ?: matches.first()
    }

    /**
     * The vehicle the connected Bluetooth devices ([connected]) mean, when they point to exactly one;
     * null when none does or several could (two cars' devices, a headset shared by two bikes).
     */
    fun forConnected(list: List<Vehicle>, connected: Collection<String>): Vehicle? {
        val matches = list.filter { v -> !v.archived && connected.any { v.hasDevice(it) } }
        return matches.singleOrNull()
    }

    /** Every Bluetooth address any vehicle listens for. */
    fun addresses(list: List<Vehicle>): List<String> =
        list.filter { !it.archived }.flatMap { v -> v.devices.map { it.address } }.distinctBy { it.uppercase() }

    fun nextId(list: List<Vehicle>): Long = (list.maxOfOrNull { it.id } ?: 0L) + 1
}
