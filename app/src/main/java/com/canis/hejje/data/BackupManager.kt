package com.canis.hejje.data

import com.canis.hejje.domain.BackupRoadSegment
import com.canis.hejje.data.db.RoadSegmentEntity
import android.content.Context
import android.net.Uri
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import com.canis.hejje.BuildConfig
import com.canis.hejje.data.db.HejjeDb
import com.canis.hejje.data.db.ZoneEntity
import com.canis.hejje.domain.BackupFile
import com.canis.hejje.domain.BackupSegment
import com.canis.hejje.domain.BackupTrip
import com.canis.hejje.domain.BackupZone
import com.canis.hejje.domain.Gpx
import com.canis.hejje.domain.HejjeJson
import com.canis.hejje.domain.ProcessorConfig
import com.canis.hejje.domain.Segment
import com.canis.hejje.domain.TripProcessor
import com.canis.hejje.domain.Zone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import java.io.BufferedInputStream
import java.io.InputStream
import java.io.OutputStream
import java.time.LocalDate
import java.util.UUID
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.math.max
import kotlin.math.min

data class ImportResult(val added: Int = 0, val duplicates: Int = 0, val failed: Int = 0)

class BackupManager(
    private val context: Context,
    private val db: HejjeDb,
    private val trips: TripRepository,
    private val settings: SettingsStore,
) {
    private class Known(val uuid: String, val start: Long, val end: Long)

    @OptIn(ExperimentalSerializationApi::class)
    suspend fun writeBackup(out: OutputStream) = withContext(Dispatchers.IO) {
        val file = BackupFile(
            exportedAt = System.currentTimeMillis(),
            appVersion = BuildConfig.VERSION_NAME,
            settings = settings.export(settings.current),
            tags = trips.allTags().map { it.name },
            zones = db.zones().all().map { BackupZone(it.name, it.lat, it.lon, it.radiusM, it.icon, it.hide, it.tag, it.rating, it.purpose) },
            roadSegments = db.roadSegments().all().sortedBy { it.createdAt }.map { BackupRoadSegment(it.name, it.aLat, it.aLon, it.bLat, it.bLon) },
            trips = trips.all().map { t ->
                BackupTrip(
                    t.uuid, t.note, t.startPlace, t.endPlace, trips.tagNames(t.id),
                    trips.segments(t.id).map { BackupSegment(it.start, it.end, it.data) },
                    t.vehicleId, t.passenger, t.driverName, t.driverDevice,
                )
            },
        )
        GZIPOutputStream(out).use { HejjeJson.encodeToStream(BackupFile.serializer(), file, it) }
    }

    /**
     * The backup as separate files, for a backup that only sends what changed (GitHub): one per trip
     * ("trips/<uuid>.json.gz") and one with the settings, tags and places ("meta.json.gz"). The same
     * data always gives the same bytes, so unchanged files can be recognised and skipped.
     */
    @OptIn(ExperimentalSerializationApi::class)
    suspend fun files(): Map<String, ByteArray> = withContext(Dispatchers.IO) {
        fun gz(write: (OutputStream) -> Unit): ByteArray = java.io.ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use(write) }.toByteArray()
        val meta = BackupFile(
            settings = settings.export(settings.current),
            tags = trips.allTags().map { it.name },
            zones = db.zones().all().map { BackupZone(it.name, it.lat, it.lon, it.radiusM, it.icon, it.hide, it.tag, it.rating, it.purpose) },
            roadSegments = db.roadSegments().all().sortedBy { it.createdAt }.map { BackupRoadSegment(it.name, it.aLat, it.aLon, it.bLat, it.bLon) },
        )
        val out = LinkedHashMap<String, ByteArray>()
        out[META_FILE] = gz { HejjeJson.encodeToStream(BackupFile.serializer(), meta, it) }
        for (t in trips.all()) {
            val trip = BackupTrip(
                t.uuid, t.note, t.startPlace, t.endPlace, trips.tagNames(t.id),
                trips.segments(t.id).map { BackupSegment(it.start, it.end, it.data) },
                t.vehicleId, t.passenger, t.driverName, t.driverDevice,
            )
            out[TRIPS_DIR + t.uuid + ".json.gz"] = gz { HejjeJson.encodeToStream(BackupTrip.serializer(), trip, it) }
        }
        out
    }

    // ---- Two-way GitHub sync: the parts of the backup files, item by item ----

    @OptIn(ExperimentalSerializationApi::class)
    fun decodeMeta(bytes: ByteArray): BackupFile = HejjeJson.decodeFromStream(BackupFile.serializer(), GZIPInputStream(bytes.inputStream()))

    @OptIn(ExperimentalSerializationApi::class)
    fun encodeMeta(meta: BackupFile): ByteArray =
        java.io.ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { HejjeJson.encodeToStream(BackupFile.serializer(), meta, it) } }.toByteArray()

    @OptIn(ExperimentalSerializationApi::class)
    fun decodeTrip(bytes: ByteArray): BackupTrip = HejjeJson.decodeFromStream(BackupTrip.serializer(), GZIPInputStream(bytes.inputStream()))

    @OptIn(ExperimentalSerializationApi::class)
    fun encodeTrip(t: BackupTrip): ByteArray =
        java.io.ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { HejjeJson.encodeToStream(BackupTrip.serializer(), t, it) } }.toByteArray()

    /** A trip from another phone: added, or replacing the one with its uuid. False if it has no drive in it. */
    suspend fun applyTrip(t: BackupTrip): Boolean {
        val segs = t.segments.map { Segment(it.start, it.end, it.data) }.filter { it.end > it.start }
        if (segs.isEmpty()) return false
        if (trips.byUuid(t.uuid) == null) {
            // The same drive already here under another id (an earlier import) is not added twice.
            val known = trips.all().map { Known(it.uuid, it.startTime, it.endTime) }
            if (isDuplicate(known, t.uuid, segs.minOf { it.start }, segs.maxOf { it.end })) return false
        }
        trips.applyFromBackup(t.uuid, segs, t.note, t.startPlace, t.endPlace, t.tags, t.vehicleId, t.passenger, t.driverName, t.driverDevice)
        return true
    }

    /** "Indiranagar → MG Road", to name a trip in a question. */
    suspend fun tripTitle(uuid: String): String? = trips.byUuid(uuid)?.let { t ->
        listOfNotNull(t.startPlace?.substringBefore(','), t.endPlace?.substringBefore(',')).joinToString(" → ").ifEmpty { null }
    }

    suspend fun deleteTripByUuid(uuid: String) {
        trips.byUuid(uuid)?.let { trips.delete(it.id) }
    }

    /** Adds places, saved segments and tags from another phone (only ones not here yet). */
    suspend fun addMeta(zones: List<BackupZone>, roads: List<BackupRoadSegment>, tags: List<String>) {
        tags.forEach { trips.createTag(it) }
        val haveRoads = db.roadSegments().all().map { roadKey(it.aLat, it.aLon, it.bLat, it.bLon) }.toSet()
        roads.filter { roadKey(it.aLat, it.aLon, it.bLat, it.bLon) !in haveRoads }
            .forEach { db.roadSegments().upsert(RoadSegmentEntity(name = it.name, aLat = it.aLat, aLon = it.aLon, bLat = it.bLat, bLon = it.bLon, createdAt = System.currentTimeMillis())) }
        val haveZones = db.zones().all().map { zoneKey(it.lat, it.lon, it.radiusM) }.toSet()
        zones.filter { zoneKey(it.lat, it.lon, it.radiusM) !in haveZones }
            .forEach { db.zones().upsert(ZoneEntity(0, it.name, it.lat, it.lon, it.radiusM, it.icon, it.hide, it.tag, it.rating, it.purpose)) }
    }

    /** Deletes places and saved segments by their keys ([zoneKey], [roadKey]). */
    suspend fun deleteMeta(zoneKeys: Set<String>, roadKeys: Set<String>) {
        db.zones().all().filter { zoneKey(it.lat, it.lon, it.radiusM) in zoneKeys }.forEach { db.zones().delete(it.id) }
        db.roadSegments().all().filter { roadKey(it.aLat, it.aLon, it.bLat, it.bLon) in roadKeys }.forEach { db.roadSegments().delete(it.id) }
    }

    /** Restores from files made by [files]: adds the trips not already here, the places and tags. */
    @OptIn(ExperimentalSerializationApi::class)
    suspend fun restoreFiles(files: Map<String, ByteArray>): ImportResult = withContext(Dispatchers.IO) {
        val meta = files[META_FILE]?.let { HejjeJson.decodeFromStream(BackupFile.serializer(), GZIPInputStream(it.inputStream())) } ?: BackupFile()
        val list = files.filterKeys { it.startsWith(TRIPS_DIR) }.values.map { HejjeJson.decodeFromStream(BackupTrip.serializer(), GZIPInputStream(it.inputStream())) }
        val known = trips.all().map { Known(it.uuid, it.startTime, it.endTime) }.toMutableList()
        importBackup(meta.copy(trips = list), known)
    }

    suspend fun export(uri: Uri) = withContext(Dispatchers.IO) {
        context.contentResolver.openOutputStream(uri, "wt")?.use { writeBackup(it) } ?: error("Cannot open file")
    }

    /** Imports a Hejje backup or a GPX file; the type is detected from the content. */
    suspend fun import(uri: Uri): ImportResult = withContext(Dispatchers.IO) {
        context.contentResolver.openInputStream(uri)?.use { read(it) } ?: ImportResult(failed = 1)
    }

    @OptIn(ExperimentalSerializationApi::class)
    suspend fun read(input: InputStream): ImportResult = withContext(Dispatchers.IO) {
        val stream = BufferedInputStream(input)
        stream.mark(4)
        val b0 = stream.read()
        val b1 = stream.read()
        stream.reset()
        val known = trips.all().map { Known(it.uuid, it.startTime, it.endTime) }.toMutableList()
        when {
            b0 == 0x1f && b1 == 0x8b -> importBackup(HejjeJson.decodeFromStream(BackupFile.serializer(), GZIPInputStream(stream)), known)
            b0 == '{'.code -> importBackup(HejjeJson.decodeFromStream(BackupFile.serializer(), stream), known)
            else -> importGpx(stream.readBytes().toString(Charsets.UTF_8), known)
        }
    }

    private fun isDuplicate(known: List<Known>, uuid: String?, start: Long, end: Long): Boolean = known.any { k ->
        val overlap = min(k.end, end) - max(k.start, start)
        k.uuid == uuid || overlap > 0.5 * min(k.end - k.start, end - start).coerceAtLeast(1)
    }

    private suspend fun importBackup(file: BackupFile, known: MutableList<Known>): ImportResult {
        require(file.format == BackupFile.FORMAT) { "Not a Hejje backup" }
        require(file.version <= BackupFile.VERSION) { "Backup was made by a newer version of the app" }
        var added = 0
        var duplicates = 0
        var failed = 0
        file.tags.forEach { trips.createTag(it) }
        val roads = db.roadSegments().all()
        file.roadSegments.filter { r -> roads.none { it.aLat == r.aLat && it.aLon == r.aLon && it.bLat == r.bLat && it.bLon == r.bLon } }
            .forEach { db.roadSegments().upsert(RoadSegmentEntity(name = it.name, aLat = it.aLat, aLon = it.aLon, bLat = it.bLat, bLon = it.bLon, createdAt = System.currentTimeMillis())) }
        val zones = db.zones().all()
        file.zones.filter { z -> zones.none { it.lat == z.lat && it.lon == z.lon && it.radiusM == z.radiusM } }
            .forEach { db.zones().upsert(ZoneEntity(0, it.name, it.lat, it.lon, it.radiusM, it.icon, it.hide, it.tag, it.rating, it.purpose)) }
        // The vehicles first, so restored trips find theirs (and are worked out for the right kind).
        if (file.settings.isNotEmpty()) settings.import(file.settings)
        for (t in file.trips) {
            val segs = t.segments.map { Segment(it.start, it.end, it.data) }.filter { it.end > it.start }
            if (segs.isEmpty()) { failed++; continue }
            val start = segs.minOf { it.start }
            val end = segs.maxOf { it.end }
            if (isDuplicate(known, t.uuid, start, end)) { duplicates++; continue }
            runCatching { trips.insertTrip(t.uuid, segs, t.note, t.startPlace, t.endPlace, t.tags, t.vehicleId, t.passenger, t.driverName, t.driverDevice) }
                .onSuccess { added++; known += Known(t.uuid, start, end) }
                .onFailure { failed++ }
        }
        return ImportResult(added, duplicates, failed)
    }

    private suspend fun importGpx(text: String, known: MutableList<Known>): ImportResult {
        val tracks = Gpx.parse(text)
        if (tracks.isEmpty()) return ImportResult(failed = 1)
        var added = 0
        var duplicates = 0
        var failed = 0
        val s = settings.current
        val cfg = ProcessorConfig(s.brakeThreshold, s.accelThreshold)
        // Long pauses split a track into trips, like recordings (90 min unless set otherwise).
        val gapMs = s.mergeGapMs.takeIf { it > 0 } ?: GPX_TRIP_GAP_MS
        for (track in tracks) for (parts in Gpx.trips(track.segments, gapMs)) {
            // Each part is sorted, so its first and last points are its real start and end.
            val segs = parts.mapNotNull { pts -> TripProcessor.process(pts, pts.first().t, pts.last().t, cfg) }
            if (segs.isEmpty()) { failed++; continue }
            val start = segs.minOf { it.start }
            val end = segs.maxOf { it.end }
            if (isDuplicate(known, null, start, end)) { duplicates++; continue }
            val uuid = UUID.randomUUID().toString()
            trips.insertTrip(uuid, segs, track.name.orEmpty().takeIf { it != DEFAULT_GPX_NAME }.orEmpty(), null, null, emptyList())
            known += Known(uuid, start, end)
            added++
        }
        return ImportResult(added, duplicates, failed)
    }

    suspend fun gpx(tripId: Long): String {
        val zones = db.zones().all().filter { it.hide }.map { Zone(it.lat, it.lon, it.radiusM) }
        val trip = trips.trip(tripId)
        val name = trip?.note?.lineSequence()?.firstOrNull()?.takeIf { it.isNotBlank() } ?: DEFAULT_GPX_NAME
        return Gpx.write(name, "Hejje ${BuildConfig.VERSION_NAME}", Gpx.pointsOf(trips.segments(tripId), zones))
    }

    suspend fun exportGpx(tripId: Long, uri: Uri) = withContext(Dispatchers.IO) {
        val text = gpx(tripId)
        context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray()) } ?: error("Cannot open file")
    }

    /** Writes a dated backup into the chosen folder and keeps only the newest few. */
    suspend fun autoBackup(): Boolean = withContext(Dispatchers.IO) {
        val s = settings.current
        val tree = s.backupUri?.let { DocumentFile.fromTreeUri(context, it.toUri()) } ?: return@withContext false
        if (!tree.canWrite()) return@withContext false
        val name = "$PREFIX${LocalDate.now()}$EXTENSION"
        tree.findFile(name)?.delete()
        val file = tree.createFile("application/octet-stream", name) ?: return@withContext false
        context.contentResolver.openOutputStream(file.uri)?.use { writeBackup(it) } ?: return@withContext false
        tree.listFiles().filter { it.name?.startsWith(PREFIX) == true }
            .sortedByDescending { it.name }.drop(s.backupKeep.coerceAtLeast(1)).forEach { it.delete() }
        settings.update { it.copy(lastBackup = System.currentTimeMillis()) }
        true
    }

    companion object {
        const val PREFIX = "hejje-backup-"
        const val EXTENSION = ".hejje"
        private const val DEFAULT_GPX_NAME = "Drive"
        /** A pause longer than this splits an imported track into trips when trips never continue. */
        private const val GPX_TRIP_GAP_MS = 90 * 60_000L

        fun backupName(): String = "$PREFIX${LocalDate.now()}$EXTENSION"

        /** Paths of the separate-files backup ([files]). */
        const val META_FILE = "meta.json.gz"
        /** What tells two places, or two saved segments, apart when syncing. */
        fun zoneKey(lat: Double, lon: Double, radiusM: Double) = "$lat,$lon,$radiusM"
        fun roadKey(aLat: Double, aLon: Double, bLat: Double, bLon: Double) = "$aLat,$aLon,$bLat,$bLon"
        const val TRIPS_DIR = "trips/"
    }
}
