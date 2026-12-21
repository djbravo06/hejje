package com.canis.hejje

import android.app.Application
import androidx.core.content.edit
import com.canis.hejje.data.BackupManager
import com.canis.hejje.data.DriveLog
import com.canis.hejje.data.PlaceRepository
import com.canis.hejje.data.RawBuffer
import com.canis.hejje.data.SettingsStore
import com.canis.hejje.data.TripRepository
import com.canis.hejje.data.db.HejjeDb
import com.canis.hejje.food.FoodManager
import com.canis.hejje.notify.Notifier
import com.canis.hejje.recording.LocationPrompt
import com.canis.hejje.recording.RecordingController
import com.canis.hejje.recording.TripFinalizer
import com.canis.hejje.work.Work
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import okhttp3.Cache
import okhttp3.OkHttpClient
import java.io.File

/** Hand-wired dependencies; one instance for the whole app. */
class AppContainer(val app: Application) {
    companion object {
        private const val KEY_STATS_VERSION = "statsVersion"
        const val STATS_VERSION = 5
    }

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val settings = SettingsStore(app, scope)
    val db = HejjeDb.create(app)
    val trips = TripRepository(db) { settings.current.vehicles }
    val notifier = Notifier(app)

    /** Identifies the app to map-tile and place-name servers, as their usage policies ask. */
    val userAgent = "Hejje/${BuildConfig.VERSION_NAME} (Android; +https://github.com/${BuildConfig.SOURCE_REPO})"

    val http: OkHttpClient = OkHttpClient.Builder()
        .addInterceptor { chain -> chain.proceed(chain.request().newBuilder().header("User-Agent", userAgent).build()) }
        .cache(Cache(File(app.cacheDir, "http"), 5L * 1024 * 1024))
        .build()

    /** Road map tiles for putting trips on the roads. */
    val roadTiles = com.canis.hejje.data.RoadTiles(http.newBuilder().cache(null).build(), File(app.filesDir, "road-tiles"))

    val places = PlaceRepository(db.places(), http, trips, settings, java.io.File(app.filesDir, "via-names.json"))
    val backup = BackupManager(app, db, trips, settings)
    val github by lazy { com.canis.hejje.data.GithubBackup(app, http, backup, notifier = notifier) }
    val homelab by lazy { com.canis.hejje.data.HomelabSync(app, http, backup, notifier = notifier) }
    init {
        trips.currentDriver = { homelab.currentDriver() }
    }
    val replays by lazy { com.canis.hejje.replay.ReplayJobs(app, this) }
    private val buffer = RawBuffer(File(app.filesDir, "raw"), db.raw())
    val log = DriveLog(db.log(), scope)
    private val finalizer = TripFinalizer(app, db.raw(), trips, settings, log, db.zones(), db.obd())
    val controller = RecordingController(
        app, settings, buffer, db.raw(), finalizer, scope,
        locationPrompt = LocationPrompt(app, notifier, log), log = log,
    )
    /** The OBD adapter; idle unless turned on in Settings. */
    val obd = com.canis.hejje.obd.ObdManager(app, settings, db.obd(), controller, scope, log)
    val food = FoodManager(app, db, settings, trips, notifier, controller.live, scope).also { f ->
        finalizer.afterParked = { at ->
            f.onParked(at)
            f.onTripSaved()
        }
        f.watch()
    }

    /** Recalculates every trip once when the way stats are computed has changed (Fluidity in 1.2.0, route shape in 1.4.0). */
    suspend fun upgradeStats() {
        val prefs = app.getSharedPreferences("app", android.content.Context.MODE_PRIVATE)
        if (prefs.getInt(KEY_STATS_VERSION, 1) >= STATS_VERSION) return
        runCatching { trips.recomputeAll() }.onSuccess {
            prefs.edit { putInt(KEY_STATS_VERSION, STATS_VERSION) }
            com.canis.hejje.widget.HejjeWidget.refresh(app)
        }
    }

    /**
     * Says which vehicle a trip was in, or that you were a passenger; its stats are worked out
     * again. A trip that had no vehicle and is the latest one is where that vehicle is parked now.
     */
    suspend fun assignVehicle(tripId: Long, vehicleId: Long, passenger: Boolean): com.canis.hejje.data.Undo? {
        val before = trips.trip(tripId) ?: return null
        val undo = trips.setVehicle(tripId, vehicleId, passenger)
        notifier.cancelVehicleQuestion(tripId)
        if (before.vehicleId == com.canis.hejje.domain.Vehicle.UNSET_ID && !passenger && vehicleId != com.canis.hejje.domain.Vehicle.UNSET_ID &&
            trips.latest()?.id == tripId
        ) {
            settings.update { it.copy(parkedLat = before.endLat, parkedLon = before.endLon, parkedAt = before.endTime, lastVehicleId = vehicleId) }
        }
        com.canis.hejje.widget.HejjeWidget.refresh(app)
        return undo
    }

    /** Keeps "Start by motion" (activity detection, the parking-spot circle) in step with the settings. */
    fun followMotion() {
        scope.launch {
            settings.data.map { Triple(it.motionStart, it.parkedLat, it.parkedLon) }.distinctUntilChanged().collect {
                com.canis.hejje.recording.MotionDetection.sync(app, settings.current)
            }
        }
    }

    fun scheduleWork() {
        runCatching { Work.schedule(app, settings.current.backupEvery) }
        // New and edited trips are put on the roads; older ones too, once.
        trips.afterEdit = { com.canis.hejje.work.RoadWorker.enqueue(app) }
        com.canis.hejje.work.RoadWorker.enqueue(app, delaySec = 30)
    }
}
