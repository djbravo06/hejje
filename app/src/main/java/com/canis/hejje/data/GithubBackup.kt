package com.canis.hejje.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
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
import com.canis.hejje.HejjeApp
import com.canis.hejje.domain.BackupFile
import com.canis.hejje.data.db.TripWithTags
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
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
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.security.KeyStore
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Keeps the GitHub token encrypted on the phone. */
interface TokenVault {
    fun seal(plain: String): String
    fun open(sealed: String): String?
}

/** Encrypts with a key that never leaves the phone's key store (it cannot be copied to another phone). */
class KeystoreVault(private val alias: String = ALIAS) : TokenVault {
    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(
                KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build(),
            )
        }.generateKey()
    }

    override fun seal(plain: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        return Base64.encodeToString(c.iv + c.doFinal(plain.toByteArray()), Base64.NO_WRAP)
    }

    override fun open(sealed: String): String? = runCatching {
        val bytes = Base64.decode(sealed, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12)) }
        String(c.doFinal(bytes, 12, bytes.size - 12))
    }.getOrNull()

    private companion object {
        const val ALIAS = "hejje-github"
    }
}

/**
 * A GitHub reply that is not a success; [code] is the HTTP status. [rateLimited]: GitHub asks to
 * slow down (try again later, nothing is wrong with the token or the repository).
 */
class GithubError(val code: Int, message: String, val rateLimited: Boolean = false) : IOException(message)

/** The repository became public: nothing more is sent to it. */
class PublicRepoError : IOException("Repository is public")

/** How often the trips are sent to GitHub. Ordinals are stored: only add at the end. MANUAL: off. */
enum class BackupFrequency { AFTER_TRIP, DAILY, WEEKLY, MANUAL, MONTHLY }

/** How often changes made on other phones are brought from GitHub. Ordinals are stored. */
enum class PullFrequency { OFF, DAILY, WEEKLY, MONTHLY }

/**
 * Deletions made on another phone, waiting for the person to confirm them here: trips by uuid,
 * places and saved segments by their keys, with names to show.
 */
@kotlinx.serialization.Serializable
data class PendingDeletes(
    val trips: Map<String, String> = emptyMap(),
    val zones: Map<String, String> = emptyMap(),
    val roads: Map<String, String> = emptyMap(),
) {
    val count: Int get() = trips.size + zones.size + roads.size
}

/**
 * What was in sync after the last run, to tell which side changed something: each file's blob
 * sha, and the keys of the places and saved segments.
 */
@kotlinx.serialization.Serializable
data class SyncBase(
    val files: Map<String, String> = emptyMap(),
    val zones: Set<String> = emptySet(),
    val roads: Set<String> = emptySet(),
)

/** The few GitHub REST calls the backup needs. */
class GithubApi(private val http: OkHttpClient, private val token: String, private val base: String = "https://api.github.com") {
    fun call(method: String, path: String, body: JsonElement? = null): JsonElement? {
        val request = Request.Builder().url(base + path)
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .method(method, body?.toString()?.toRequestBody(JSON))
            .build()
        http.newCall(request).execute().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) {
                val msg = runCatching { Json.parseToJsonElement(text).jsonObject["message"]?.jsonPrimitive?.contentOrNull }.getOrNull()
                // GitHub's primary and secondary rate limits: 429, or 403 with these signs.
                val limited = r.code == 429 || r.code == 403 && (
                    r.header("x-ratelimit-remaining") == "0" || r.header("retry-after") != null || msg?.contains("rate limit", ignoreCase = true) == true
                    )
                throw GithubError(r.code, msg ?: "HTTP ${r.code}", limited)
            }
            return if (text.isBlank()) null else Json.parseToJsonElement(text)
        }
    }

    private companion object {
        val JSON = "application/json".toMediaType()
    }
}

/**
 * Backs up the trips to a private GitHub repository the person owns, after each change: one file
 * per trip under hejje/trips/ and one with the settings, tags and places (hejje/meta.json.gz). Only
 * files that changed are sent, together in one commit; a trip deleted here is removed from the
 * backup too (GitHub keeps every earlier version in the repository's history).
 */
class GithubBackup(
    private val context: Context,
    http: OkHttpClient,
    private val backup: BackupManager,
    private val vault: TokenVault = KeystoreVault(),
    private val base: String = "https://api.github.com",
    private val chunk: Int = CHUNK,
    private val maxPerRun: Int = MAX_PER_RUN,
    private val paceMs: Long = PACE_MS,
    private val notifier: com.canis.hejje.notify.Notifier? = null,
) {
    data class Config(
        val repo: String = "",
        val wifiOnly: Boolean = true,
        val hasToken: Boolean = false,
        val frequency: BackupFrequency = BackupFrequency.AFTER_TRIP,
        val pull: PullFrequency = PullFrequency.OFF,
    ) {
        val on: Boolean get() = repo.isNotBlank() && hasToken
    }

    /** How the last backup (or test) went. */
    data class Status(val at: Long = 0, val ok: Boolean = true, val message: String = "", val trips: Int = 0)

    sealed interface Check {
        data class Ok(val repo: String, val private: Boolean) : Check
        data class Failed(val reason: Reason) : Check
    }

    enum class Reason { BAD_TOKEN, NOT_FOUND, NO_WRITE, PUBLIC, BAD_REPO, NETWORK, NO_VAULT, RATE_LIMIT, PARTIAL }

    private val prefs = context.getSharedPreferences("github-backup", Context.MODE_PRIVATE)
    // GitHub's answers must be fresh: the app's web cache would serve an old commit for a minute.
    private val http = http.newBuilder().cache(null).callTimeout(60, TimeUnit.SECONDS).build()
    private val lock = Mutex()

    private val _config = MutableStateFlow(readConfig())
    val config: StateFlow<Config> = _config
    private val _status = MutableStateFlow(readStatus())
    val status: StateFlow<Status> = _status
    private val _pending = MutableStateFlow(readPending())
    /** Deletions from another phone that wait to be confirmed here. */
    val pending: StateFlow<PendingDeletes> = _pending
    private val baseFile = java.io.File(context.filesDir, "github-sync-base.json")

    private fun readPending(): PendingDeletes =
        prefs.getString(PENDING, null)?.let { runCatching { Json.decodeFromString(PendingDeletes.serializer(), it) }.getOrNull() } ?: PendingDeletes()

    private fun writePending(p: PendingDeletes) {
        prefs.edit { putString(PENDING, Json.encodeToString(PendingDeletes.serializer(), p)) }
        _pending.value = p
    }

    private fun readBase(): SyncBase =
        runCatching { Json.decodeFromString(SyncBase.serializer(), baseFile.readText()) }.getOrNull() ?: SyncBase()

    private fun writeBase(b: SyncBase) {
        val tmp = java.io.File(baseFile.path + ".tmp")
        tmp.writeText(Json.encodeToString(SyncBase.serializer(), b))
        tmp.renameTo(baseFile)
    }

    private fun readConfig() = Config(
        prefs.getString(REPO, "").orEmpty(), prefs.getBoolean(WIFI, true), prefs.contains(TOKEN),
        BackupFrequency.entries.getOrElse(prefs.getInt(FREQ, 0)) { BackupFrequency.AFTER_TRIP },
        PullFrequency.entries.getOrElse(prefs.getInt(PULL, 0)) { PullFrequency.OFF },
    )
    private fun readStatus() = Status(prefs.getLong(AT, 0), prefs.getBoolean(OK, true), prefs.getString(MSG, "").orEmpty(), prefs.getInt(COUNT, 0))

    private fun token(): String? = prefs.getString(TOKEN, null)?.let(vault::open)

    /** Saves where to back up; a new [token] replaces the old one (null keeps it). */
    fun save(repo: String, wifiOnly: Boolean, token: String?): Reason? {
        val sealed = if (token.isNullOrBlank()) null else runCatching { vault.seal(token.trim()) }.getOrNull() ?: return Reason.NO_VAULT
        prefs.edit {
            putString(REPO, normalize(repo)).putBoolean(WIFI, wifiOnly)
            if (sealed != null) putString(TOKEN, sealed)
        }
        _config.value = readConfig()
        schedulePeriodic()
        return null
    }

    /** How often to back up; the regular check follows it. */
    fun setFrequency(f: BackupFrequency) {
        prefs.edit { putInt(FREQ, f.ordinal) }
        _config.value = readConfig()
        schedulePeriodic()
    }

    /** Reads the saved settings again (screen tests set them directly). */
    internal fun reload() {
        _config.value = readConfig()
        _status.value = readStatus()
        _pending.value = readPending()
    }

    /** How often to bring changes from other phones. */
    fun setPull(f: PullFrequency) {
        prefs.edit { putInt(PULL, f.ordinal) }
        _config.value = readConfig()
        schedulePeriodic()
    }

    /** Turns the GitHub backup off and forgets the token (and what was in sync). */
    fun turnOff() {
        prefs.edit { remove(TOKEN).remove(REPO).remove(AT).remove(OK).remove(MSG).remove(COUNT).remove(PENDING) }
        baseFile.delete()
        _config.value = readConfig()
        _status.value = readStatus()
        _pending.value = PendingDeletes()
        runCatching {
            val wm = WorkManager.getInstance(context)
            listOf(WORK, PERIODIC, NEXT, PULL_PERIODIC).forEach { wm.cancelUniqueWork(it) }
        }
    }

    /** "https://github.com/me/hejje-backup" or "me/hejje-backup" become "me/hejje-backup". */
    fun normalize(repo: String): String = repo.trim().removePrefix("https://").removePrefix("http://").removePrefix("github.com/").removeSuffix(".git").trim('/')

    private fun api(): GithubApi? = token()?.let { GithubApi(http, it, base) }

    /** Checks that the token reaches the repository, may write to it, and that it is private. */
    suspend fun test(): Check = withContext(Dispatchers.IO) {
        val repo = _config.value.repo
        if (!repo.matches(Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+"))) return@withContext Check.Failed(Reason.BAD_REPO)
        val api = api() ?: return@withContext Check.Failed(Reason.BAD_TOKEN)
        val result = try {
            val r = api.call("GET", "/repos/$repo")!!.jsonObject
            val private = r["private"]?.jsonPrimitive?.booleanOrNull == true
            val push = r["permissions"]?.jsonObject?.get("push")?.jsonPrimitive?.booleanOrNull == true
            when {
                !private -> Check.Failed(Reason.PUBLIC)
                !push -> Check.Failed(Reason.NO_WRITE)
                else -> Check.Ok(repo, true)
            }
        } catch (e: GithubError) {
            Check.Failed(if (e.code == 401) Reason.BAD_TOKEN else if (e.code == 404 || e.code == 403) Reason.NOT_FOUND else Reason.NETWORK)
        } catch (e: IOException) {
            Check.Failed(Reason.NETWORK)
        }
        record(result is Check.Ok, if (result is Check.Failed) result.reason.name else "connected", _status.value.trips, keepTime = true)
        result
    }

    /**
     * The outcome of one run: files added, changed and removed on GitHub (0, 0, 0: up to date).
     * [left]: files still to send (a big first backup goes in parts, to stay within GitHub's limits).
     * [pulled]: trips brought here from GitHub (new or edited on another phone). [pending]:
     * deletions from another phone waiting to be confirmed. [conflicts]: trips edited on both
     * sides, where this phone's version was kept.
     */
    data class Synced(
        val added: Int,
        val changed: Int,
        val removed: Int,
        val trips: Int,
        val left: Int = 0,
        val pulled: Int = 0,
        val pending: Int = 0,
        val conflicts: Int = 0,
    )

    /** Sends what changed here since the last run, in commits of up to [CHUNK] files. */
    suspend fun sync(): Synced = run(push = true, pull = false)

    /** Brings what changed on GitHub (other phones) since the last run. */
    suspend fun pull(): Synced = run(push = false, pull = true)

    /** Both ways: brings changes from GitHub first, then sends this phone's. */
    suspend fun syncBoth(): Synced = run(push = true, pull = true)

    private suspend fun run(push: Boolean, pull: Boolean): Synced = lock.withLock {
        withContext(Dispatchers.IO) {
            try {
                val result = runNow(push, pull)
                record(true, if (result.left > 0) "${Reason.PARTIAL.name}:${result.left}" else "", result.trips)
                result
            } catch (e: PublicRepoError) {
                record(false, Reason.PUBLIC.name, _status.value.trips)
                throw e
            } catch (e: GithubError) {
                record(false, reasonOf(e).name, _status.value.trips)
                throw e
            } catch (e: IOException) {
                record(false, Reason.NETWORK.name, _status.value.trips)
                throw e
            }
        }
    }

    private fun download(api: GithubApi, repo: String, sha: String): ByteArray {
        val b = api.call("GET", "/repos/$repo/git/blobs/$sha")!!.jsonObject
        return Base64.decode(b["content"]!!.jsonPrimitive.content.replace("\n", ""), Base64.DEFAULT)
    }

    private fun zoneKeys(m: BackupFile) = m.zones.associate { BackupManager.zoneKey(it.lat, it.lon, it.radiusM) to it.name }
    private fun roadKeys(m: BackupFile) = m.roadSegments.associate { BackupManager.roadKey(it.aLat, it.aLon, it.bLat, it.bLon) to it.name }

    private suspend fun runNow(push: Boolean, pull: Boolean): Synced {
        val repo = _config.value.repo
        val api = api() ?: throw GithubError(401, "No token")
        // Checked each time: a repository made public later gets nothing more.
        val branch = branchOf(api, repo, needPrivate = true)
        var head = headOf(api, repo, branch)
        var tree = api.call("GET", "/repos/$repo/git/commits/$head")!!.jsonObject["tree"]!!.jsonObject["sha"]!!.jsonPrimitive.content
        val remote = treeOf(api, repo, tree)
        val base = readBase()
        val tripsDir = DIR + BackupManager.TRIPS_DIR
        val metaPath = DIR + BackupManager.META_FILE
        var local = backup.files().mapKeys { DIR + it.key }
        var localSha = local.mapValues { blobSha(it.value) }
        // The other side's places and saved segments, read once when its file differs from ours.
        var remoteMeta: BackupFile? = null
        fun remoteMeta(): BackupFile? {
            val sha = remote[metaPath] ?: return null
            if (remoteMeta == null) remoteMeta = runCatching { backup.decodeMeta(download(api, repo, sha)) }.getOrNull()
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
                    lsha == null -> bsha == null // new on another phone (null base: deleted here, sent on the next push)
                    else -> lsha == bsha // edited there only; edited here too keeps this phone's version
                }
                if (bring) {
                    val t = runCatching { backup.decodeTrip(download(api, repo, rsha)) }.getOrNull() ?: continue
                    if (backup.applyTrip(t)) { pulled++; changedHere = true }
                }
            }
            val goneTrips = base.files.keys.filter { it.startsWith(tripsDir) && it in localSha && it !in remote }
            val rm = if (remote[metaPath] != null && remote[metaPath] != localSha[metaPath]) remoteMeta() else null
            val localMeta = local[metaPath]?.let { backup.decodeMeta(it) }
            var goneZones = emptyMap<String, String>()
            var goneRoads = emptyMap<String, String>()
            if (rm != null && localMeta != null) {
                val lz = zoneKeys(localMeta)
                val lr = roadKeys(localMeta)
                val rz = zoneKeys(rm)
                val rr = roadKeys(rm)
                val newZones = rm.zones.filter { BackupManager.zoneKey(it.lat, it.lon, it.radiusM).let { k -> k !in lz && k !in base.zones } }
                val newRoads = rm.roadSegments.filter { BackupManager.roadKey(it.aLat, it.aLon, it.bLat, it.bLon).let { k -> k !in lr && k !in base.roads } }
                val newTags = rm.tags - localMeta.tags.toSet()
                if (newZones.isNotEmpty() || newRoads.isNotEmpty() || newTags.isNotEmpty()) {
                    backup.addMeta(newZones, newRoads, newTags)
                    changedHere = true
                }
                goneZones = lz.filterKeys { it in base.zones && it !in rz }
                goneRoads = lr.filterKeys { it in base.roads && it !in rr }
            }
            // Deletions from another phone are never applied here without asking.
            val names = goneTrips.associate { path ->
                val uuid = path.removePrefix(tripsDir).removeSuffix(".json.gz")
                uuid to (backup.tripTitle(uuid) ?: "")
            }
            pending = PendingDeletes(names, goneZones, goneRoads)
            if (changedHere) {
                local = backup.files().mapKeys { DIR + it.key }
                localSha = local.mapValues { blobSha(it.value) }
            }
        }
        val trips = local.keys.count { it.startsWith(tripsDir) }
        var added = 0
        var changed = 0
        var removed = 0
        var left = 0
        var conflicts = 0
        val finalRemote = HashMap(remote)
        var uploadedMeta: BackupFile? = null
        if (push) {
            val send = LinkedHashMap<String, ByteArray>()
            for ((path, bytes) in local) {
                val lsha = localSha.getValue(path)
                val rsha = remote[path]
                val bsha = base.files[path]
                if (path == metaPath) continue
                when {
                    rsha == lsha -> {}
                    rsha == null -> if (bsha == null) send[path] = bytes // new here; a null remote with a base is a deletion waiting to be confirmed
                    rsha == bsha -> send[path] = bytes // changed here only
                    lsha == bsha -> {} // changed on another phone: brought by the next pull
                    else -> { send[path] = bytes; conflicts++ } // changed on both: this phone's is kept
                }
            }
            // The places and segments file: this phone's, plus what other phones added since the last
            // run, less what was deleted here.
            local[metaPath]?.let { mine ->
                var meta = backup.decodeMeta(mine)
                val rm = if (remote[metaPath] != null && remote[metaPath] != localSha[metaPath]) remoteMeta() else null
                if (rm != null) {
                    val lz = zoneKeys(meta)
                    val lr = roadKeys(meta)
                    meta = meta.copy(
                        zones = meta.zones + rm.zones.filter { BackupManager.zoneKey(it.lat, it.lon, it.radiusM).let { k -> k !in lz && k !in base.zones } },
                        roadSegments = meta.roadSegments + rm.roadSegments.filter { BackupManager.roadKey(it.aLat, it.aLon, it.bLat, it.bLon).let { k -> k !in lr && k !in base.roads } },
                        tags = (meta.tags + rm.tags).distinct(),
                    )
                }
                val bytes = if (rm == null) mine else backup.encodeMeta(meta)
                if (remote[metaPath] != blobSha(bytes)) {
                    // First, so a backup sent in parts has the places from the start.
                    val rest = LinkedHashMap(send)
                    send.clear()
                    send[metaPath] = bytes
                    send.putAll(rest)
                }
                uploadedMeta = meta
            }
            // Trips deleted here leave GitHub too (their history stays in the repository); trips that
            // only GitHub has came from another phone and stay.
            val gone = remote.keys.filter { it.startsWith(tripsDir) && it !in local && base.files[it] != null }
            val paths = send.keys.toList()
            val now = paths.take(maxPerRun)
            left = paths.size - now.size
            if (now.isNotEmpty() || gone.isNotEmpty()) {
                val pace = if (paths.size > chunk) paceMs else 0L
                for ((index, part) in now.chunked(chunk).ifEmpty { listOf(emptyList()) }.withIndex()) {
                    val items = ArrayList<JsonObject>()
                    var a = 0
                    var c = 0
                    for (path in part) {
                        val bytes = send.getValue(path)
                        val sha = blobSha(bytes)
                        api.call("POST", "/repos/$repo/git/blobs", buildJsonObject { put("content", Base64.encodeToString(bytes, Base64.NO_WRAP)); put("encoding", "base64") })
                        items += buildJsonObject { put("path", path); put("mode", "100644"); put("type", "blob"); put("sha", sha) }
                        if (remote[path] == null) a++ else c++
                        if (pace > 0) delay(pace)
                    }
                    if (index == 0) for (path in gone) items += buildJsonObject { put("path", path); put("mode", "100644"); put("type", "blob"); put("sha", JsonNull) }
                    val r = if (index == 0) gone.size else 0
                    val newTree = api.call("POST", "/repos/$repo/git/trees", buildJsonObject {
                        put("base_tree", tree)
                        put("tree", JsonArray(items))
                    })!!.jsonObject["sha"]!!.jsonPrimitive.content
                    val tripWord = { n: Int -> if (n == 1) "trip" else "trips" }
                    val message = "Hejje backup: $trips ${tripWord(trips)}" +
                        listOfNotNull(a.takeIf { it > 0 }?.let { "$it added" }, c.takeIf { it > 0 }?.let { "$it changed" }, r.takeIf { it > 0 }?.let { "$it removed" })
                            .joinToString(", ").let { if (it.isEmpty()) "" else " ($it)" }
                    val commit = api.call("POST", "/repos/$repo/git/commits", buildJsonObject {
                        put("message", message)
                        put("tree", newTree)
                        put("parents", buildJsonArray { add(JsonPrimitive(head)) })
                    })!!.jsonObject["sha"]!!.jsonPrimitive.content
                    api.call("PATCH", "/repos/$repo/git/refs/heads/$branch", buildJsonObject { put("sha", commit) })
                    // Each part is saved on GitHub at once: an interrupted backup resumes where it stopped.
                    head = commit
                    tree = newTree
                    for (path in part) finalRemote[path] = blobSha(send.getValue(path))
                    if (index == 0) gone.forEach { finalRemote.remove(it) }
                    added += a
                    changed += c
                    removed += r
                }
            }
        }
        // What is now the same on both sides is the new base; what still differs keeps its old base,
        // so the next run still knows which side changed it.
        val files = HashMap<String, String>()
        for (path in base.files.keys + localSha.keys + finalRemote.keys) {
            val l = localSha[path]
            val r = finalRemote[path]
            when {
                l != null && l == r -> files[path] = l
                l == null && r == null -> {}
                else -> base.files[path]?.let { files[path] = it }
            }
        }
        // The same for places and saved segments.
        val mineMeta = local[metaPath]?.let { backup.decodeMeta(it) }
        val theirs = when {
            finalRemote[metaPath] != remote[metaPath] -> uploadedMeta
            remote[metaPath] == null -> null
            remote[metaPath] == localSha[metaPath] -> mineMeta
            else -> remoteMeta()
        }
        fun merge(baseKeys: Set<String>, mine: Set<String>, other: Set<String>?): Set<String> {
            if (other == null) return baseKeys
            return (baseKeys + mine + other).filter { k -> (k in mine && k in other) || (k in baseKeys && (k in mine) != (k in other)) }.toSet()
        }
        val zones = merge(base.zones, mineMeta?.let { zoneKeys(it).keys } ?: emptySet(), theirs?.let { zoneKeys(it).keys })
        val roads = merge(base.roads, mineMeta?.let { roadKeys(it).keys } ?: emptySet(), theirs?.let { roadKeys(it).keys })
        writeBase(SyncBase(files, zones, roads))
        if (pull) {
            val before = _pending.value
            writePending(pending)
            if (pending.count > 0 && pending != before) notifier?.syncDeletes(pending.count)
        }
        return Synced(added, changed, removed, trips, left, pulled, pending.count, conflicts)
    }

    /** Deletes here what another phone deleted (after the person confirmed it). */
    suspend fun confirmDeletes() = lock.withLock {
        withContext(Dispatchers.IO) {
            val p = _pending.value
            p.trips.keys.forEach { backup.deleteTripByUuid(it) }
            backup.deleteMeta(p.zones.keys, p.roads.keys)
            // Gone on both sides now: out of the base too.
            val b = readBase()
            val tripsDir = DIR + BackupManager.TRIPS_DIR
            writeBase(b.copy(files = b.files - p.trips.keys.map { tripsDir + it + ".json.gz" }.toSet(), zones = b.zones - p.zones.keys, roads = b.roads - p.roads.keys))
            writePending(PendingDeletes())
        }
    }

    /** Keeps what another phone deleted: it is sent to GitHub again on the next backup. */
    suspend fun keepDeleted() = lock.withLock {
        withContext(Dispatchers.IO) {
            val p = _pending.value
            val b = readBase()
            val tripsDir = DIR + BackupManager.TRIPS_DIR
            // Out of the base, they count as new here and are sent again.
            writeBase(b.copy(files = b.files - p.trips.keys.map { tripsDir + it + ".json.gz" }.toSet(), zones = b.zones - p.zones.keys, roads = b.roads - p.roads.keys))
            writePending(PendingDeletes())
        }
        schedule()
    }

    private fun reasonOf(e: GithubError): Reason = when {
        e.rateLimited -> Reason.RATE_LIMIT
        e.code == 401 -> Reason.BAD_TOKEN
        e.code == 404 || e.code == 403 -> Reason.NOT_FOUND
        else -> Reason.NETWORK
    }

    /** Brings back the trips (and places, tags, settings) from the backup; trips already here are skipped. */
    suspend fun restore(): ImportResult = withContext(Dispatchers.IO) {
        val repo = _config.value.repo
        val api = api() ?: throw GithubError(401, "No token")
        val branch = branchOf(api, repo)
        val head = api.call("GET", "/repos/$repo/git/ref/heads/$branch")!!.jsonObject["object"]!!.jsonObject["sha"]!!.jsonPrimitive.content
        val tree = api.call("GET", "/repos/$repo/git/commits/$head")!!.jsonObject["tree"]!!.jsonObject["sha"]!!.jsonPrimitive.content
        val files = treeOf(api, repo, tree).filterKeys { it.startsWith(DIR) }.mapValues { (_, sha) ->
            val b = api.call("GET", "/repos/$repo/git/blobs/$sha")!!.jsonObject
            Base64.decode(b["content"]!!.jsonPrimitive.content.replace("\n", ""), Base64.DEFAULT)
        }.mapKeys { it.key.removePrefix(DIR) }
        backup.restoreFiles(files)
    }

    private fun branchOf(api: GithubApi, repo: String, needPrivate: Boolean = false): String {
        val r = api.call("GET", "/repos/$repo")!!.jsonObject
        if (needPrivate && r["private"]?.jsonPrimitive?.booleanOrNull != true) throw PublicRepoError()
        return r["default_branch"]?.jsonPrimitive?.contentOrNull ?: "main"
    }

    /** The newest commit of [branch]; a new, empty repository first gets a README so there is one. */
    private fun headOf(api: GithubApi, repo: String, branch: String): String = try {
        api.call("GET", "/repos/$repo/git/ref/heads/$branch")!!.jsonObject["object"]!!.jsonObject["sha"]!!.jsonPrimitive.content
    } catch (e: GithubError) {
        if (e.code != 404 && e.code != 409) throw e
        api.call("PUT", "/repos/$repo/contents/README.md", buildJsonObject {
            put("message", "Hejje backup")
            put("content", Base64.encodeToString(README.toByteArray(), Base64.NO_WRAP))
            put("branch", branch)
        })!!.jsonObject["commit"]!!.jsonObject["sha"]!!.jsonPrimitive.content
    }

    /** Every file in the tree: path to blob sha. */
    private fun treeOf(api: GithubApi, repo: String, tree: String): Map<String, String> =
        api.call("GET", "/repos/$repo/git/trees/$tree?recursive=1")!!.jsonObject["tree"]!!.jsonArray
            .map { it.jsonObject }.filter { it["type"]?.jsonPrimitive?.content == "blob" }
            .associate { it["path"]!!.jsonPrimitive.content to it["sha"]!!.jsonPrimitive.content }

    private fun record(ok: Boolean, message: String, trips: Int, keepTime: Boolean = false) {
        val at = if (keepTime) prefs.getLong(AT, 0) else System.currentTimeMillis()
        prefs.edit { putLong(AT, at).putBoolean(OK, ok).putString(MSG, message).putInt(COUNT, trips) }
        _status.value = readStatus()
    }

    private fun network(c: Config) = Constraints.Builder().setRequiredNetworkType(if (c.wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED).build()

    /**
     * The regular runs: sending daily, weekly or monthly as chosen (daily after each trip too, a
     * safety net for a backup missed while offline), and bringing changes as chosen.
     */
    fun schedulePeriodic() = runCatching {
        val c = _config.value
        val wm = WorkManager.getInstance(context)
        if (!c.on || c.frequency == BackupFrequency.MANUAL) {
            wm.cancelUniqueWork(PERIODIC)
        } else {
            val days = when (c.frequency) { BackupFrequency.WEEKLY -> 7L; BackupFrequency.MONTHLY -> 30L; else -> 1L }
            wm.enqueueUniquePeriodicWork(
                PERIODIC, ExistingPeriodicWorkPolicy.UPDATE,
                PeriodicWorkRequestBuilder<GithubBackupWorker>(days, TimeUnit.DAYS).setConstraints(network(c))
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES).build(),
            )
        }
        if (!c.on || c.pull == PullFrequency.OFF) {
            wm.cancelUniqueWork(PULL_PERIODIC)
        } else {
            val days = when (c.pull) { PullFrequency.WEEKLY -> 7L; PullFrequency.MONTHLY -> 30L; else -> 1L }
            wm.enqueueUniquePeriodicWork(
                PULL_PERIODIC, ExistingPeriodicWorkPolicy.UPDATE,
                PeriodicWorkRequestBuilder<GithubBackupWorker>(days, TimeUnit.DAYS).setConstraints(network(c))
                    .setInputData(androidx.work.workDataOf(MODE to MODE_PULL))
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES).build(),
            )
        }
    }

    /** Backs up after a change, when backing up after each trip (repeated changes make one backup). */
    fun onChange() {
        if (_config.value.frequency == BackupFrequency.AFTER_TRIP) schedule()
    }

    /**
     * The next part of a big backup, in an hour (GitHub's hourly limit). Queued after the one
     * running now, so a run may call it for the part after its own.
     */
    fun scheduleNext() = runCatching {
        val c = _config.value
        if (!c.on) return@runCatching
        val request = OneTimeWorkRequestBuilder<GithubBackupWorker>().setConstraints(network(c))
            .setInitialDelay(NEXT_PART_MIN, TimeUnit.MINUTES)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 5, TimeUnit.MINUTES).build()
        WorkManager.getInstance(context).enqueueUniqueWork(NEXT, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }

    /** Backs up a minute from now (on Wi-Fi only, if so chosen); repeated calls make one backup. */
    fun schedule(delayMinutes: Long = 1) = runCatching {
        val c = _config.value
        if (!c.on) return@runCatching
        val request = OneTimeWorkRequestBuilder<GithubBackupWorker>()
            .setConstraints(network(c))
            .setInitialDelay(delayMinutes, TimeUnit.MINUTES)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 5, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(WORK, ExistingWorkPolicy.REPLACE, request)
    }

    /**
     * Backs up whenever a trip is saved, edited (its vehicle too) or deleted, or the segments,
     * places or other backed-up settings ([others]) change, when backing up after each trip.
     */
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
                    listOf(t.uuid, t.startTime, t.endTime, t.distanceM, t.note, t.startPlace, t.endPlace, t.vehicleId, t.passenger, it.tags.map { g -> g.name })
                }
            }.distinctUntilChanged().drop(1).collect { onChange() }
        }
    }

    companion object {
        const val WORK = "github-backup"
        const val PERIODIC = "github-backup-periodic"
        const val NEXT = "github-backup-next"
        const val PULL_PERIODIC = "github-pull-periodic"
        /** The worker's input: what to do. */
        const val MODE = "mode"
        const val MODE_PULL = "pull"
        const val NEXT_PART_MIN = 60L
        /** Files per commit, files per run, and the pause between files of a big backup. */
        const val CHUNK = 40
        const val MAX_PER_RUN = 200
        const val PACE_MS = 800L
        /** Everything Hejje writes sits in this folder of the repository. */
        const val DIR = "hejje/"
        private const val REPO = "repo"
        private const val WIFI = "wifi"
        private const val TOKEN = "token"
        private const val AT = "at"
        private const val OK = "ok"
        private const val MSG = "msg"
        private const val COUNT = "count"
        private const val FREQ = "freq"
        private const val PULL = "pull"
        private const val PENDING = "pending"
        private val README = """
            # Hejje backup

            Trips backed up by the Hejje Guruthu app: one file per trip in `hejje/trips/`, and the
            settings, tags and places in `hejje/meta.json.gz`. To bring them back, use
            Settings → GitHub backup → Restore from GitHub in the app.

            These files contain where and when you drove. Keep this repository private.
        """.trimIndent() + "\n"

        /** The id GitHub gives a file with these bytes (git's blob hash), to tell which files changed. */
        fun blobSha(bytes: ByteArray): String {
            val md = MessageDigest.getInstance("SHA-1")
            md.update("blob ${bytes.size}\u0000".toByteArray())
            md.update(bytes)
            return md.digest().joinToString("") { "%02x".format(it) }
        }
    }
}

/**
 * Runs a GitHub backup; tries again later when the network or GitHub fails, and tells the person
 * when it cannot go on by itself (the token expired, the repository is gone or became public).
 */
class GithubBackupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val github = (applicationContext as HejjeApp).container.github
        if (!github.config.value.on) return Result.success()
        val notifier = (applicationContext as HejjeApp).container.notifier
        return try {
            val done = if (inputData.getString(GithubBackup.MODE) == GithubBackup.MODE_PULL) github.pull() else github.sync()
            // The rest of a big first backup, after GitHub's hourly limit has room again.
            if (done.left > 0) github.scheduleNext()
            notifier.cancel(com.canis.hejje.notify.Notifier.ID_BACKUP)
            Result.success()
        } catch (e: PublicRepoError) {
            notifier.backupFailed(GithubBackup.Reason.PUBLIC)
            Result.failure()
        } catch (e: GithubError) {
            when {
                // Not a fault: carry on in an hour.
                e.rateLimited -> { github.scheduleNext(); Result.success() }
                e.code == 401 || e.code == 403 || e.code == 404 -> {
                    notifier.backupFailed(if (e.code == 401) GithubBackup.Reason.BAD_TOKEN else GithubBackup.Reason.NOT_FOUND)
                    Result.failure()
                }
                else -> Result.retry()
            }
        } catch (e: IOException) {
            Result.retry()
        }
    }
}
