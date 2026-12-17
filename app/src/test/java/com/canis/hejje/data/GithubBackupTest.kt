package com.canis.hejje.data

import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import com.canis.hejje.HejjeApp
import com.canis.hejje.domain.DriveSim
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import com.canis.hejje.domain.Vehicle
import com.canis.hejje.domain.VehicleKind
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The GitHub backup against a small in-memory GitHub: first backup, nothing changed, an edit, a delete, a restore. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class GithubBackupTest {
    private val app: HejjeApp get() = ApplicationProvider.getApplicationContext()

    /** Just enough of GitHub's REST API: a repository, its default branch, blobs, trees and commits. */
    private class FakeGithub(var private: Boolean = true) : Interceptor {
        /** Answers new files the way GitHub does when its rate limit is reached. */
        var limited = false
        val blobs = HashMap<String, ByteArray>()
        val trees = HashMap<String, Map<String, String>>()
        val commits = HashMap<String, Pair<String, String>>()   // sha → (tree, message)
        var head: String? = null
        var calls = 0
        private var n = 0
        private fun id() = "%040x".format(++n)

        override fun intercept(chain: Interceptor.Chain): Response {
            calls++
            val req = chain.request()
            val path = req.url.encodedPath.removePrefix("/repos/me/backup")
            val body = req.body?.let { b -> Buffer().also { b.writeTo(it) }.readUtf8() }?.let { Json.parseToJsonElement(it).jsonObject }
            fun ok(json: Any, code: Int = 200) = Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(code).message("")
                .body(json.toString().toResponseBody("application/json".toMediaType())).build()
            fun error(code: Int) = ok(buildJsonObject { put("message", "nope") }, code)
            return when {
                req.method == "GET" && path == "" -> ok(buildJsonObject {
                    put("private", private); put("default_branch", "main"); put("permissions", buildJsonObject { put("push", true) })
                })
                req.method == "GET" && path == "/git/ref/heads/main" -> head?.let { h -> ok(buildJsonObject { put("object", buildJsonObject { put("sha", h) }) }) } ?: error(409)
                req.method == "PUT" && path == "/contents/README.md" -> {
                    val content = Base64.decode(body!!["content"]!!.jsonPrimitive.content, Base64.DEFAULT)
                    val sha = GithubBackup.blobSha(content).also { blobs[it] = content }
                    val tree = id().also { trees[it] = mapOf("README.md" to sha) }
                    head = id().also { commits[it] = tree to "init" }
                    ok(buildJsonObject { put("commit", buildJsonObject { put("sha", head) }) }, 201)
                }
                req.method == "GET" && path.startsWith("/git/commits/") -> ok(buildJsonObject {
                    put("tree", buildJsonObject { put("sha", commits.getValue(path.removePrefix("/git/commits/")).first) })
                })
                req.method == "GET" && path.startsWith("/git/trees/") -> ok(buildJsonObject {
                    put("tree", JsonArray(trees.getValue(path.removePrefix("/git/trees/")).map { (p, s) -> buildJsonObject { put("path", p); put("type", "blob"); put("sha", s) } }))
                })
                req.method == "POST" && path == "/git/blobs" && limited -> Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(403).message("")
                    .header("x-ratelimit-remaining", "0")
                    .body(buildJsonObject { put("message", "API rate limit exceeded") }.toString().toResponseBody("application/json".toMediaType())).build()
                req.method == "POST" && path == "/git/blobs" -> {
                    val bytes = Base64.decode(body!!["content"]!!.jsonPrimitive.content, Base64.DEFAULT)
                    ok(buildJsonObject { put("sha", GithubBackup.blobSha(bytes).also { blobs[it] = bytes }) }, 201)
                }
                req.method == "GET" && path.startsWith("/git/blobs/") -> ok(buildJsonObject {
                    put("content", Base64.encodeToString(blobs.getValue(path.removePrefix("/git/blobs/")), Base64.DEFAULT)); put("encoding", "base64")
                })
                req.method == "POST" && path == "/git/trees" -> {
                    val files = trees.getValue(body!!["base_tree"]!!.jsonPrimitive.content).toMutableMap()
                    for (item in body["tree"]!!.jsonArray.map { it.jsonObject }) {
                        val p = item["path"]!!.jsonPrimitive.content
                        if (item["sha"] is JsonNull) files.remove(p) else files[p] = item["sha"]!!.jsonPrimitive.content.also { check(it in blobs) }
                    }
                    ok(buildJsonObject { put("sha", id().also { trees[it] = files }) }, 201)
                }
                req.method == "POST" && path == "/git/commits" -> {
                    check(body!!["parents"]!!.jsonArray.single().jsonPrimitive.content == head) { "commit not on top of the branch" }
                    ok(buildJsonObject { put("sha", id().also { commits[it] = body["tree"]!!.jsonPrimitive.content to body["message"]!!.jsonPrimitive.content }) }, 201)
                }
                req.method == "PATCH" && path == "/git/refs/heads/main" -> { head = body!!["sha"]!!.jsonPrimitive.content; ok(buildJsonObject { put("ref", "refs/heads/main") }) }
                else -> error(404)
            }
        }

        fun files(): Map<String, String> = trees.getValue(commits.getValue(head!!).first)

        /** Another phone's commit: files added or replaced, or removed (null). */
        fun change(changes: Map<String, ByteArray?>) {
            val files = files().toMutableMap()
            for ((p, bytes) in changes) {
                if (bytes == null) files.remove(p) else files[p] = GithubBackup.blobSha(bytes).also { blobs[it] = bytes }
            }
            val tree = id().also { trees[it] = files }
            head = id().also { commits[it] = tree to "other phone" }
        }

        fun bytes(path: String): ByteArray = blobs.getValue(files().getValue(path))
    }

    private object PlainVault : TokenVault {
        override fun seal(plain: String) = "x$plain"
        override fun open(sealed: String) = sealed.removePrefix("x")
    }

    private fun github(fake: FakeGithub, chunk: Int = GithubBackup.CHUNK, maxPerRun: Int = GithubBackup.MAX_PER_RUN) =
        GithubBackup(app, OkHttpClient.Builder().addInterceptor(fake).build(), app.container.backup, PlainVault, "https://api.github.test", chunk, maxPerRun, 0)

    private suspend fun trip(uuid: String, hoursAgo: Long, vehicleId: Long? = null, passenger: Boolean = false) {
        val sim = DriveSim(t = System.currentTimeMillis() - hoursAgo * 3_600_000).apply { heading = 30.0 }
        sim.drive(300, 15f).drive(10, 0f, accel = 1.5f)
        app.container.trips.insertTrip(uuid, listOf(sim.segment()), "", null, null, emptyList(), vehicleId, passenger)
    }

    @After fun resetSettings() = runBlocking { app.container.settings.update { it.copy(vehiclesJson = null, lastVehicleId = Vehicle.FIRST_ID) } }

    @Test fun restoreKeepsEachTripsVehicle() = runBlocking {
        val fake = FakeGithub()
        val gh = github(fake)
        gh.save("me/backup", wifiOnly = true, token = "t")
        app.container.settings.update { it.withVehicle(Vehicle(2, "Pulsar", VehicleKind.MOTORBIKE)) }
        trip("bike", 5, vehicleId = 2)
        trip("cab", 3, vehicleId = Vehicle.FIRST_ID, passenger = true)
        gh.sync()

        // A new phone: no trips, no garage. The restore brings the motorbike back first, then its trips.
        app.container.trips.all().forEach { app.container.trips.delete(it.id) }
        app.container.settings.update { it.copy(vehiclesJson = null) }
        assertEquals(2, gh.restore().added)
        val back = app.container.trips.all().associateBy { it.uuid }
        assertEquals(2L, back.getValue("bike").vehicleId)
        assertEquals(false, back.getValue("bike").passenger)
        assertEquals(true, back.getValue("cab").passenger)
        assertEquals(VehicleKind.MOTORBIKE, app.container.settings.current.vehicle(2).kind)
    }

    @Test fun aBigBackupGoesInPartsThatEachStaySaved() = runBlocking {
        val fake = FakeGithub()
        val gh = github(fake, chunk = 2, maxPerRun = 3)
        gh.save("me/backup", wifiOnly = true, token = "t")
        for (i in 1..4) trip("t$i", i.toLong() * 2)

        // Five files (four trips and the settings): three now, in two commits; the rest next time.
        val first = gh.sync()
        assertEquals(3, first.added)
        assertEquals(2, first.left)
        assertTrue(gh.status.value.message.startsWith("PARTIAL:2"))
        assertEquals(1 + 3, fake.files().size)
        assertEquals(1 + 2, fake.commits.size)
        val second = gh.sync()
        assertEquals(2, second.added)
        assertEquals(0, second.left)
        assertEquals(1 + 5, fake.files().size)
        assertEquals("", gh.status.value.message)
    }

    @Test fun githubsRateLimitIsNotAFault() = runBlocking {
        val fake = FakeGithub().apply { limited = true }
        val gh = github(fake)
        gh.save("me/backup", wifiOnly = true, token = "t")
        trip("a", 2)
        val e = runCatching { gh.sync() }.exceptionOrNull()
        assertTrue(e is GithubError && e.rateLimited)
        assertEquals("RATE_LIMIT", gh.status.value.message)
    }

    @Test fun stopsWhenTheRepositoryBecomesPublic() = runBlocking {
        val fake = FakeGithub()
        val gh = github(fake)
        gh.save("me/backup", wifiOnly = true, token = "t")
        trip("a", 4)
        gh.sync()
        val head = fake.head
        fake.private = false
        trip("b", 2)
        assertTrue(runCatching { gh.sync() }.exceptionOrNull() is PublicRepoError)
        assertEquals(head, fake.head)
        assertEquals("PUBLIC", gh.status.value.message)
    }

    @Test fun frequencyIsKept() {
        val gh = github(FakeGithub())
        gh.save("me/backup", wifiOnly = true, token = "t")
        gh.setFrequency(BackupFrequency.WEEKLY)
        assertEquals(BackupFrequency.WEEKLY, github(FakeGithub()).config.value.frequency)
        gh.setFrequency(BackupFrequency.AFTER_TRIP)
    }

    @Test fun backsUpOnlyWhatChanged_mirrorsDeletes_andRestores() = runBlocking {
        val fake = FakeGithub()
        val gh = github(fake)
        gh.save("https://github.com/me/backup", wifiOnly = true, token = "github_pat_abc")
        assertEquals("me/backup", gh.config.value.repo)
        assertTrue(gh.test() is GithubBackup.Check.Ok)
        trip("a", 5); trip("b", 3)

        // First backup: an empty repository gets a README, then both trips and the settings file.
        val first = gh.sync()
        assertEquals(3, first.added); assertEquals(2, first.trips)
        assertTrue(fake.files().keys.containsAll(listOf("README.md", "hejje/meta.json.gz", "hejje/trips/a.json.gz", "hejje/trips/b.json.gz")))
        assertTrue(fake.commits.getValue(fake.head!!).second.startsWith("Hejje backup: 2 trips"))

        // Nothing changed: nothing is sent, no commit.
        val head = fake.head
        val again = gh.sync()
        assertEquals(0, again.added + again.changed + again.removed)
        assertEquals(head, fake.head)

        // A note changes one trip's file only; a deleted trip leaves the backup.
        val trips = app.container.trips.all()
        app.container.trips.setNote(trips.first { it.uuid == "a" }.id, "to the hills")
        app.container.trips.delete(trips.first { it.uuid == "b" }.id)
        val third = gh.sync()
        assertEquals(1, third.changed); assertEquals(1, third.removed); assertEquals(0, third.added)
        assertTrue("hejje/trips/b.json.gz" !in fake.files())
        assertTrue(gh.status.value.ok)

        // Restore on a phone without the trip brings it back with its note.
        app.container.trips.delete(app.container.trips.all().single().id)
        val restored = gh.restore()
        assertEquals(1, restored.added)
        assertEquals("to the hills", app.container.trips.all().single().note)
    }

    @Test fun refusesAPublicRepository() = runBlocking {
        val gh = github(FakeGithub(private = false))
        gh.save("me/backup", wifiOnly = false, token = "t")
        assertEquals(GithubBackup.Check.Failed(GithubBackup.Reason.PUBLIC), gh.test())
    }

    // ---- Two-way sync: another phone shares the repository (its commits are made on the fake) ----

    private val backup get() = app.container.backup
    private fun path(uuid: String) = "hejje/trips/$uuid.json.gz"
    private suspend fun local(uuid: String) = app.container.trips.byUuid(uuid)

    /** A trip file as another phone would write it: made here, then taken away again. */
    private suspend fun tripFromElsewhere(uuid: String, hoursAgo: Long): ByteArray {
        trip(uuid, hoursAgo)
        val bytes = backup.files().getValue("trips/$uuid.json.gz")
        app.container.trips.delete(local(uuid)!!.id)
        return bytes
    }

    @Test fun pull_bringsTripsFromAnotherPhone_andPushLeavesThemThere() = runBlocking {
        val fake = FakeGithub()
        val gh = github(fake)
        gh.save("me/backup", wifiOnly = true, token = "t")
        trip("a", 6)
        gh.sync()
        val x = tripFromElsewhere("x", 3)
        fake.change(mapOf(path("x") to x))

        // Sending alone never removes what another phone added.
        gh.sync()
        assertTrue(path("x") in fake.files())
        // Bringing adds it here; nothing is sent back for it.
        val pulled = gh.pull()
        assertEquals(1, pulled.pulled)
        assertTrue(local("x") != null)
        val head = fake.head
        val again = gh.syncBoth()
        assertEquals(0, again.added + again.changed + again.removed + again.pulled)
        assertEquals(head, fake.head)
    }

    @Test fun edits_comeFromTheSideThatMadeThem_andThisPhoneWinsWhenBothEdited() = runBlocking {
        val fake = FakeGithub()
        val gh = github(fake)
        gh.save("me/backup", wifiOnly = true, token = "t")
        trip("a", 6)
        gh.sync()
        fun edited(note: String) = backup.encodeTrip(backup.decodeTrip(fake.bytes(path("a"))).copy(note = note, tags = listOf("Work")))

        // Edited on the other phone only: brought here, note and tags.
        fake.change(mapOf(path("a") to edited("from the other phone")))
        assertEquals(0, gh.sync().changed)
        assertEquals(1, gh.pull().pulled)
        assertEquals("from the other phone", local("a")!!.note)
        assertEquals(listOf("Work"), app.container.trips.tagNames(local("a")!!.id))

        // Edited on both: this phone's version is kept and sent.
        fake.change(mapOf(path("a") to edited("there")))
        app.container.trips.setNote(local("a")!!.id, "here")
        val both = gh.syncBoth()
        assertEquals(1, both.conflicts)
        assertEquals("here", local("a")!!.note)
        assertEquals("here", backup.decodeTrip(fake.bytes(path("a"))).note)
    }

    @Test fun deletionsFromAnotherPhone_waitForConfirmation() = runBlocking {
        val fake = FakeGithub()
        val gh = github(fake)
        gh.save("me/backup", wifiOnly = true, token = "t")
        trip("a", 6); trip("b", 3)
        gh.sync()

        // Deleted on the other phone: kept here and asked about, and not sent back meanwhile.
        fake.change(mapOf(path("b") to null))
        val pulled = gh.pull()
        assertEquals(1, pulled.pending)
        assertTrue(local("b") != null)
        assertEquals(setOf("b"), gh.pending.value.trips.keys)
        gh.sync()
        assertTrue(path("b") !in fake.files())

        // Keep: sent to GitHub again.
        gh.keepDeleted()
        assertEquals(0, gh.pending.value.count)
        gh.sync()
        assertTrue(path("b") in fake.files())

        // Deleted there again, and this time confirmed: gone here too, nothing more to send.
        fake.change(mapOf(path("b") to null))
        gh.pull()
        gh.confirmDeletes()
        assertEquals(null, local("b"))
        assertEquals(0, gh.pending.value.count)
        val after = gh.syncBoth()
        assertEquals(0, after.added + after.changed + after.removed + after.pending)
    }

    @Test fun firstPull_onAPhoneWithTrips_onlyAdds() = runBlocking {
        val fake = FakeGithub()
        // The other phone's backup: trips a (with its own note) and x.
        val other = github(fake)
        other.save("me/backup", wifiOnly = true, token = "t")
        trip("a", 6)
        app.container.trips.setNote(local("a")!!.id, "other phone")
        val x = tripFromElsewhere("x", 3)
        other.sync()
        fake.change(mapOf(path("x") to x))

        // This phone joins with nothing in sync yet: it has a (another note) and c.
        app.getSharedPreferences("github-backup", android.content.Context.MODE_PRIVATE).edit().clear().commit()
        java.io.File(app.filesDir, "github-sync-base.json").delete()
        app.container.trips.setNote(local("a")!!.id, "this phone")
        trip("c", 1)
        val gh = github(fake)
        gh.save("me/backup", wifiOnly = true, token = "t")
        val first = gh.pull()
        assertEquals(1, first.pulled)
        assertEquals(0, first.pending)
        assertTrue(local("x") != null && local("c") != null)
        assertEquals("this phone", local("a")!!.note)
    }

    @Test fun places_comeFromAnotherPhone_andTheirDeletionIsConfirmed() = runBlocking {
        val fake = FakeGithub()
        val gh = github(fake)
        gh.save("me/backup", wifiOnly = true, token = "t")
        app.container.db.zones().upsert(com.canis.hejje.data.db.ZoneEntity(0, "Home", 12.97, 77.59, 200.0))
        trip("a", 6)
        gh.sync()
        val meta = backup.decodeMeta(fake.bytes("hejje/meta.json.gz"))
        val gym = com.canis.hejje.domain.BackupZone("Gym", 12.95, 77.6, 150.0)
        fake.change(mapOf("hejje/meta.json.gz" to backup.encodeMeta(meta.copy(zones = meta.zones + gym))))

        gh.pull()
        assertEquals(setOf("Home", "Gym"), app.container.db.zones().all().map { it.name }.toSet())
        // Sending keeps it on GitHub too.
        gh.sync()
        assertEquals(2, backup.decodeMeta(fake.bytes("hejje/meta.json.gz")).zones.size)

        // The other phone deletes the gym: asked here first.
        val now = backup.decodeMeta(fake.bytes("hejje/meta.json.gz"))
        fake.change(mapOf("hejje/meta.json.gz" to backup.encodeMeta(now.copy(zones = now.zones.filter { it.name != "Gym" }))))
        assertEquals(1, gh.pull().pending)
        assertEquals(2, app.container.db.zones().all().size)
        gh.confirmDeletes()
        assertEquals(listOf("Home"), app.container.db.zones().all().map { it.name })
    }

    @Test fun pullAndMonthlyChoicesAreKept() {
        val gh = github(FakeGithub())
        gh.save("me/backup", wifiOnly = true, token = "t")
        gh.setFrequency(BackupFrequency.MONTHLY)
        gh.setPull(PullFrequency.WEEKLY)
        val again = github(FakeGithub()).config.value
        assertEquals(BackupFrequency.MONTHLY, again.frequency)
        assertEquals(PullFrequency.WEEKLY, again.pull)
    }
}
