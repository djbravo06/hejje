package com.canis.hejje.data.db

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Junction
import androidx.room.PrimaryKey
import androidx.room.Relation

@Entity(tableName = "trips", indices = [Index(value = ["uuid"], unique = true), Index("startTime")])
data class TripEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val uuid: String,
    val startTime: Long,
    val endTime: Long,
    val distanceM: Double,
    val movingMs: Long,
    val idleMs: Long,
    val stoppedMs: Long,
    val maxSpeed: Float,
    val stopCount: Int,
    val stopMs: Long,
    val elevGain: Float,
    val elevLoss: Float,
    val altMin: Float?,
    val altMax: Float?,
    val hardBrakes: Int,
    val hardAccels: Int,
    val smoothness: Int,
    /** Milliseconds per speed band, comma separated. */
    val bands: String,
    val nightShare: Float,
    val startLat: Double,
    val startLon: Double,
    val endLat: Double,
    val endLon: Double,
    val startPlace: String? = null,
    val endPlace: String? = null,
    val note: String = "",
    /** Tiny normalised route outline for list thumbnails: x,y byte pairs. */
    @ColumnInfo(typeAffinity = ColumnInfo.BLOB) val thumb: ByteArray,
    val segmentCount: Int,
    val baro: Boolean,
    /** Cruising speed, m/s (see TripStats.cruising); null when too little driving to tell. */
    val cruising: Float? = null,
    /** Distance driven ÷ straight line; null for a round trip. */
    val circuity: Double? = null,
    /** How much the road turned, degrees per km; null when too short to tell. */
    val twistiness: Double? = null,
    /** Fuel used, in the fuel's unit, from the OBD adapter (estimate); null without OBD. */
    val fuel: Double? = null,
    /** Share of the trip's time with OBD readings (0..1); null without OBD. */
    val obdShare: Double? = null,
    /** The garage vehicle it was made in ([com.canis.hejje.domain.Vehicle.id]); null = the first vehicle (trips from before the garage). */
    val vehicleId: Long? = null,
    /** Someone else drove: kept for the map and places, left out of driving stats. */
    @ColumnInfo(defaultValue = "0") val passenger: Boolean = false,
    /** Who drove this trip (set from the phone's driver profile for multi-device homelab sync). */
    val driverName: String? = null,
    /** Which phone recorded this trip (e.g. "Pixel 8", "Dad's S24"). */
    val driverDevice: String? = null,
) {
    val totalMs: Long get() = endTime - startTime
    val avgMovingSpeed: Float get() = if (movingMs > 0) (distanceM / (movingMs / 1000.0)).toFloat() else 0f
    val bandsMs: List<Long> get() = bands.split(',').mapNotNull { it.toLongOrNull() }
}

@Entity(
    tableName = "segments",
    foreignKeys = [ForeignKey(entity = TripEntity::class, parentColumns = ["id"], childColumns = ["tripId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("tripId")],
)
class SegmentEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val tripId: Long,
    val startTime: Long,
    val endTime: Long,
    /** Gzipped JSON of the route, profile and events. */
    @ColumnInfo(typeAffinity = ColumnInfo.BLOB) val data: ByteArray,
)

@Entity(tableName = "tags", indices = [Index(value = ["name"], unique = true)])
data class TagEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val preset: Boolean = false,
)

@Entity(
    tableName = "trip_tags",
    primaryKeys = ["tripId", "tagId"],
    foreignKeys = [
        ForeignKey(entity = TripEntity::class, parentColumns = ["id"], childColumns = ["tripId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = TagEntity::class, parentColumns = ["id"], childColumns = ["tagId"], onDelete = ForeignKey.CASCADE),
    ],
    indices = [Index("tagId")],
)
data class TripTagEntity(val tripId: Long, val tagId: Long)

data class TripWithTags(
    @Embedded val trip: TripEntity,
    @Relation(
        parentColumn = "id",
        entityColumn = "id",
        associateBy = Junction(TripTagEntity::class, parentColumn = "tripId", entityColumn = "tagId"),
    )
    val tags: List<TagEntity>,
)

/**
 * A place you named (Home, Work, Gym...). With [hide] on it is also a privacy zone: routes inside
 * it are cut out of share cards and GPX files. [tag] is added to trips that end here.
 */
@Entity(tableName = "zones")
data class ZoneEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val lat: Double,
    val lon: Double,
    val radiusM: Double,
    @ColumnInfo(defaultValue = "pin") val icon: String = "pin",
    @ColumnInfo(defaultValue = "1") val hide: Boolean = true,
    val tag: String? = null,
    /** Stop reminders: 1 = remind, -1 = don't remind, 0 = not set yet (reminds). */
    @ColumnInfo(defaultValue = "0") val rating: Int = 0,
    /** What a stop is for: "food", "coffee" or the user's own word (e.g. "Fuel"); null for other places. */
    val purpose: String? = null,
)

/** A time Hejje asked "What did you stop for?" after a parked stop, and what came of it. */
@Entity(tableName = "stop_asks", indices = [Index("at")])
data class StopAskEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** When the question was shown. */
    val at: Long,
    /** When the car was parked. */
    val parkedAt: Long,
    val lat: Double,
    val lon: Double,
    /** "asked", "saved" (named as food or coffee) or "dismissed" (swiped away: not asked here again). */
    val state: String = ASKED,
    val placeId: Long? = null,
    /** How many times "How was it?" was shown (at most twice), or -1 once answered. */
    @ColumnInfo(defaultValue = "0") val feedback: Int = 0,
) {
    companion object {
        const val ASKED = "asked"
        const val SAVED = "saved"
        const val DISMISSED = "dismissed"
    }
}

/** One line of the drive diagnostics log (kept for 14 days, no coordinates). */
@Entity(tableName = "log", indices = [Index("t")])
data class LogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val t: Long,
    val kind: String,
    val detail: String = "",
    val tripId: Long? = null,
)

/** Cached place names, keyed by coordinates rounded to about 100 m. An empty name means "nothing found". */
@Entity(tableName = "places")
data class PlaceEntity(@PrimaryKey val key: String, val name: String, val fetchedAt: Long)

/** GPS fixes of a recording in progress. Deleted once the segment has been processed. */
@Entity(tableName = "raw_points", indices = [Index(value = ["session", "t"])])
data class RawPointEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val session: String,
    val t: Long,
    val lat: Double,
    val lon: Double,
    val alt: Float?,
    val speed: Float?,
    val acc: Float?,
    val pressure: Float?,
    val speedAcc: Float?,
    /** Phone-sensor summary since the previous fix (null when the phone was not settled). */
    val sLon: Float? = null,
    val sMin: Float? = null,
    val sMax: Float? = null,
    val sLat: Float? = null,
    /** Fused speed at the fix, metres since the previous fix, and motion state (see RawPoint). */
    val fSpeed: Float? = null,
    val fDist: Float? = null,
    val fState: Int? = null,
)

/**
 * Readings from the OBD adapter during a recording (like raw_points: deleted once the trip is
 * saved). A row with [codes] set carries the check-engine state read at connection instead.
 */
@Entity(tableName = "obd_points", indices = [Index(value = ["session", "t"])])
data class ObdPointEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val session: String,
    val t: Long,
    val speed: Float? = null,
    val rpm: Float? = null,
    val coolant: Float? = null,
    val load: Float? = null,
    val throttle: Float? = null,
    val maf: Float? = null,
    val map: Float? = null,
    val iat: Float? = null,
    val fuelRate: Float? = null,
    val fuelLevel: Float? = null,
    val volts: Float? = null,
    val mil: Boolean? = null,
    /** Stored fault codes, comma separated ("" for none); null on ordinary readings. */
    val codes: String? = null,
)

/** A saved segment: a piece of road between two points, in that direction, to compare drives on. */
@Entity(tableName = "road_segments")
data class RoadSegmentEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val aLat: Double,
    val aLon: Double,
    val bLat: Double,
    val bLon: Double,
    val createdAt: Long,
)
