package com.canis.hejje.work

import android.content.Context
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
import com.canis.hejje.HejjeApp
import com.canis.hejje.data.SettingsData
import java.util.concurrent.TimeUnit

private val Context.container get() = (applicationContext as HejjeApp).container
private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

/** Looks up missing place names once the phone is online. */
class PlaceWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        runCatching { applicationContext.container.places.fillMissing() }
        runCatching { applicationContext.container.places.fillVia() }
        return Result.success()
    }

    companion object {
        /** Never throws: a failed lookup request must not disturb saving or editing a trip. */
        fun enqueue(context: Context) {
            runCatching {
                WorkManager.getInstance(context).enqueueUniqueWork(
                    "places", ExistingWorkPolicy.REPLACE,
                    OneTimeWorkRequestBuilder<PlaceWorker>().setConstraints(online).setInitialDelay(5, TimeUnit.SECONDS).build(),
                )
            }
        }
    }
}

/** Posts the "trip finished" notification at the time chosen in Settings. */
class SummaryWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val c = applicationContext.container
        val delayed = inputData.getBoolean(KEY_DELAYED, false)
        // Another drive is under way: wait for it to end. If it joins this trip, the summary is
        // scheduled afresh for the longer trip (same trip, same job); otherwise this one follows.
        if (delayed && c.controller.isRecording) return Result.retry()
        val trip = c.trips.trip(inputData.getLong(KEY_TRIP, -1)) ?: return Result.success()
        // Still asking which vehicle it was: that question already shows the trip.
        if (trip.vehicleId == com.canis.hejje.domain.Vehicle.UNSET_ID && !trip.passenger) return Result.success()
        c.notifier.summary(trip)
        return Result.success()
    }

    companion object {
        private const val KEY_TRIP = "trip"
        private const val KEY_DELAYED = "delayed"
        private const val TAG = "summary"

        fun schedule(context: Context, tripId: Long, s: SettingsData) {
            runCatching { scheduleOrThrow(context, tripId, s) }
        }

        private fun scheduleOrThrow(context: Context, tripId: Long, s: SettingsData) {
            val wm = WorkManager.getInstance(context)
            val delayMin = when (s.summaryTiming) {
                0 -> 0L
                1 -> 5L
                2 -> s.mergeGapMin.toLong() + 1
                else -> {
                    wm.cancelAllWorkByTag(TAG)
                    return
                }
            }
            // One job per trip: a later, separate trip must not replace an earlier trip's summary.
            wm.enqueueUniqueWork(
                "$TAG-$tripId", ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<SummaryWorker>()
                    .addTag(TAG)
                    .setInputData(workDataOf(KEY_TRIP to tripId, KEY_DELAYED to (delayMin > 0)))
                    .setInitialDelay(delayMin, TimeUnit.MINUTES)
                    .setBackoffCriteria(BackoffPolicy.LINEAR, 5, TimeUnit.MINUTES)
                    .build(),
            )
        }
    }
}

/** The regular backup into the folder chosen in Settings (daily or weekly). */
class BackupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        runCatching { applicationContext.container.backup.autoBackup() }
        return Result.success()
    }
}

/**
 * Every 15 minutes: a vehicle's device connected without Android telling us (the app was asleep or
 * killed) starts its drive, and the motion detection is set up again (Play services can drop it).
 */
class CheckWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val c = applicationContext.container
        runCatching { com.canis.hejje.recording.MotionDetection.sync(applicationContext, c.settings.current) }
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { c.controller.catchUp() }
        // The Bluetooth check calls back within a few seconds.
        kotlinx.coroutines.delay(5_000)
        return Result.success()
    }
}

object Work {
    fun schedule(context: Context, backupEvery: Int = com.canis.hejje.data.BackupEvery.WEEKLY) {
        val wm = WorkManager.getInstance(context)
        wm.enqueueUniquePeriodicWork(
            CHECK, ExistingPeriodicWorkPolicy.KEEP, PeriodicWorkRequestBuilder<CheckWorker>(15, TimeUnit.MINUTES).build(),
        )
        // Updates come from the Play Store: stop the check that earlier (GitHub) versions scheduled.
        wm.cancelUniqueWork("update-check")
        scheduleBackup(context, backupEvery, ExistingPeriodicWorkPolicy.KEEP)
        // Also covers a widget placed before this was added (an update does not re-add it).
        com.canis.hejje.widget.WidgetRefresh.schedule(context)
    }

    /** The folder backup every day, week or month, or none (backing up by hand). [policy] UPDATE: the choice changed. */
    fun scheduleBackup(context: Context, every: Int, policy: ExistingPeriodicWorkPolicy = ExistingPeriodicWorkPolicy.UPDATE) = runCatching {
        val wm = WorkManager.getInstance(context)
        if (every == com.canis.hejje.data.BackupEvery.MANUAL) {
            wm.cancelUniqueWork(BACKUP)
            return@runCatching
        }
        val days = when (every) {
            com.canis.hejje.data.BackupEvery.DAILY -> 1L
            com.canis.hejje.data.BackupEvery.MONTHLY -> 30L
            else -> 7L
        }
        wm.enqueueUniquePeriodicWork(
            BACKUP, policy,
            PeriodicWorkRequestBuilder<BackupWorker>(days, TimeUnit.DAYS).setInitialDelay(1, TimeUnit.HOURS).build(),
        )
    }

    private const val BACKUP = "auto-backup"
    private const val CHECK = "check"
}
