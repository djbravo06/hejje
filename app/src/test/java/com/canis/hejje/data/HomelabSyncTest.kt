package com.canis.hejje.data

import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import com.canis.hejje.HejjeApp
import com.canis.hejje.data.db.ZoneEntity
import com.canis.hejje.domain.BackupZone
import com.canis.hejje.domain.DriveSim
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Tests [HomelabSync] storage modes, multi-device sync, transfer buttons and delete confirmations. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HomelabSyncTest {
    private val app: HejjeApp get() = ApplicationProvider.getApplicationContext()
    private val backup get() = app.container.backup

    private class FakeHomelab(val expectedToken: String = "secret") : Interceptor {
        val files = LinkedHashMap<String, ByteArray>()
        val deviceNames = LinkedHashMap<String, String>()
        var calls = 0

        override fun intercept(chain: Interceptor.Chain): Response {
            calls++
            val req = chain.request()
            val path = req.url.encodedPath
            val auth = req.header("Authorization")

            fun json(code: Int, body: JsonObject) = Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message("")
                .body(body.toString().toResponseBody("application/json".toMediaType()))
                .build()

            fun manifest(): JsonObject = buildJsonObject {
                put("serverName", "Family Homelab")
                put("version", 1)
                put("trips", files.keys.count { it.startsWith("trips/") })
                put("totalBytes", files.values.sumOf { it.size.toLong() })
                put(
                    "files",
                    buildJsonObject {
                        for ((p, bytes) in files) {
                            put(
                                p,
                                buildJsonObject {
                                    put("sha", GithubBackup.blobSha(bytes))
                                    put("size", bytes.size)
                                    put("updatedAt", 1000L)
                                    put("deviceId", "dev")
                                    put("deviceName", deviceNames[p].orEmpty())
                                },
                            )
                        }
                    },
                )
                put("devices", kotlinx.serialization.json.JsonArray(emptyList()))
            }

            if (path == "/api/health") {
                return json(200, buildJsonObject { put("ok", true); put("serverName", "Family Homelab"); put("version", 1) })
            }
            if (auth != "Bearer $expectedToken") {
                return json(401, buildJsonObject { put("error", "Unauthorized") })
            }
            return when {
                req.method == "POST" && path == "/api/devices/register" -> json(200, manifest())
                req.method == "GET" && path == "/api/status" -> json(200, manifest())
                req.method == "GET" && path == "/api/manifest" -> json(200, manifest())
                req.method == "GET" && path.startsWith("/api/files/") -> {
                    val rel = path.removePrefix("/api/files/")
                    val bytes = files[rel] ?: return json(404, buildJsonObject { put("error", "Not found") })
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("")
                        .header("X-Hejje-Sha", GithubBackup.blobSha(bytes))
                        .body(bytes.toResponseBody("application/gzip".toMediaType()))
                        .build()
                }
                req.method == "POST" && path == "/api/sync/batch" -> {
                    val bodyStr = req.body?.let { b -> Buffer().also { b.writeTo(it) }.readUtf8() }.orEmpty()
                    val obj = Json.parseToJsonElement(bodyStr).jsonObject
                    val devName = req.header("X-Hejje-Device-Name").orEmpty()
                    obj["uploads"]?.jsonArray?.forEach { el ->
                        val item = el.jsonObject
                        val p = item["path"]!!.jsonPrimitive.content
                        val raw = Base64.decode(item["content"]!!.jsonPrimitive.content, Base64.DEFAULT)
                        files[p] = raw
                        deviceNames[p] = devName
                    }
                    obj["deletes"]?.jsonArray?.forEach { el ->
                        val p = el.jsonPrimitive.content
                        files.remove(p)
                        deviceNames.remove(p)
                    }
                    json(200, buildJsonObject { put("manifest", manifest()) })
                }
                else -> json(404, buildJsonObject { put("error", "Not found") })
            }
        }
    }

    private object PlainVault : TokenVault {
        override fun seal(plain: String) = "s:$plain"
        override fun open(sealed: String) = sealed.removePrefix("s:")
    }

    private fun homelab(fake: FakeHomelab) = HomelabSync(
        context = app,
        http = OkHttpClient.Builder().addInterceptor(fake).build(),
        backup = app.container.backup,
        vault = PlainVault,
        batchSize = 2,
    )

    private suspend fun trip(uuid: String, hoursAgo: Long) {
        val sim = DriveSim(t = System.currentTimeMillis() - hoursAgo * 3_600_000).apply { heading = 30.0 }
        sim.drive(300, 15f).drive(10, 0f, accel = 1.5f)
        app.container.trips.insertTrip(uuid, listOf(sim.segment()), "", null, null, emptyList())
    }

    private suspend fun tripBytes(uuid: String, hoursAgo: Long): ByteArray {
        trip(uuid, hoursAgo)
        val bytes = backup.files().getValue("trips/$uuid.json.gz")
        app.container.trips.delete(app.container.trips.byUuid(uuid)!!.id)
        return bytes
    }

    @After
    fun clean() = runBlocking {
        app.getSharedPreferences("homelab-sync", android.content.Context.MODE_PRIVATE).edit().clear().commit()
        java.io.File(app.filesDir, "homelab-sync-base.json").delete()
        app.container.trips.all().forEach { app.container.trips.delete(it.id) }
        app.container.db.zones().deleteAll()
    }

    @Test
    fun deviceOnlyMode_blocksSyncUntilConnected() = runBlocking {
        val fake = FakeHomelab()
        val hl = homelab(fake)
        assertEquals(StorageMode.DEVICE_ONLY, hl.config.value.mode)
        assertFalse(hl.config.value.connected)

        val err = runCatching { hl.transferToHomelab() }.exceptionOrNull()
        assertTrue(err is HomelabDisconnectedError)
        assertEquals(0, fake.calls)

        assertNull(hl.save("192.168.1.50:8420/", "secret", "My Phone", wifiOnly = true))
        assertEquals("http://192.168.1.50:8420", hl.config.value.serverUrl)
        assertTrue(hl.config.value.connected)
        assertTrue(hl.test() is HomelabSync.Check.Ok)

        hl.setMode(StorageMode.DEVICE_ONLY)
        assertFalse(hl.config.value.connected)
        assertTrue(runCatching { hl.syncBoth() }.exceptionOrNull() is HomelabDisconnectedError)
    }

    @Test
    fun transferBetweenDeviceAndHomelab_combinesBothPhones() = runBlocking {
        val fake = FakeHomelab()
        val hl = homelab(fake)
        hl.save("http://192.168.1.50:8420", "secret", "My Phone", wifiOnly = false)

        // Dad's phone already uploaded a trip.
        fake.files["trips/dad-1.json.gz"] = tripBytes("dad-1", 8)
        // This phone recorded two trips offline.
        trip("me-1", 5)
        trip("me-2", 2)

        // Transfer Device -> Homelab keeps Dad's trip intact and uploads both of mine + meta.
        val up = hl.transferToHomelab()
        assertEquals(3, up.added)
        assertTrue("trips/dad-1.json.gz" in fake.files)
        assertTrue("trips/me-1.json.gz" in fake.files)
        assertTrue("trips/me-2.json.gz" in fake.files)

        // Transfer Homelab -> Device brings Dad's trip down.
        val down = hl.transferFromHomelab()
        assertEquals(1, down.pulled)
        assertTrue(app.container.trips.byUuid("dad-1") != null)
        assertEquals(3, app.container.trips.all().size)
    }

    @Test
    fun twoWaySync_confirmsRemoteDeletes_andSyncsPlaces() = runBlocking {
        val fake = FakeHomelab()
        val hl = homelab(fake)
        hl.save("http://192.168.1.50:8420", "secret", "My Phone", wifiOnly = false)
        app.container.db.zones().upsert(ZoneEntity(0, "Home", 12.97, 77.59, 200.0))
        trip("a", 6)
        trip("b", 3)
        hl.syncBoth()

        // Dad's phone adds a place and deletes trip b.
        val meta = backup.decodeMeta(fake.files.getValue("meta.json.gz"))
        fake.files["meta.json.gz"] = backup.encodeMeta(meta.copy(zones = meta.zones + BackupZone("Office", 12.93, 77.62, 150.0)))
        fake.files.remove("trips/b.json.gz")

        val pulled = hl.pull()
        assertEquals(1, pulled.pending)
        assertTrue(app.container.trips.byUuid("b") != null)
        assertEquals(setOf("Home", "Office"), app.container.db.zones().all().map { it.name }.toSet())

        // Keep keeps trip b and pushes it back on the next sync.
        hl.keepDeleted()
        assertEquals(0, hl.pending.value.count)
        hl.sync()
        assertTrue("trips/b.json.gz" in fake.files)

        // Deleted again and confirmed: removed locally too.
        fake.files.remove("trips/b.json.gz")
        hl.pull()
        hl.confirmDeletes()
        assertNull(app.container.trips.byUuid("b"))
        val clean = hl.syncBoth()
        assertEquals(0, clean.added + clean.changed + clean.removed + clean.pulled + clean.pending)
    }

    @Test
    fun badToken_returnsBadToken() = runBlocking {
        val hl = homelab(FakeHomelab(expectedToken = "right"))
        hl.save("http://192.168.1.50:8420", "wrong", "My Phone", wifiOnly = false)
        assertEquals(HomelabSync.Check.Failed(HomelabSync.Reason.BAD_TOKEN), hl.test())
    }

    @Test
    fun driverAndPhoneNames_syncAcrossPhones() = runBlocking {
        val fake = FakeHomelab()
        val hl = homelab(fake)
        hl.save("http://192.168.1.50:8420", "secret", "Arjun's Pixel", wifiOnly = false, driverName = "Arjun")

        // Local trip recorded before driver name was set gets stamped on outgoing upload.
        trip("mine", 4)
        hl.transferToHomelab()
        val uploaded = backup.decodeTrip(fake.files.getValue("trips/mine.json.gz"))
        assertEquals("Arjun", uploaded.driverName)
        assertEquals("Arjun's Pixel", uploaded.driverDevice)

        // Dad's trip downloaded from homelab keeps Dad's driver & phone names intact.
        trip("dad-drive", 2)
        val dadEntity = app.container.trips.byUuid("dad-drive")!!
        app.container.trips.setDriver(dadEntity.id, "Dad", "Dad's S24")
        fake.files["trips/dad-drive.json.gz"] = backup.files().getValue("trips/dad-drive.json.gz")
        app.container.trips.delete(dadEntity.id)

        val pulled = hl.transferFromHomelab()
        assertEquals(1, pulled.pulled)
        val restoredDad = app.container.trips.byUuid("dad-drive")!!
        assertEquals("Dad", restoredDad.driverName)
        assertEquals("Dad's S24", restoredDad.driverDevice)
    }
}
