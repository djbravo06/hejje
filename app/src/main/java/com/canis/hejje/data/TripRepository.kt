package com.canis.hejje.data

import com.canis.hejje.domain.Garage
import com.canis.hejje.domain.Vehicle
import androidx.room.withTransaction
import com.canis.hejje.data.db.HejjeDb
import com.canis.hejje.data.db.SegmentEntity
import com.canis.hejje.data.db.TagEntity
import com.canis.hejje.data.db.TripEntity
import com.canis.hejje.data.db.TripTagEntity
import com.canis.hejje.data.db.TripWithTags
import com.canis.hejje.domain.Segment
import com.canis.hejje.domain.StatsCalculator
import com.canis.hejje.domain.TripEditor
import com.canis.hejje.domain.TripTrack
import com.canis.hejje.obd.FuelScale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.util.UUID

/** Everything needed to put a trip back exactly as it was. */
class TripBundle(val trip: TripEntity, val segments: List<SegmentEntity>, val tagIds: List<Long>)

/** How to reverse an edit: remove what it created and restore what it changed. */
class Undo(val restore: List<TripBundle>, val remove: List<Long> = emptyList())

/**
 * @param garage the vehicles trips can belong to; a trip's stats are worked out for its vehicle
 *   (speed bands, hard-event thresholds).
 */
class TripRepository(
    private val db: HejjeDb,
    private val garage: () -> List<Vehicle> = { listOf(Vehicle.DEFAULT) },
) {
    private val dao = db.trips()

    val trips: Flow<List<TripWithTags>> = dao.observeTrips()
    val tags: Flow<List<TagEntity>> = dao.observeTags()

    fun observeTrip(id: Long): Flow<TripWithTags?> = dao.observeTrip(id)

    suspend fun trip(id: Long): TripEntity? = dao.trip(id)

    suspend fun latest(): TripEntity? = dao.latest()

    suspend fun all(): List<TripEntity> = dao.all()

    suspend fun segments(tripId: Long): List<Segment> = withContext(Dispatchers.Default) {
        dao.segments(tripId).map(Codec::toSegment)
    }

    /** The trip's segments as the GPS recorded them (for cutting: the road line is worked out again after). */
    private suspend fun gpsSegments(tripId: Long): List<Segment> = segments(tripId).map(com.canis.hejje.domain.roads.RoadSnap::gps)

    /** Called after a trip's segments change, to match them to the roads again. */
    var afterEdit: (() -> Unit)? = null

    /** Current phone's driver profile (driverName, deviceName), stamped onto newly recorded trips. */
    var currentDriver: () -> Pair<String?, String?> = { null to null }

    /**
     * Replaces a trip's segments with ones put on (or taken off) the roads; its stats are worked
     * out again. Notes, tags, places and vehicle stay. False when the trip changed meanwhile.
     */
    suspend fun replaceSegments(id: Long, segments: List<Segment>): Boolean {
        val before = bundle(id) ?: return false
        if (before.segments.size != segments.size || before.segments.zip(segments).any { (a, b) -> a.startTime != b.start || a.endTime != b.end }) return false
        save(before.trip, before.trip.uuid, segments)
        dao.trip(id)?.let { dao.update(it.copy(startPlace = before.trip.startPlace, endPlace = before.trip.endPlace)) }
        return true
    }

    /** Ids of the trips with a segment not yet matched to the roads (newest first). */
    suspend fun needingRoads(): List<Long> = withContext(Dispatchers.Default) {
        dao.allSegments().groupBy { it.tripId }
            .filter { (_, rows) -> rows.any { com.canis.hejje.domain.roads.RoadSnap.needs(Codec.toSegment(it)) } }
            .keys.sortedDescending()
    }

    /** Ids of the trips with a segment on the roads. */
    suspend fun onRoads(): List<Long> = withContext(Dispatchers.Default) {
        dao.allSegments().groupBy { it.tripId }
            .filter { (_, rows) -> rows.any { Codec.toSegment(it).data.roads?.gpsRoute != null } }
            .keys.sortedDescending()
    }

    /** Every trip's recorded pieces, newest trip first (for measuring stretches). */
    suspend fun tracks(): List<TripTrack> = withContext(Dispatchers.Default) {
        dao.allSegments().groupBy { it.tripId }
            .map { (id, rows) -> TripTrack(id, rows.map(Codec::toSegment)) }
            .sortedByDescending { t -> t.segments.firstOrNull()?.start ?: 0L }
    }

    /** The last learned fuel scale and the trips (and fuel unit) it came from. */
    @Volatile private var fuelScaleCache: Pair<List<Any>, FuelScale?>? = null

    /**
     * [vehicleId]'s own fuel colour scale, learned from its [FuelScale.TRIPS] most recent trips
     * with fuel figures in [unit]; null while they hold too little driving. Learned again only
     * when those trips change.
     */
    suspend fun learnedFuelScale(unit: String, vehicleId: Long = com.canis.hejje.domain.Vehicle.FIRST_ID): FuelScale? {
        val recent = dao.withFuel(vehicleId, vehicleId == com.canis.hejje.domain.Vehicle.FIRST_ID, FuelScale.TRIPS)
        val key: List<Any> = recent.map { listOf(it.id, it.startTime, it.endTime, it.distanceM, it.segmentCount) } + unit + vehicleId
        fuelScaleCache?.let { (k, scale) -> if (k == key) return scale }
        val scale = withContext(Dispatchers.Default) {
            FuelScale.learn(recent.flatMap { t -> dao.segments(t.id).map(Codec::toSegment) }, unit)
        }
        fuelScaleCache = key to scale
        return scale
    }

    private suspend fun bundle(id: Long): TripBundle? {
        val trip = dao.trip(id) ?: return null
        return TripBundle(trip, dao.segments(id), dao.tagIds(id))
    }

    /** The vehicle a trip was made in. */
    fun vehicleOf(vehicleId: Long?): Vehicle = Garage.of(garage(), vehicleId)

    private suspend fun save(
        base: TripEntity?,
        uuid: String,
        segments: List<Segment>,
        vehicleId: Long? = base?.vehicleId,
        passenger: Boolean = base?.passenger ?: false,
    ): Long {
        val vehicle = vehicleOf(vehicleId)
        val entity = withContext(Dispatchers.Default) {
            Codec.buildTrip(base, uuid, segments, vehicle, passenger).copy(vehicleId = vehicleId)
        }
        val rows = withContext(Dispatchers.Default) { segments.map { Codec.toEntity(0, it) } }
        return db.withTransaction {
            val id = if (base != null && base.id != 0L && dao.trip(base.id) != null) {
                dao.update(entity)
                dao.deleteSegments(base.id)
                base.id
            } else {
                dao.insert(entity.copy(id = 0))
            }
            dao.insertSegments(rows.map { SegmentEntity(0, id, it.startTime, it.endTime, it.data) })
            id
        }
    }

    /**
     * Stores a finished recording. It continues the previous trip as a new segment when it began
     * within the merge gap, otherwise it becomes a new trip.
     * @return the trip id, or null if the trip was shorter than the minimum length.
     */
    suspend fun addRecording(
        segment: Segment,
        mergeGapMs: Long,
        minTripM: Int,
        vehicleId: Long? = null,
        passenger: Boolean = false,
    ): Long? {
        val last = dao.latest()
        // Only the same vehicle (and the same driver) continues a trip: a car drive and a bike
        // ride half an hour later are two trips.
        // A trip whose vehicle is not known yet never joins one: they may well be two vehicles.
        val sameRide = last != null && vehicleOf(last.vehicleId).id == vehicleOf(vehicleId).id && last.passenger == passenger &&
            !vehicleOf(vehicleId).unset
        if (last != null && sameRide && TripEditor.continuesTrip(last.endTime, segment.start, mergeGapMs)) {
            return save(last, last.uuid, segments(last.id) + segment)
        }
        if (minTripM > 0 && StatsCalculator.compute(listOf(segment)).distanceM < minTripM) return null
        val (driver, device) = currentDriver()
        val id = save(null, UUID.randomUUID().toString(), listOf(segment), vehicleId, passenger)
        if (!driver.isNullOrBlank() || !device.isNullOrBlank()) {
            dao.trip(id)?.let { dao.update(it.copy(driverName = driver, driverDevice = device)) }
        }
        return id
    }

    /** Moves a trip to another vehicle, or marks who drove; its stats are worked out again for it. */
    suspend fun setVehicle(id: Long, vehicleId: Long, passenger: Boolean): Undo? {
        val before = bundle(id) ?: return null
        val segments = segments(id)
        if (segments.isEmpty()) return null
        save(before.trip, before.trip.uuid, segments, vehicleId, passenger)
        dao.trip(id)?.let { dao.update(it.copy(startPlace = before.trip.startPlace, endPlace = before.trip.endPlace)) }
        return Undo(listOf(before))
    }

    /** Inserts a complete trip (import). */
    suspend fun insertTrip(
        uuid: String,
        segments: List<Segment>,
        note: String,
        startPlace: String?,
        endPlace: String?,
        tags: List<String>,
        vehicleId: Long? = null,
        passenger: Boolean = false,
        driverName: String? = null,
        driverDevice: String? = null,
    ): Long {
        val id = save(null, uuid, segments, vehicleId, passenger)
        dao.trip(id)?.let {
            dao.update(
                it.copy(
                    note = note,
                    startPlace = startPlace,
                    endPlace = endPlace,
                    driverName = driverName?.takeIf(String::isNotBlank),
                    driverDevice = driverDevice?.takeIf(String::isNotBlank),
                ),
            )
        }
        tags.forEach { setTag(id, it, true) }
        return id
    }

    suspend fun byUuid(uuid: String): TripEntity? = dao.byUuid(uuid)

    /**
     * A trip as another phone saved it (two-way GitHub sync): replaces the one here with the same
     * uuid (keeping its id), or adds it.
     */
    suspend fun applyFromBackup(
        uuid: String,
        segments: List<Segment>,
        note: String,
        startPlace: String?,
        endPlace: String?,
        tags: List<String>,
        vehicleId: Long?,
        passenger: Boolean,
        driverName: String? = null,
        driverDevice: String? = null,
    ): Long {
        val existing = dao.byUuid(uuid)
            ?: return insertTrip(uuid, segments, note, startPlace, endPlace, tags, vehicleId, passenger, driverName, driverDevice)
        val id = save(existing, uuid, segments, vehicleId, passenger)
        dao.trip(id)?.let {
            dao.update(
                it.copy(
                    note = note,
                    startPlace = startPlace,
                    endPlace = endPlace,
                    driverName = driverName?.takeIf(String::isNotBlank) ?: existing.driverName,
                    driverDevice = driverDevice?.takeIf(String::isNotBlank) ?: existing.driverDevice,
                ),
            )
        }
        val now = tagNames(id).toSet()
        (now - tags.toSet()).forEach { setTag(id, it, false) }
        (tags.toSet() - now).forEach { setTag(id, it, true) }
        return id
    }

    /** Assigns driver name/phone to a trip that doesn't have one yet (or updates it). */
    suspend fun setDriver(id: Long, driverName: String?, driverDevice: String?) {
        dao.trip(id)?.let {
            dao.update(
                it.copy(
                    driverName = driverName?.takeIf(String::isNotBlank),
                    driverDevice = driverDevice?.takeIf(String::isNotBlank),
                ),
            )
        }
    }

    suspend fun delete(id: Long): Undo? {
        val before = bundle(id) ?: return null
        dao.delete(id)
        return Undo(listOf(before))
    }

    suspend fun trim(id: Long, newStart: Long, newEnd: Long): Undo? {
        val before = bundle(id) ?: return null
        val kept = TripEditor.trim(gpsSegments(id), newStart, newEnd)
        if (kept.isEmpty()) return null
        save(before.trip, before.trip.uuid, kept)
        afterEdit?.invoke()
        return Undo(listOf(before))
    }

    /** Splits a trip in two at [at]. The second part becomes a new trip with the same tags. */
    suspend fun split(id: Long, at: Long): Undo? {
        val before = bundle(id) ?: return null
        val (a, b) = TripEditor.split(gpsSegments(id), at)
        if (a.isEmpty() || b.isEmpty()) return null
        // All or nothing: a split cut short must not leave the first half saved and the second lost.
        val newId = db.withTransaction {
            save(before.trip, before.trip.uuid, a)
            save(null, UUID.randomUUID().toString(), b, before.trip.vehicleId, before.trip.passenger).also { id ->
                dao.trip(id)?.let {
                    if (before.trip.driverName != null || before.trip.driverDevice != null) {
                        dao.update(it.copy(driverName = before.trip.driverName, driverDevice = before.trip.driverDevice))
                    }
                }
                before.tagIds.forEach { dao.addTripTag(TripTagEntity(id, it)) }
            }
        }
        afterEdit?.invoke()
        return Undo(listOf(before), listOf(newId))
    }

    /**
     * Joins two trips. The time between them becomes a stop. Trips that overlap in time are not
     * joined (null): their minutes would be counted twice.
     */
    suspend fun merge(idA: Long, idB: Long): Undo? {
        val a = bundle(idA) ?: return null
        val b = bundle(idB) ?: return null
        val (first, second) = if (a.trip.startTime <= b.trip.startTime) a to b else b to a
        if (second.trip.startTime < first.trip.endTime) return null
        val merged = TripEditor.merge(segments(first.trip.id), segments(second.trip.id))
        val note = listOf(first.trip.note, second.trip.note).filter { it.isNotBlank() }.joinToString("\n")
        db.withTransaction {
            save(first.trip.copy(note = note, endPlace = second.trip.endPlace, endLat = second.trip.endLat, endLon = second.trip.endLon), first.trip.uuid, merged)
            second.tagIds.forEach { dao.addTripTag(TripTagEntity(first.trip.id, it)) }
            dao.delete(second.trip.id)
        }
        return Undo(listOf(a, b))
    }

    suspend fun undo(undo: Undo) = db.withTransaction {
        undo.remove.forEach { dao.delete(it) }
        undo.restore.forEach { b ->
            dao.insert(b.trip) // replaces the edited row; its segments and tags go with it
            dao.insertSegments(b.segments.map { SegmentEntity(0, b.trip.id, it.startTime, it.endTime, it.data) })
            b.tagIds.forEach { dao.addTripTag(TripTagEntity(b.trip.id, it)) }
        }
    }

    /** Recalculates the stored stats of every trip, e.g. after the scoring changed. Keeps notes, tags and places. */
    suspend fun recomputeAll() {
        for (t in dao.all()) {
            val segments = segments(t.id)
            if (segments.isEmpty()) continue
            val rebuilt = withContext(Dispatchers.Default) { Codec.buildTrip(t, t.uuid, segments, vehicleOf(t.vehicleId)) }
                .copy(vehicleId = t.vehicleId)
            dao.update(rebuilt.copy(startPlace = t.startPlace, endPlace = t.endPlace))
        }
    }

    /** The trips just before and after this one, in start time order. */
    suspend fun neighbours(id: Long): Pair<TripEntity?, TripEntity?> {
        val trip = dao.trip(id) ?: return null to null
        return dao.before(trip.startTime, trip.id) to dao.after(trip.startTime, trip.id)
    }

    suspend fun setNote(id: Long, note: String) {
        dao.trip(id)?.let { dao.update(it.copy(note = note)) }
    }

    suspend fun setPlaces(id: Long, start: String?, end: String?) {
        dao.trip(id)?.let { dao.update(it.copy(startPlace = start ?: it.startPlace, endPlace = end ?: it.endPlace)) }
    }

    suspend fun withoutPlaces(limit: Int): List<TripEntity> = dao.withoutPlaces(limit)

    suspend fun setTag(tripId: Long, name: String, on: Boolean) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        val tag = dao.tagByName(clean) ?: run {
            dao.insertTag(TagEntity(name = clean))
            dao.tagByName(clean) ?: return
        }
        if (on) dao.addTripTag(TripTagEntity(tripId, tag.id)) else dao.removeTripTag(tripId, tag.id)
    }

    suspend fun createTag(name: String) {
        if (name.isNotBlank() && dao.tagByName(name.trim()) == null) dao.insertTag(TagEntity(name = name.trim()))
    }

    suspend fun deleteTag(id: Long) = dao.deleteTag(id)

    suspend fun tagNames(tripId: Long): List<String> = dao.tagNames(tripId)

    suspend fun allTags(): List<TagEntity> = dao.tags()

    suspend fun deleteEverything() = db.withTransaction {
        dao.deleteAll()
        dao.deleteCustomTags()
        db.zones().deleteAll()
        db.places().deleteAll()
        db.raw().deleteAll()
        db.log().deleteAll()
        db.stopAsks().deleteAll()
    }
}
