package com.canis.hejje.work

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.canis.hejje.HejjeApp
import com.canis.hejje.domain.VehicleKind
import com.canis.hejje.domain.roads.RoadNet
import com.canis.hejje.domain.roads.RoadSnap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Puts trips on the roads (new ones after each drive, older ones once), or takes them off again
 * when "Follow roads" is turned off. Once every older trip is done, a GitHub backup is started so
 * the backed-up trips match.
 */
class RoadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val c = (applicationContext as HejjeApp).container
        val trips = c.trips
        val on = c.settings.current.followRoads
        var changed = 0
        val startedAt = System.currentTimeMillis()
        try {
            if (!on) {
                for (id in trips.onRoads()) {
                    val segs = trips.segments(id)
                    if (trips.replaceSegments(id, segs.map(RoadSnap::gps))) changed++
                }
            } else {
                for (id in trips.needingRoads()) {
                    if (isStopped) return Result.retry()
                    if (!c.settings.current.followRoads) return Result.success()
                    val trip = trips.trip(id) ?: continue
                    val bicycle = trips.vehicleOf(trip.vehicleId).kind == VehicleKind.BICYCLE
                    val segs = trips.segments(id)
                    val out = segs.map { s ->
                        if (!RoadSnap.needs(s)) return@map s
                        val keys = RoadSnap.tiles(s)
                        // An extremely long drive (over ~1,000 km of new ground) is left as recorded.
                        if (keys.size > MAX_TILES) return@map RoadSnap.apply(s, RoadNet(0.0, 0.0, emptyList(), emptyList()))
                        val tiles = c.roadTiles.get(keys)
                        withContext(Dispatchers.Default) {
                            val r = RoadSnap.gps(s).data.route
                            val net = RoadNet.build(tiles, r.lat.average(), r.lon.average(), bicycle)
                            RoadSnap.apply(s, net)
                        }
                    }
                    if (trips.replaceSegments(id, out)) {
                        changed++
                        // A trip from before roads were followed changed: Insights says so once.
                        if (trip.endTime < startedAt - DAY_MS && c.settings.current.roadsNote == 0) c.settings.update { it.copy(roadsNote = 1) }
                    }
                }
            }
        } catch (e: IOException) {
            return Result.retry()
        }
        if (changed > 0) {
            // Back up the trips as they are now (they changed), whatever the backup timing.
            runCatching { c.github.schedule() }
            com.canis.hejje.widget.HejjeWidget.refresh(applicationContext)
        }
        return Result.success()
    }

    companion object {
        private const val WORK = "roads"
        private const val DAY_MS = 24L * 3600 * 1000
        /** Tiles one segment may need (about 1,000 km of road with its edges). */
        private const val MAX_TILES = 1200

        private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

        /** Never throws: matching to the roads must not disturb saving or editing a trip. */
        fun enqueue(context: Context, delaySec: Long = 10) {
            runCatching {
                WorkManager.getInstance(context).enqueueUniqueWork(
                    WORK, ExistingWorkPolicy.REPLACE,
                    OneTimeWorkRequestBuilder<RoadWorker>().setConstraints(online)
                        .setInitialDelay(delaySec, TimeUnit.SECONDS)
                        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.MINUTES).build(),
                )
            }
        }
    }
}
