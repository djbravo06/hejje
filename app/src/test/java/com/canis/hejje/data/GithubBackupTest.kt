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
    }

    private object PlainVault : TokenVault {
        override fun seal(plain: String) = "x$plain"
        override fun open(sealed: String) = sealed.removePrefix("x")
    }

    private fun github(fake: FakeGithub) = GithubBackup(app, OkHttpClient.Builder().addInterceptor(fake).build(), app.container.backup, PlainVault, "https://api.github.test")

    private suspend fun trip(uuid: String, hoursAgo: Long) {
        val sim = DriveSim(t = System.currentTimeMillis() - hoursAgo * 3_600_000).apply { heading = 30.0 }
        sim.drive(300, 15f).drive(10, 0f, accel = 1.5f)
        app.container.trips.insertTrip(uuid, listOf(sim.segment()), "", null, null, emptyList())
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
}
