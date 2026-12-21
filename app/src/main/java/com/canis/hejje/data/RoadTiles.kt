package com.canis.hejje.data

import com.canis.hejje.domain.roads.TileKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.IOException

/**
 * Road map tiles (OpenFreeMap vector tiles, z14) for matching drives to the roads, kept on the
 * phone so a road driven again costs nothing. Only tile numbers are requested: no position or
 * route leaves the phone.
 */
class RoadTiles(private val http: OkHttpClient, private val dir: File, private val maxBytes: Long = 300L * 1024 * 1024) {
    @Volatile private var template: String? = null
    @Volatile private var templateAt = 0L

    private fun file(k: TileKey) = File(dir, "${k.x}-${k.y}.pbf")

    /** The tile from the phone, if it was downloaded before (empty: a tile with nothing in it). */
    fun cached(k: TileKey): ByteArray? = file(k).takeIf { it.exists() }?.readBytes()

    /**
     * Every tile asked for, downloading the missing ones.
     * @throws IOException when one cannot be downloaded now (offline, server trouble).
     */
    suspend fun get(keys: Collection<TileKey>): Map<TileKey, ByteArray> = withContext(Dispatchers.IO) {
        val out = LinkedHashMap<TileKey, ByteArray>()
        var downloaded = false
        for (k in keys) {
            val have = cached(k)
            if (have != null) { out[k] = have; continue }
            val bytes = download(k)
            dir.mkdirs()
            val tmp = File(dir, "${k.x}-${k.y}.tmp")
            tmp.writeBytes(bytes)
            tmp.renameTo(file(k))
            out[k] = bytes
            downloaded = true
        }
        if (downloaded) trim()
        out
    }

    private fun download(k: TileKey): ByteArray {
        val url = tileUrl().replace("{z}", TileKey.Z.toString()).replace("{x}", k.x.toString()).replace("{y}", k.y.toString())
        http.newCall(Request.Builder().url(url).build()).execute().use { r ->
            if (r.code == 204 || r.code == 404) return ByteArray(0) // nothing mapped there (sea)
            if (!r.isSuccessful) throw IOException("Tile ${k.x},${k.y}: HTTP ${r.code}")
            return r.body?.bytes() ?: ByteArray(0)
        }
    }

    /** The tile address from OpenFreeMap's tile description (its version changes now and then). */
    private fun tileUrl(): String {
        val now = System.currentTimeMillis()
        template?.takeIf { now - templateAt < DAY_MS }?.let { return it }
        http.newCall(Request.Builder().url(com.canis.hejje.ui.map.MapStyle.TILES).build()).execute().use { r ->
            if (!r.isSuccessful) throw IOException("Tile list: HTTP ${r.code}")
            val url = JSONObject(r.body?.string() ?: "").getJSONArray("tiles").getString(0)
            template = url
            templateAt = now
            return url
        }
    }

    /** Keeps the tiles under [maxBytes], dropping the ones used longest ago. */
    private fun trim() {
        val files = dir.listFiles()?.filter { it.name.endsWith(".pbf") } ?: return
        var total = files.sumOf { it.length() }
        if (total <= maxBytes) return
        for (f in files.sortedBy { it.lastModified() }) {
            if (total <= maxBytes * 0.8) break
            total -= f.length()
            f.delete()
        }
    }

    /** Space the tiles take, bytes. */
    fun size(): Long = dir.listFiles()?.sumOf { it.length() } ?: 0L

    companion object {
        private const val DAY_MS = 24L * 3600 * 1000
    }
}
