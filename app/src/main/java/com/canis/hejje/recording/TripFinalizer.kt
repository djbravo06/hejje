package com.canis.hejje.recording

import android.content.Context
import com.canis.hejje.R
import com.canis.hejje.data.DriveLog
import com.canis.hejje.data.LogKind
import com.canis.hejje.data.RawBuffer
import com.canis.hejje.data.SettingsStore
import com.canis.hejje.data.TripRepository
import com.canis.hejje.data.db.RawDao
import com.canis.hejje.data.toPlace
import com.canis.hejje.domain.Places
import com.canis.hejje.domain.Segment
import com.canis.hejje.domain.SegmentData
import com.canis.hejje.domain.StartGap
import com.canis.hejje.obd.ObdRows
import com.canis.hejje.obd.ObdTrack
import com.canis.hejje.domain.ProcessorConfig
import com.canis.hejje.domain.StatsCalculator
import com.canis.hejje.domain.TripProcessor
import com.canis.hejje.work.PlaceWorker
import com.canis.hejje.work.RoadWorker
import com.canis.hejje.work.SummaryWorker
import com.canis.hejje.widget.HejjeWidget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** Turns the raw fixes of a finished recording into a stored trip and discards the raw data. */
class TripFinalizer(
    private val context: Context,
    private val rawDao: RawDao,
    private val trips: TripRepository,
    private val settings: SettingsStore,
    private val log: DriveLog? = null,
    private val zones: com.canis.hejje.data.db.ZoneDao? = null,
    private val obd: com.canis.hejje.data.db.ObdDao? = null,
) {
    /** Told when the car is parked after a saved drive (for food and coffee stops). */
    var afterParked: (suspend (parkedAt: Long) -> Unit)? = null

    /** A recording that never got going (a vehicle's Bluetooth connected, nobody drove): nothing is kept. */
    suspend fun discard(session: String) = withContext(Dispatchers.Default) {
        rawDao.delete(session)
        obd?.delete(session)
        HejjeWidget.refresh(context)
    }

    /**
     * @param vehicleId the garage vehicle it was made in (null: the one used last).
     * @param passenger someone else drove: the trip is kept, the parked spot does not move.
     */
    suspend fun finalize(
        session: String, start: Long, end: Long, vehicleId: Long? = null, passenger: Boolean = false,
        /** Started by motion: it began after setting off, and what was missed is said so. */
        motion: Boolean = false,
    ): Long? = withContext(Dispatchers.Default) {
        val raw = rawDao.points(session).map(RawBuffer::toRaw)
        val s = settings.current
        val vehicle = s.vehicle(vehicleId ?: s.lastVehicleId)
        val processed = TripProcessor.process(
            raw, start, end,
            ProcessorConfig(vehicle.brakeThreshold, vehicle.accelThreshold, useSensors = !vehicle.kind.twoWheeler),
        )
        if (processed == null) {
            log?.add(LogKind.NO_GPS)
            rawDao.delete(session)
            obd?.delete(session)
            if (end - start > 60_000) {
                settings.update { it.copy(lastProblem = context.getString(R.string.problem_no_gps), lastProblemAt = System.currentTimeMillis()) }
            }
            return@withContext null
        }
        val segment = withObd(processed, session, s, vehicle.id).let { if (motion) withStartGap(it, s) else it }
        val tripId = trips.addRecording(segment, s.mergeGapMs, s.minTripM, vehicle.id, passenger)
        val distance = segment.data.profile.dist.sum().toDouble().roundToLong().toString()
        when {
            tripId == null -> log?.add(LogKind.TRIP_SHORT, distance)
            (trips.trip(tripId)?.startTime ?: segment.start) < segment.start -> log?.add(LogKind.TRIP_MERGED, distance, tripId)
            else -> log?.add(LogKind.TRIP_SAVED, distance, tripId)
        }
        if (tripId != null) {
            val share = StatsCalculator.compute(listOf(segment), vehicle).sensorShare
            log?.add(LogKind.SENSORS, (share * 100).roundToInt().toString(), tripId)
        }
        rawDao.delete(session) // only after the trip is safely stored
        obd?.delete(session)
        val route = segment.data.route
        // A passenger did not park anything; nor did an unknown vehicle (until you say which it was).
        if (route.size > 0 && !passenger && !vehicle.unset) {
            settings.update { it.copy(parkedLat = route.lat.last(), parkedLon = route.lon.last(), parkedAt = end, lastVehicleId = vehicle.id) }
            runCatching { afterParked?.invoke(end) }
        }
        if (tripId != null) {
            autoTag(tripId)
            if (vehicle.unset && !passenger) trips.trip(tripId)?.let { trip ->
                val last = s.lastVehicleId
                val choices = com.canis.hejje.domain.Garage.active(s.vehicles).sortedBy { if (it.id == last) 0 else 1 }
                com.canis.hejje.notify.Notifier(context).vehicleQuestion(trip, choices)
            }
            SummaryWorker.schedule(context, tripId, s)
            PlaceWorker.enqueue(context)
            RoadWorker.enqueue(context)
        }
        HejjeWidget.refresh(context)
        tripId
    }

    /** A drive started by motion: where it probably began (the parking spot, Home), or that this is not known. */
    private suspend fun withStartGap(segment: Segment, s: com.canis.hejje.data.SettingsData): Segment {
        val r = segment.data.route
        if (r.size == 0) return segment
        val homes = zones?.all()?.map { it.toPlace() }.orEmpty().filter { it.icon == "home" }
        val parked = if (s.parkedLat != null && s.parkedLon != null) s.parkedLat to s.parkedLon else null
        val gap = StartGap.probable(r.lat[0], r.lon[0], parked, homes) ?: return segment
        val d = segment.data
        return Segment(segment.start, segment.end, SegmentData(d.route, d.profile, d.events, d.baro, d.obd, d.lean, gap))
    }

    /** The segment with the car's readings from this recording added, when there are any. */
    private suspend fun withObd(segment: Segment, session: String, s: com.canis.hejje.data.SettingsData, vehicleId: Long): Segment {
        val rows = obd?.points(session).orEmpty()
        if (rows.isEmpty()) return segment
        val p = segment.data.profile
        // The engine settings of the car the trip was made in.
        val car = s.car(vehicleId)
        val track = ObdTrack.build(
            ObdRows.samples(rows), segment.start, p.stepMs, p.size, car.fuel, car.engineCc, ObdRows.health(rows), car.rpmLimit, car.maxRpm,
        )
            ?: return segment
        val d = segment.data
        return Segment(segment.start, segment.end, SegmentData(d.route, d.profile, d.events, d.baro, track, d.lean, d.startGap))
    }

    /** Home <-> Work trips become "Commute", and a place's own tag goes on trips that end there. */
    private suspend fun autoTag(tripId: Long) {
        val dao = zones ?: return
        val trip = trips.trip(tripId) ?: return
        val places = dao.all().map { it.toPlace() }
        val tags = Places.autoTags(Places.placeAt(trip.startLat, trip.startLon, places), Places.placeAt(trip.endLat, trip.endLon, places))
        tags.forEach { trips.setTag(tripId, it, true) }
    }

    /** A recording whose end we never saw (crash, power loss): it ends at its last fix. */
    suspend fun finalizeOrphan(session: String) {
        val first = rawDao.firstTime(session) ?: return
        val last = rawDao.lastTime(session) ?: return
        if (last <= first) {
            rawDao.delete(session)
            obd?.delete(session)
            return
        }
        finalize(session, first, last)
    }

    /** OBD readings left from recordings that no longer exist (no GPS fixes kept), except [keep]'s. */
    suspend fun purgeObd(keep: String?) {
        val dao = obd ?: return
        val live = rawDao.sessions().toSet()
        for (session in dao.sessions()) if (session != keep && session !in live) dao.delete(session)
    }
}
