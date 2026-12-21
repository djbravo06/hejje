package com.canis.hejje.data

import android.content.Context
import android.net.Uri
import android.os.Build
import android.util.Base64
import androidx.core.content.edit
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.canis.hejje.BuildConfig
import com.canis.hejje.HejjeApp
import com.canis.hejje.data.db.TripWithTags
import com.canis.hejje.domain.BackupFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Where Hejje keeps its data. Ordinals are stored: only add at the end.
 * - [DEVICE_ONLY]: offline on this phone only (homelab sync is paused).
 * - [HOMELAB]: keeps the local copy on this phone and connects to your homelab server so
 *   multiple phones (e.g. yours and your dad's) share and back up all data together.
 */
enum class StorageMode { DEVICE_ONLY, HOMELAB }

/** A non-success reply from the homelab server. */
class HomelabError(val code: Int, message: String) : IOException(message)

/** Thrown if sync/transfer is attempted while in [StorageMode.DEVICE_ONLY]. */
class HomelabDisconnectedError : IOException("Homelab mode is turned off")

/** A phone connected to the same homelab server. */
data class HomelabDevice(
    val id: String,
    val name: String,
    val driverName: String = "",
    val lastSeen: Long = 0,
    val lastSync: Long = 0,
    val appVersion: String = "",
    val tripCount: Int = 0,
)

/** Summary returned by the homelab server's status/manifest endpoints. */
data class HomelabServerInfo(
    val serverName: String = "",
    val trips: Int = 0,
    val totalBytes: Long = 0,
    val devices: List<HomelabDevice> = emptyList(),
)

/** Thin HTTP client for the Hejje Homelab Server REST API (`server/server.py`). */
class HomelabApi(
    private val http: OkHttpClient,
    private val baseUrl: String,
    private val token: String,
    private val deviceId: String,
    private val deviceName: String,
    private val driverName: String = "",
    private val appVersion: String = BuildConfig.VERSION_NAME,
) {
    private val base = baseUrl.trimEnd('/')

    private fun Request.Builder.withHeaders(tripCount: Int? = null, auth: Boolean = true): Request.Builder {
        if (auth) header("Authorization", "Bearer $token")
        header("X-Hejje-Device-Id", deviceId)
        header("X-Hejje-Device-Name", Uri.encode(deviceName).orEmpty())
        if (driverName.isNotBlank()) header("X-Hejje-Driver-Name", Uri.encode(driverName).orEmpty())
        header("X-Hejje-App-Version", appVersion)
        if (tripCount != null) header("X-Hejje-Trip-Count", tripCount.toString())
        return this
    }

    fun health(): JsonObject {
        val req = Request.Builder().url("$base/api/health").get().build()
        http.newCall(req).execute().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw HomelabError(r.code, "HTTP ${r.code}")
            return Json.parseToJsonElement(text).jsonObject
        }
    }

    fun status(tripCount: Int? = null): JsonObject {
        val req = Request.Builder().url("$base/api/status").withHeaders(tripCount).get().build()
        return executeJson(req)
    }

    fun register(tripCount: Int): JsonObject {
        val body = buildJsonObject {
            put("deviceId", deviceId)
            put("deviceName", deviceName)
            if (driverName.isNotBlank()) put("driverName", driverName)
            put("appVersion", appVersion)
            put("tripCount", tripCount)
        }
        val req = Request.Builder().url("$base/api/devices/register")
            .withHeaders(tripCount)
            .post(body.toString().toRequestBody(JSON))
            .build()
        return executeJson(req)
    }

    fun manifest(tripCount: Int? = null): JsonObject {
        val req = Request.Builder().url("$base/api/manifest").withHeaders(tripCount).get().build()
        return executeJson(req)
    }

    fun sendLive(payload: JsonObject): JsonObject {
        val req = Request.Builder().url("$base/api/live")
            .withHeaders()
            .post(payload.toString().toRequestBody(JSON))
            .build()
        return executeJson(req)
    }

    fun download(path: String): ByteArray {
        val req = Request.Builder().url("$base/api/files/$path").withHeaders().get().build()
        http.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw HomelabError(r.code, errorMessage(r.body?.string(), r.code))
            return r.body?.bytes() ?: ByteArray(0)
        }
    }

    fun batch(uploads: List<Pair<String, ByteArray>>, deletes: List<String>, tripCount: Int): JsonObject {
        val body = buildJsonObject {
            put(
                "uploads",
                buildJsonArray {
                    for ((path, bytes) in uploads) {
                        add(
                            buildJsonObject {
                                put("path", path)
                                put("sha", GithubBackup.blobSha(bytes))
                                put("content", Base64.encodeToString(bytes, Base64.NO_WRAP))
                            },
                        )
                    }
                },
            )
            put("deletes", JsonArray(deletes.map { JsonPrimitive(it) }))
        }
        val req = Request.Builder().url("$base/api/sync/batch")
            .withHeaders(tripCount)
            .post(body.toString().toRequestBody(JSON))
            .build()
        return executeJson(req)
    }

    private fun executeJson(req: Request): JsonObject {
        http.newCall(req).execute().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw HomelabError(r.code, errorMessage(text, r.code))
            return if (text.isBlank()) JsonObject(emptyMap()) else Json.parseToJsonElement(text).jsonObject
        }
    }

    private fun errorMessage(text: String?, code: Int): String =
        text?.let { runCatching { Json.parseToJsonElement(it).jsonObject["error"]?.jsonPrimitive?.contentOrNull }.getOrNull() }
            ?: "HTTP $code"

    private companion object {
        val JSON = "application/json".toMediaType()
    }
}

/**
 * Connects Hejje to a self-hosted homelab server (`server/server.py`) so multiple phones
 * (e.g. your phone and your dad's phone) can store and share all trips, vehicles, places, tags
 * and saved road segments together.
 *
 * Also manages the user's [StorageMode] choice between [StorageMode.DEVICE_ONLY] and
 * [StorageMode.HOMELAB], and supports explicit one-way transfers in either direction as well as
 * safe two-way sync (deletions from another phone wait for confirmation, just like [GithubBackup]).
 */
class HomelabSync(
    private val context: Context,
    http: OkHttpClient,
    private val backup: BackupManager,
    private val vault: TokenVault = KeystoreVault(VAULT_ALIAS),
    private val batchSize: Int = BATCH_SIZE,
    private val notifier: com.canis.hejje.notify.Notifier? = null,
) {
    data class Config(
        val mode: StorageMode = StorageMode.DEVICE_ONLY,
        val serverUrl: String = "",
        val deviceName: String = "",
        val driverName: String = "",
        val deviceId: String = "",
        val wifiOnly: Boolean = false,
        val hasToken: Boolean = false,
        val frequency: BackupFrequency = BackupFrequency.AFTER_TRIP,
        val pull: PullFrequency = PullFrequency.DAILY,
        /** Optional: stream lightweight live telemetry pings to the homelab while driving (full trip still uploads after parking). */
        val liveStream: Boolean = false,
    ) {
        val configured: Boolean get() = serverUrl.isNotBlank() && hasToken
        val connected: Boolean get() = mode == StorageMode.HOMELAB && configured
    }

    /** Driver name and phone name to stamp on new drives recorded by this phone. */
    fun currentDriver(): Pair<String?, String?> {
        val c = _config.value
        val driver = c.driverName.trim().takeIf { it.isNotEmpty() }
        val device = c.deviceName.trim().takeIf { it.isNotEmpty() }
        return if (driver != null || c.configured) driver to device else null to null
    }

    data class Status(val at: Long = 0, val ok: Boolean = true, val message: String = "", val trips: Int = 0)

    sealed interface Check {
        data class Ok(val info: HomelabServerInfo) : Check
        data class Failed(val reason: Reason) : Check
    }

    enum class Reason { BAD_URL, BAD_TOKEN, NOT_FOUND, NETWORK, NO_VAULT, SERVER_ERROR }

    data class Synced(
        val added: Int,
        val changed: Int,
        val removed: Int,
        val trips: Int,
        val pulled: Int = 0,
        val pending: Int = 0,
        val conflicts: Int = 0,
    )

    private val prefs = context.getSharedPreferences("homelab-sync", Context.MODE_PRIVATE)
    private val http = http.newBuilder().cache(null).callTimeout(60, TimeUnit.SECONDS).build()
    private val lock = Mutex()
    private val baseFile = File(context.filesDir, "homelab-sync-base.json")

    private val _config = MutableStateFlow(readConfig())
    val config: StateFlow<Config> = _config

    private val _status = MutableStateFlow(readStatus())
    val status: StateFlow<Status> = _status

    private val _serverInfo = MutableStateFlow<HomelabServerInfo?>(null)
    val serverInfo: StateFlow<HomelabServerInfo?> = _serverInfo

    private val _pending = MutableStateFlow(readPending())
    val pending: StateFlow<PendingDeletes> = _pending

    private fun ensureDeviceId(): String {
        prefs.getString(DEVICE_ID, null)?.takeIf { it.isNotBlank() }?.let { return it }
        return UUID.randomUUID().toString().also { prefs.edit { putString(DEVICE_ID, it) } }
    }

    private fun defaultDeviceName(): String = Build.MODEL?.takeIf { it.isNotBlank() } ?: "Phone"

    private fun readConfig() = Config(
        mode = StorageMode.entries.getOrElse(prefs.getInt(MODE_KEY, 0)) { StorageMode.DEVICE_ONLY },
        serverUrl = prefs.getString(URL, "").orEmpty(),
        deviceName = prefs.getString(DEVICE_NAME, null)?.takeIf { it.isNotBlank() } ?: defaultDeviceName(),
        driverName = prefs.getString(DRIVER_NAME, "").orEmpty(),
        deviceId = ensureDeviceId(),
        wifiOnly = prefs.getBoolean(WIFI, false),
        hasToken = prefs.contains(TOKEN),
        frequency = BackupFrequency.entries.getOrElse(prefs.getInt(FREQ, BackupFrequency.AFTER_TRIP.ordinal)) { BackupFrequency.AFTER_TRIP },
        pull = PullFrequency.entries.getOrElse(prefs.getInt(PULL, PullFrequency.DAILY.ordinal)) { PullFrequency.DAILY },
        liveStream = prefs.getBoolean(LIVE_STREAM, false),
    )

    private fun readStatus() = Status(
        prefs.getLong(AT, 0),
        prefs.getBoolean(OK, true),
        prefs.getString(MSG, "").orEmpty(),
        prefs.getInt(COUNT, 0),
    )

    private fun readPending(): PendingDeletes =
        prefs.getString(PENDING, null)?.let { runCatching { Json.decodeFromString(PendingDeletes.serializer(), it) }.getOrNull() } ?: PendingDeletes()

    private fun writePending(p: PendingDeletes) {
        prefs.edit { putString(PENDING, Json.encodeToString(PendingDeletes.serializer(), p)) }
        _pending.value = p
    }

    private fun readBase(): SyncBase =
        runCatching { Json.decodeFromString(SyncBase.serializer(), baseFile.readText()) }.getOrNull() ?: SyncBase()

    private fun writeBase(b: SyncBase) {
        val tmp = File(baseFile.path + ".tmp")
        tmp.writeText(Json.encodeToString(SyncBase.serializer(), b))
        tmp.renameTo(baseFile)
    }

    private fun token(): String? = prefs.getString(TOKEN, null)?.let(vault::open)

    /** Turns "192.168.1.50:8420/" or "https://hejje.home/" into a clean base URL, or null if invalid. */
    fun normalizeUrl(raw: String): String? {
        val trimmed = raw.trim().trimEnd('/')
        if (trimmed.isBlank()) return null
        val withScheme = if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
            trimmed
        } else {
            "http://$trimmed"
        }
        val parsed = withScheme.toHttpUrlOrNull() ?: return null
        if (parsed.scheme != "http" && parsed.scheme != "https") return null
        return withScheme
    }

    /** Switches between keeping data on this device only and connecting to the homelab server. */
    fun setMode(mode: StorageMode) {
        prefs.edit { putInt(MODE_KEY, mode.ordinal) }
        _config.value = readConfig()
        schedulePeriodic()
    }

    /** Saves server settings and switches to [StorageMode.HOMELAB]. Empty [token] keeps the saved one. */
    fun save(url: String, token: String?, deviceName: String, wifiOnly: Boolean, driverName: String = _config.value.driverName): Reason? {
        val normalized = normalizeUrl(url) ?: return Reason.BAD_URL
        val sealed = if (token.isNullOrBlank()) null else runCatching { vault.seal(token.trim()) }.getOrNull() ?: return Reason.NO_VAULT
        if (sealed == null && !prefs.contains(TOKEN)) return Reason.BAD_TOKEN
        val cleanName = deviceName.trim().ifBlank { defaultDeviceName() }.take(80)
        val cleanDriver = driverName.trim().take(80)
        prefs.edit {
            putString(URL, normalized)
            putString(DEVICE_NAME, cleanName)
            putString(DRIVER_NAME, cleanDriver)
            putBoolean(WIFI, wifiOnly)
            putInt(MODE_KEY, StorageMode.HOMELAB.ordinal)
            if (sealed != null) putString(TOKEN, sealed)
        }
        _config.value = readConfig()
        schedulePeriodic()
        return null
    }

    fun setFrequency(f: BackupFrequency) {
        prefs.edit { putInt(FREQ, f.ordinal) }
        _config.value = readConfig()
        schedulePeriodic()
    }

    fun setPull(f: PullFrequency) {
        prefs.edit { putInt(PULL, f.ordinal) }
        _config.value = readConfig()
        schedulePeriodic()
    }

    fun setLiveStream(enabled: Boolean) {
        prefs.edit { putBoolean(LIVE_STREAM, enabled) }
        _config.value = readConfig()
    }

    /** Clears the saved homelab server, token and sync state, returning to [StorageMode.DEVICE_ONLY]. */
    fun disconnectAndForget() {
        prefs.edit {
            putInt(MODE_KEY, StorageMode.DEVICE_ONLY.ordinal)
            remove(URL).remove(TOKEN).remove(AT).remove(OK).remove(MSG).remove(COUNT).remove(PENDING)
        }
        baseFile.delete()
        _config.value = readConfig()
        _status.value = readStatus()
        _serverInfo.value = null
        _pending.value = PendingDeletes()
        cancelWorkers()
    }

    private fun api(): HomelabApi? {
        val c = _config.value
        val t = token() ?: return null
        if (c.serverUrl.isBlank()) return null
        return HomelabApi(http, c.serverUrl, t, c.deviceId, c.deviceName, c.driverName)
    }

    private fun parseInfo(obj: JsonObject): HomelabServerInfo {
        val devices = obj["devices"]?.jsonArray?.mapNotNull { el ->
            runCatching {
                val d = el.jsonObject
                HomelabDevice(
                    id = d["id"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    name = d["name"]?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { "Phone" },
                    driverName = d["driverName"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    lastSeen = d["lastSeen"]?.jsonPrimitive?.longOrNull ?: 0L,
                    lastSync = d["lastSync"]?.jsonPrimitive?.longOrNull ?: 0L,
                    appVersion = d["appVersion"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    tripCount = d["tripCount"]?.jsonPrimitive?.intOrNull ?: 0,
                )
            }.getOrNull()
        } ?: emptyList()
        return HomelabServerInfo(
            serverName = obj["serverName"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            trips = obj["trips"]?.jsonPrimitive?.intOrNull ?: 0,
            totalBytes = obj["totalBytes"]?.jsonPrimitive?.longOrNull ?: 0L,
            devices = devices,
        )
    }

    /** Checks reachability and token, registers this phone's name, and refreshes connected devices. */
    suspend fun test(): Check = withContext(Dispatchers.IO) {
        val api = api() ?: return@withContext Check.Failed(Reason.BAD_TOKEN)
        val result = try {
            val localTrips = backup.files().keys.count { it.startsWith(BackupManager.TRIPS_DIR) }
            val info = parseInfo(api.register(localTrips))
            _serverInfo.value = info
            Check.Ok(info)
        } catch (e: HomelabError) {
            Check.Failed(reasonOf(e))
        } catch (e: IOException) {
            Check.Failed(Reason.NETWORK)
        }
        record(result is Check.Ok, if (result is Check.Failed) result.reason.name else "connected", _status.value.trips, keepTime = true)
        result
    }

    /** Refreshes server stats and connected device list when connected. */
    suspend fun refreshInfo(): HomelabServerInfo? = withContext(Dispatchers.IO) {
        if (!_config.value.connected) return@withContext null
        val api = api() ?: return@withContext null
        runCatching {
            val localTrips = backup.files().keys.count { it.startsWith(BackupManager.TRIPS_DIR) }
            parseInfo(api.status(localTrips)).also { _serverInfo.value = it }
        }.getOrNull()
    }

    /** Regular push (mirrors local deletes that existed in base, leaves other phones' trips untouched). */
    suspend fun sync(): Synced = run(push = true, pull = false, mirrorDeletes = true)

    /** Pulls new/edited trips and shared metadata from other phones on the homelab. */
    suspend fun pull(): Synced = run(push = false, pull = true, mirrorDeletes = true)

    /** Two-way sync: pulls changes from other phones first, then sends this phone's changes. */
    suspend fun syncBoth(): Synced = run(push = true, pull = true, mirrorDeletes = true)

    /**
     * Explicit transfer: Device → Homelab. Uploads all new and updated local files (plus merged
     * places/tags/segments/vehicles) without deleting anything already on the homelab server.
     */
    suspend fun transferToHomelab(): Synced = run(push = true, pull = false, mirrorDeletes = false)

    /**
     * Explicit transfer: Homelab → Device. Downloads and merges trips and shared data from the
     * homelab onto this device without overwriting local trips that weren't edited on the server.
     */
    suspend fun transferFromHomelab(): Synced = run(push = false, pull = true, mirrorDeletes = false)

    private suspend fun run(push: Boolean, pull: Boolean, mirrorDeletes: Boolean): Synced = lock.withLock {
        withContext(Dispatchers.IO) {
            if (!_config.value.connected) throw HomelabDisconnectedError()
            try {
                val result = runNow(push, pull, mirrorDeletes)
                record(true, "", result.trips)
                result
            } catch (e: HomelabError) {
                record(false, reasonOf(e).name, _status.value.trips)
                throw e
            } catch (e: IOException) {
                record(false, Reason.NETWORK.name, _status.value.trips)
                throw e
            }
        }
    }

    private fun zoneKeys(m: BackupFile) = m.zones.associate { BackupManager.zoneKey(it.lat, it.lon, it.radiusM) to it.name }
    private fun roadKeys(m: BackupFile) = m.roadSegments.associate { BackupManager.roadKey(it.aLat, it.aLon, it.bLat, it.bLon) to it.name }

    private suspend fun runNow(push: Boolean, pull: Boolean, mirrorDeletes: Boolean): Synced {
        val api = api() ?: throw HomelabError(401, "No token")
        val tripsDir = BackupManager.TRIPS_DIR
        val metaPath = BackupManager.META_FILE

        var local = backup.files()
        var localSha = local.mapValues { GithubBackup.blobSha(it.value) }
        val localTripCount = local.keys.count { it.startsWith(tripsDir) }
        val myDriver = _config.value.driverName.trim().takeIf { it.isNotEmpty() }
        val myDevice = _config.value.deviceName.trim().takeIf { it.isNotEmpty() }

        // If a trip recorded before homelab setup has no driver/phone yet, stamp it for outgoing sync
        // without touching trips that already came from another phone.
        fun stampOutgoing(path: String, bytes: ByteArray): ByteArray {
            if (!path.startsWith(tripsDir) || (myDriver == null && myDevice == null)) return bytes
            val decoded = runCatching { backup.decodeTrip(bytes) }.getOrNull() ?: return bytes
            if (!decoded.driverName.isNullOrBlank() || !decoded.driverDevice.isNullOrBlank()) return bytes
            return backup.encodeTrip(decoded.copy(driverName = myDriver, driverDevice = myDevice))
        }

        val manifestJson = api.manifest(localTripCount)
        _serverInfo.value = parseInfo(manifestJson)
        val remoteFiles = manifestJson["files"]?.jsonObject ?: JsonObject(emptyMap())
        val remote = remoteFiles.mapValues { (_, v) -> v.jsonObject["sha"]?.jsonPrimitive?.content.orEmpty() }
        val base = readBase()

        var remoteMeta: BackupFile? = null
        fun getRemoteMeta(): BackupFile? {
            if (metaPath !in remote) return null
            if (remoteMeta == null) remoteMeta = runCatching { backup.decodeMeta(api.download(metaPath)) }.getOrNull()
            return remoteMeta
        }

        var pulled = 0
        var pending = _pending.value
        if (pull) {
            var changedHere = false
            for ((path, rsha) in remote) {
                if (!path.startsWith(tripsDir)) continue
                val lsha = localSha[path]
                val bsha = base.files[path]
                val bring = when {
                    lsha == rsha -> false
                    lsha == null -> bsha == null || !mirrorDeletes
                    else -> lsha == bsha
                }
                if (bring) {
                    val t = runCatching { backup.decodeTrip(api.download(path)) }.getOrNull() ?: continue
                    if (backup.applyTrip(t)) {
                        pulled++
                        changedHere = true
                    }
                }
            }

            val rm = if (remote[metaPath] != null && remote[metaPath] != localSha[metaPath]) getRemoteMeta() else null
            val localMeta = local[metaPath]?.let { backup.decodeMeta(it) }
            var goneZones = emptyMap<String, String>()
            var goneRoads = emptyMap<String, String>()
            if (rm != null && localMeta != null) {
                val lz = zoneKeys(localMeta)
                val lr = roadKeys(localMeta)
                val rz = zoneKeys(rm)
                val rr = roadKeys(rm)
                val newZones = rm.zones.filter { BackupManager.zoneKey(it.lat, it.lon, it.radiusM).let { k -> k !in lz && (!mirrorDeletes || k !in base.zones) } }
                val newRoads = rm.roadSegments.filter { BackupManager.roadKey(it.aLat, it.aLon, it.bLat, it.bLon).let { k -> k !in lr && (!mirrorDeletes || k !in base.roads) } }
                val newTags = rm.tags - localMeta.tags.toSet()
                if (newZones.isNotEmpty() || newRoads.isNotEmpty() || newTags.isNotEmpty()) {
                    backup.addMeta(newZones, newRoads, newTags)
                    changedHere = true
                }
                if (mirrorDeletes) {
                    goneZones = lz.filterKeys { it in base.zones && it !in rz }
                    goneRoads = lr.filterKeys { it in base.roads && it !in rr }
                }
            }
            if (mirrorDeletes) {
                val goneTrips = base.files.keys.filter { it.startsWith(tripsDir) && it in localSha && it !in remote }
                val names = goneTrips.associate { path ->
                    val uuid = path.removePrefix(tripsDir).removeSuffix(".json.gz")
                    uuid to (backup.tripTitle(uuid) ?: "")
                }
                pending = PendingDeletes(names, goneZones, goneRoads)
            }
            if (changedHere) {
                local = backup.files()
                localSha = local.mapValues { GithubBackup.blobSha(it.value) }
            }
        }

        val trips = local.keys.count { it.startsWith(tripsDir) }
        var added = 0
        var changed = 0
        var removed = 0
        var conflicts = 0
        val finalRemote = HashMap(remote)
        var uploadedMeta: BackupFile? = null

        val effectiveSha = HashMap(localSha)
        if (push) {
            val send = LinkedHashMap<String, ByteArray>()
            for ((path, rawBytes) in local) {
                if (path == metaPath) continue
                val bytes = stampOutgoing(path, rawBytes)
                val lsha = if (bytes === rawBytes) localSha.getValue(path) else GithubBackup.blobSha(bytes).also { effectiveSha[path] = it }
                val rsha = remote[path]
                val bsha = base.files[path]
                when {
                    rsha == lsha -> {}
                    rsha == null -> if (bsha == null || !mirrorDeletes) send[path] = bytes
                    rsha == bsha -> send[path] = bytes
                    lsha == bsha -> if (!mirrorDeletes) send[path] = bytes
                    else -> {
                        send[path] = bytes
                        conflicts++
                    }
                }
            }

            local[metaPath]?.let { mine ->
                var meta = backup.decodeMeta(mine)
                val rm = if (remote[metaPath] != null && remote[metaPath] != localSha[metaPath]) getRemoteMeta() else null
                if (rm != null) {
                    val lz = zoneKeys(meta)
                    val lr = roadKeys(meta)
                    meta = meta.copy(
                        zones = meta.zones + rm.zones.filter { BackupManager.zoneKey(it.lat, it.lon, it.radiusM).let { k -> k !in lz && (!mirrorDeletes || k !in base.zones) } },
                        roadSegments = meta.roadSegments + rm.roadSegments.filter { BackupManager.roadKey(it.aLat, it.aLon, it.bLat, it.bLon).let { k -> k !in lr && (!mirrorDeletes || k !in base.roads) } },
                        tags = (meta.tags + rm.tags).distinct(),
                    )
                }
                val bytes = if (rm == null) mine else backup.encodeMeta(meta)
                if (remote[metaPath] != GithubBackup.blobSha(bytes)) {
                    val rest = LinkedHashMap(send)
                    send.clear()
                    send[metaPath] = bytes
                    send.putAll(rest)
                }
                uploadedMeta = meta
            }

            val gone = if (mirrorDeletes) remote.keys.filter { it.startsWith(tripsDir) && it !in local && base.files[it] != null } else emptyList()
            val items = send.entries.map { it.key to it.value }
            val chunks = items.chunked(batchSize).ifEmpty { if (gone.isNotEmpty()) listOf(emptyList()) else emptyList() }
            for ((index, part) in chunks.withIndex()) {
                val dels = if (index == 0) gone else emptyList()
                val reply = api.batch(part, dels, trips)
                reply["manifest"]?.jsonObject?.let { _serverInfo.value = parseInfo(it) }
                for ((path, bytes) in part) {
                    if (finalRemote[path] == null) added++ else changed++
                    finalRemote[path] = GithubBackup.blobSha(bytes)
                }
                dels.forEach {
                    finalRemote.remove(it)
                    removed++
                }
            }
        }

        val files = HashMap<String, String>()
        for (path in base.files.keys + effectiveSha.keys + finalRemote.keys) {
            val l = effectiveSha[path]
            val r = finalRemote[path]
            when {
                l != null && l == r -> files[path] = l
                l == null && r == null -> {}
                else -> base.files[path]?.let { files[path] = it }
            }
        }
        val mineMeta = local[metaPath]?.let { backup.decodeMeta(it) }
        val theirs = when {
            finalRemote[metaPath] != remote[metaPath] -> uploadedMeta
            remote[metaPath] == null -> null
            remote[metaPath] == localSha[metaPath] -> mineMeta
            else -> getRemoteMeta()
        }
        fun merge(baseKeys: Set<String>, mine: Set<String>, other: Set<String>?): Set<String> {
            if (other == null) return baseKeys
            return (baseKeys + mine + other).filter { k -> (k in mine && k in other) || (k in baseKeys && (k in mine) != (k in other)) }.toSet()
        }
        val zones = merge(base.zones, mineMeta?.let { zoneKeys(it).keys } ?: emptySet(), theirs?.let { zoneKeys(it).keys })
        val roads = merge(base.roads, mineMeta?.let { roadKeys(it).keys } ?: emptySet(), theirs?.let { roadKeys(it).keys })
        writeBase(SyncBase(files, zones, roads))

        if (pull && mirrorDeletes) {
            val before = _pending.value
            writePending(pending)
            if (pending.count > 0 && pending != before) notifier?.homelabSyncDeletes(pending.count)
        }
        return Synced(added, changed, removed, trips, pulled, pending.count, conflicts)
    }

    /** Deletes here what another phone deleted on the homelab (after confirmation). */
    suspend fun confirmDeletes() = lock.withLock {
        withContext(Dispatchers.IO) {
            val p = _pending.value
            p.trips.keys.forEach { backup.deleteTripByUuid(it) }
            backup.deleteMeta(p.zones.keys, p.roads.keys)
            val b = readBase()
            val tripsDir = BackupManager.TRIPS_DIR
            writeBase(
                b.copy(
                    files = b.files - p.trips.keys.map { tripsDir + it + ".json.gz" }.toSet(),
                    zones = b.zones - p.zones.keys,
                    roads = b.roads - p.roads.keys,
                ),
            )
            writePending(PendingDeletes())
        }
    }

    /** Keeps what another phone deleted: it will be sent back to the homelab on the next sync. */
    suspend fun keepDeleted() = lock.withLock {
        withContext(Dispatchers.IO) {
            val p = _pending.value
            val b = readBase()
            val tripsDir = BackupManager.TRIPS_DIR
            writeBase(
                b.copy(
                    files = b.files - p.trips.keys.map { tripsDir + it + ".json.gz" }.toSet(),
                    zones = b.zones - p.zones.keys,
                    roads = b.roads - p.roads.keys,
                ),
            )
            writePending(PendingDeletes())
        }
        schedule()
    }

    private fun reasonOf(e: HomelabError): Reason = when (e.code) {
        401, 403 -> Reason.BAD_TOKEN
        404 -> Reason.NOT_FOUND
        in 500..599 -> Reason.SERVER_ERROR
        else -> Reason.NETWORK
    }

    private fun record(ok: Boolean, message: String, trips: Int, keepTime: Boolean = false) {
        val at = if (keepTime) prefs.getLong(AT, 0) else System.currentTimeMillis()
        prefs.edit { putLong(AT, at).putBoolean(OK, ok).putString(MSG, message).putInt(COUNT, trips) }
        _status.value = readStatus()
    }

    private fun network(c: Config) = Constraints.Builder()
        .setRequiredNetworkType(if (c.wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
        .build()

    private fun cancelWorkers() = runCatching {
        val wm = WorkManager.getInstance(context)
        listOf(WORK, PERIODIC, PULL_PERIODIC).forEach { wm.cancelUniqueWork(it) }
    }

    fun schedulePeriodic() = runCatching {
        val c = _config.value
        val wm = WorkManager.getInstance(context)
        if (!c.connected || c.frequency == BackupFrequency.MANUAL) {
            wm.cancelUniqueWork(PERIODIC)
        } else {
            val days = when (c.frequency) { BackupFrequency.WEEKLY -> 7L; BackupFrequency.MONTHLY -> 30L; else -> 1L }
            wm.enqueueUniquePeriodicWork(
                PERIODIC,
                ExistingPeriodicWorkPolicy.UPDATE,
                PeriodicWorkRequestBuilder<HomelabSyncWorker>(days, TimeUnit.DAYS)
                    .setConstraints(network(c))
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
                    .build(),
            )
        }
        if (!c.connected || c.pull == PullFrequency.OFF) {
            wm.cancelUniqueWork(PULL_PERIODIC)
        } else {
            val days = when (c.pull) { PullFrequency.WEEKLY -> 7L; PullFrequency.MONTHLY -> 30L; else -> 1L }
            wm.enqueueUniquePeriodicWork(
                PULL_PERIODIC,
                ExistingPeriodicWorkPolicy.UPDATE,
                PeriodicWorkRequestBuilder<HomelabSyncWorker>(days, TimeUnit.DAYS)
                    .setConstraints(network(c))
                    .setInputData(workDataOf(MODE_INPUT to MODE_PULL))
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
                    .build(),
            )
        }
    }

    fun onChange() {
        val c = _config.value
        if (c.connected && c.frequency == BackupFrequency.AFTER_TRIP) schedule()
    }

    fun schedule(delayMinutes: Long = 1) = runCatching {
        val c = _config.value
        if (!c.connected) return@runCatching
        val request = OneTimeWorkRequestBuilder<HomelabSyncWorker>()
            .setConstraints(network(c))
            .setInitialDelay(delayMinutes, TimeUnit.MINUTES)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 5, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(WORK, ExistingWorkPolicy.REPLACE, request)
    }

    fun watch(
        scope: CoroutineScope,
        trips: Flow<List<TripWithTags>>,
        roadSegments: Flow<List<Any>> = kotlinx.coroutines.flow.emptyFlow(),
        others: List<Flow<Any?>> = emptyList(),
    ) {
        scope.launch { roadSegments.distinctUntilChanged().drop(1).collect { onChange() } }
        for (flow in others) scope.launch { flow.distinctUntilChanged().drop(1).collect { onChange() } }
        scope.launch {
            trips.map { list ->
                list.map {
                    val t = it.trip
                    listOf(t.uuid, t.startTime, t.endTime, t.distanceM, t.note, t.startPlace, t.endPlace, t.vehicleId, t.passenger, t.driverName, t.driverDevice, it.tags.map { g -> g.name })
                }
            }.distinctUntilChanged().drop(1).collect { onChange() }
        }
    }

    /**
     * Optionally sends a lightweight live telemetry ping to `/api/live` every [LIVE_INTERVAL_MS]
     * while driving (in memory only on the server). Failures are ignored so recording is never
     * affected; the full finalized trip still uploads after the drive ends.
     */
    fun watchLive(
        scope: CoroutineScope,
        liveFlow: Flow<com.canis.hejje.recording.LiveState?>,
        obdFlow: Flow<com.canis.hejje.obd.ObdLive>,
        settingsFlow: Flow<SettingsData>,
    ) {
        var latestLive: com.canis.hejje.recording.LiveState? = null
        var latestObd = com.canis.hejje.obd.ObdLive()
        var latestSettings = SettingsData()
        scope.launch { liveFlow.collect { latestLive = it } }
        scope.launch { obdFlow.collect { latestObd = it } }
        scope.launch { settingsFlow.collect { latestSettings = it } }
        scope.launch(Dispatchers.IO) {
            var wasActive = false
            while (true) {
                kotlinx.coroutines.delay(LIVE_INTERVAL_MS)
                val cfg = _config.value
                val live = latestLive
                if (!cfg.connected || !cfg.liveStream) {
                    if (wasActive && cfg.connected) {
                        runCatching { api()?.sendLive(buildJsonObject { put("active", false) }) }
                    }
                    wasActive = false
                    continue
                }
                if (live == null) {
                    if (wasActive) {
                        runCatching { api()?.sendLive(buildJsonObject { put("active", false) }) }
                        wasActive = false
                    }
                    continue
                }
                wasActive = true
                val vehicle = latestSettings.vehicle(live.vehicleId)
                val obd = latestObd
                val payload = buildJsonObject {
                    put("active", true)
                    put("deviceId", cfg.deviceId)
                    put("deviceName", cfg.deviceName)
                    put("driverName", cfg.driverName)
                    put("vehicleId", live.vehicleId)
                    put("vehicleName", vehicle.name)
                    put("vehicleKind", vehicle.kind.name)
                    put("passenger", live.passenger)
                    put("startedAt", live.startedAt)
                    put("distanceM", live.distanceM)
                    put("speedMs", live.speed.takeIf { it.isFinite() } ?: 0f)
                    live.last?.let { p ->
                        if (p.lat.isFinite() && p.lon.isFinite()) {
                            put("lat", p.lat)
                            put("lon", p.lon)
                        }
                    }
                    if (obd.status != com.canis.hejje.obd.ObdStatus.OFF) {
                        put(
                            "obd",
                            buildJsonObject {
                                put("status", obd.status.name)
                                put("fuelUnit", obd.fuelUnit)
                                put("tripIdleMs", obd.tripIdleMs)
                                put("mil", obd.mil)
                                obd.sample?.let { s ->
                                    if (s.rpm.isFinite()) put("rpm", s.rpm)
                                    if (s.coolant.isFinite()) put("coolant", s.coolant)
                                    if (s.volts.isFinite()) put("volts", s.volts)
                                }
                                if (obd.perHour.isFinite()) put("fuelRate", obd.perHour)
                                if (obd.economy.isFinite()) put("economyKmPerUnit", obd.economy)
                                if (obd.tripFuel.isFinite()) put("tripFuel", obd.tripFuel)
                                if (obd.tripEconomy.isFinite()) put("tripEconomyKmPerUnit", obd.tripEconomy)
                            },
                        )
                    }
                }
                runCatching { api()?.sendLive(payload) }
            }
        }
    }

    companion object {
        const val WORK = "homelab-sync"
        const val PERIODIC = "homelab-sync-periodic"
        const val PULL_PERIODIC = "homelab-pull-periodic"
        const val MODE_INPUT = "mode"
        const val MODE_PULL = "pull"
        const val BATCH_SIZE = 20
        const val LIVE_INTERVAL_MS = 5_000L
        const val VAULT_ALIAS = "hejje-homelab"

        private const val MODE_KEY = "storageMode"
        private const val URL = "url"
        private const val TOKEN = "token"
        private const val DEVICE_NAME = "deviceName"
        private const val DRIVER_NAME = "driverName"
        private const val DEVICE_ID = "deviceId"
        private const val WIFI = "wifi"
        private const val LIVE_STREAM = "liveStream"
        private const val AT = "at"
        private const val OK = "ok"
        private const val MSG = "msg"
        private const val COUNT = "count"
        private const val FREQ = "freq"
        private const val PULL = "pull"
        private const val PENDING = "pending"
    }
}

class HomelabSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val homelab = (applicationContext as HejjeApp).container.homelab
        if (!homelab.config.value.connected) return Result.success()
        val notifier = (applicationContext as HejjeApp).container.notifier
        return try {
            if (inputData.getString(HomelabSync.MODE_INPUT) == HomelabSync.MODE_PULL) homelab.pull() else homelab.sync()
            notifier.cancel(com.canis.hejje.notify.Notifier.ID_HOMELAB_BACKUP)
            Result.success()
        } catch (_: HomelabDisconnectedError) {
            Result.success()
        } catch (e: HomelabError) {
            if (e.code == 401 || e.code == 403) {
                notifier.homelabFailed(HomelabSync.Reason.BAD_TOKEN)
                Result.failure()
            } else {
                Result.retry()
            }
        } catch (_: IOException) {
            Result.retry()
        }
    }
}
