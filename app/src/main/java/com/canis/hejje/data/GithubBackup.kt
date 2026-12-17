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
class KeystoreVault : TokenVault {
    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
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

/** How often the trips are backed up to GitHub. Ordinals are stored: only add at the end. */
enum class BackupFrequency { AFTER_TRIP, DAILY, WEEKLY, MANUAL }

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
) {
    data class Config(
        val repo: String = "",
        val wifiOnly: Boolean = true,
        val hasToken: Boolean = false,
        val frequency: BackupFrequency = BackupFrequency.AFTER_TRIP,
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

    private fun readConfig() = Config(
        prefs.getString(REPO, "").orEmpty(), prefs.getBoolean(WIFI, true), prefs.contains(TOKEN),
        BackupFrequency.entries.getOrElse(prefs.getInt(FREQ, 0)) { BackupFrequency.AFTER_TRIP },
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

    /** Turns the GitHub backup off and forgets the token. */
    fun turnOff() {
        prefs.edit { remove(TOKEN).remove(REPO).remove(AT).remove(OK).remove(MSG).remove(COUNT) }
        _config.value = readConfig()
        _status.value = readStatus()
        runCatching {
            WorkManager.getInstance(context).cancelUniqueWork(WORK)
            WorkManager.getInstance(context).cancelUniqueWork(PERIODIC)
            WorkManager.getInstance(context).cancelUniqueWork(NEXT)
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
     * The outcome of one backup: files added, changed and removed (0, 0, 0: already up to date).
     * [left]: files still to send (a big first backup goes in parts, to stay within GitHub's limits).
     */
    data class Synced(val added: Int, val changed: Int, val removed: Int, val trips: Int, val left: Int = 0)

    /** Sends what changed since the last backup, in commits of up to [CHUNK] files. */
    suspend fun sync(): Synced = lock.withLock {
        withContext(Dispatchers.IO) {
            try {
                val result = syncNow()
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

    private suspend fun syncNow(): Synced {
        val repo = _config.value.repo
        val api = api() ?: throw GithubError(401, "No token")
        // Checked each time: a repository made public later gets nothing more.
        val branch = branchOf(api, repo, needPrivate = true)
        var head = headOf(api, repo, branch)
        var tree = api.call("GET", "/repos/$repo/git/commits/$head")!!.jsonObject["tree"]!!.jsonObject["sha"]!!.jsonPrimitive.content
        val remote = treeOf(api, repo, tree)
        val local = backup.files().mapKeys { DIR + it.key }
        val trips = local.keys.count { it.startsWith(DIR + BackupManager.TRIPS_DIR) }
        val toSend = local.filter { (path, bytes) -> remote[path] != blobSha(bytes) }.keys.toList()
        // Trips deleted on the phone leave the backup too (their history stays in the repository).
        val gone = remote.keys.filter { it.startsWith(DIR + BackupManager.TRIPS_DIR) && it !in local }
        if (toSend.isEmpty() && gone.isEmpty()) return Synced(0, 0, 0, trips)
        val now = toSend.take(maxPerRun)
        // A big backup is paced: GitHub limits how many files may be created per minute.
        val pace = if (toSend.size > chunk) paceMs else 0L
        var added = 0
        var changed = 0
        var removed = 0
        for ((index, part) in now.chunked(chunk).ifEmpty { listOf(emptyList()) }.withIndex()) {
            val items = ArrayList<JsonObject>()
            var a = 0
            var c = 0
            for (path in part) {
                val bytes = local.getValue(path)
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
            added += a
            changed += c
            removed += r
        }
        return Synced(added, changed, removed, trips, toSend.size - now.size)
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
     * The regular backup: daily or weekly as chosen, and daily after each trip too (a safety net
     * for a backup missed while the phone was offline). None when backing up by hand.
     */
    fun schedulePeriodic() = runCatching {
        val c = _config.value
        val wm = WorkManager.getInstance(context)
        if (!c.on || c.frequency == BackupFrequency.MANUAL) {
            wm.cancelUniqueWork(PERIODIC)
            return@runCatching
        }
        val days = if (c.frequency == BackupFrequency.WEEKLY) 7L else 1L
        wm.enqueueUniquePeriodicWork(
            PERIODIC, ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<GithubBackupWorker>(days, TimeUnit.DAYS).setConstraints(network(c))
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES).build(),
        )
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
            val done = github.sync()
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
