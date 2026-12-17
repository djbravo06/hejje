package com.canis.hejje.recording

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import com.canis.hejje.R
import com.canis.hejje.data.DriveLog
import com.canis.hejje.data.LogKind
import com.canis.hejje.data.RawBuffer
import com.canis.hejje.data.SettingsStore
import com.canis.hejje.data.db.RawDao
import com.canis.hejje.domain.FusedReading
import com.canis.hejje.domain.Geo
import com.canis.hejje.domain.MotionState
import com.canis.hejje.domain.RawPoint
import com.canis.hejje.domain.RecordingStateMachine
import com.canis.hejje.domain.RecordingStateMachine.Effect
import com.canis.hejje.domain.Garage
import com.canis.hejje.domain.StillWatch
import com.canis.hejje.domain.Vehicle
import com.canis.hejje.domain.TripProcessor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max

/** What the UI and the notification show while a drive is being recorded. */
data class LiveState(
    val startedAt: Long,
    val manual: Boolean,
    val distanceM: Double = 0.0,
    val hasFix: Boolean = false,
    val lastFixAt: Long = 0,
    /** The latest GPS fix, for the car display. */
    val last: RawPoint? = null,
    /** The fused speed to show (m/s), the forward acceleration when the sensors are trusted (NaN otherwise), and what the car is doing. */
    val speed: Float = 0f,
    val accel: Float = Float.NaN,
    val motion: MotionState = MotionState.UNKNOWN,
    /** One standard deviation of [speed], m/s. */
    val speedSigma: Float = Float.NaN,
    /** GPS has given no speed for too long to estimate one: [speed] is not to be shown. */
    val gap: Boolean = false,
    /** The garage vehicle of this drive, and whether you are a passenger. */
    val vehicleId: Long = Vehicle.FIRST_ID,
    val passenger: Boolean = false,
)

/** A drive just ended by standing still while its vehicle's Bluetooth stayed connected: moving on restarts it. */
data class Watch(val lat: Double, val lon: Double, val until: Long, val vehicleId: Long, val passenger: Boolean)

/**
 * The single place that reacts to "car connected", "car disconnected", manual start/stop and
 * incoming GPS fixes. Its state is saved on every change, so a recording survives the app being
 * killed or the phone rebooting.
 */
class RecordingController(
    private val app: Context,
    private val settings: SettingsStore,
    private val buffer: RawBuffer,
    private val rawDao: RawDao,
    private val finalizer: TripFinalizer,
    private val scope: CoroutineScope,
    /** Replaceable in tests. */
    private val clock: () -> Long = System::currentTimeMillis,
    graceMs: Long = RecordingStateMachine.DEFAULT_GRACE_MS,
    private val locationPrompt: LocationPrompt = LocationPrompt(app, com.canis.hejje.notify.Notifier(app)),
    private val log: DriveLog? = null,
) {
    private val prefs = app.getSharedPreferences("recording", Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())
    private val machine = RecordingStateMachine(load(), graceMs)
    private val flushLock = Mutex()
    private val finishingCount = AtomicInteger(0)
    private var lastPoint: RawPoint? = null
    private var lastFlush = 0L
    private var autoStartPending = false

    /** The vehicle and driver of the drive being recorded (kept across restarts). */
    private var currentVehicle: Long
        get() = prefs.getLong(KEY_VEHICLE, Vehicle.FIRST_ID)
        set(value) = prefs.edit(commit = true) { putLong(KEY_VEHICLE, value) }
    private var currentPassenger: Boolean
        get() = prefs.getBoolean(KEY_PASSENGER, false)
        set(value) = prefs.edit(commit = true) { putBoolean(KEY_PASSENGER, value) }

    /** The vehicle the next started drive gets (from the device that started it, or a restart). */
    private var pendingVehicle: Long? = null
    private var pendingPassenger = false
    /** The next stop throws the drive away: it never moved. */
    private var discardNext = false

    private var still: StillWatch? = null
    private var stillWarningShown = false
    private val notifier by lazy { com.canis.hejje.notify.Notifier(app) }

    private val _watch = MutableStateFlow<Watch?>(null)
    /** Set while watching for moving on after a drive ended by standing still. */
    val watching: StateFlow<Watch?> = _watch.asStateFlow()
    private val watchTimer = Runnable { endWatch() }

    private val _live = MutableStateFlow<LiveState?>(null)
    val live: StateFlow<LiveState?> = _live.asStateFlow()

    /** The line driven so far and the heading, for the live card on the Trips tab. */
    val trace = LiveTrace()

    /** True while the service has work: recording, or saving a drive that just ended. */
    private val _active = MutableStateFlow(machine.state.recording)
    val active: StateFlow<Boolean> = _active.asStateFlow()

    private val _finishing = MutableStateFlow(false)
    val finishing: StateFlow<Boolean> = _finishing.asStateFlow()

    val isRecording: Boolean get() = machine.state.recording
    val startedAt: Long get() = machine.state.startedAt
    /** Runs after a recording ends and before it is saved (the OBD readings are written then). */
    @Volatile var beforeFinalize: (suspend (session: String) -> Unit)? = null

    /** The id the current recording's raw data is stored under, or null when not recording. */
    val currentSession: String? get() = session
    private var session: String?
        get() = prefs.getString(KEY_SESSION, null)
        set(value) = prefs.edit(commit = true) { putString(KEY_SESSION, value) }

    private fun now() = clock()

    private fun load() = RecordingStateMachine.State(
        recording = prefs.getBoolean("recording", false),
        startedAt = prefs.getLong("startedAt", 0),
        manual = prefs.getBoolean("manual", false),
        carConnected = prefs.getBoolean("carConnected", false),
        disconnectAt = prefs.getLong("disconnectAt", 0),
        device = prefs.getString("device", null),
    )

    private fun persist() {
        val s = machine.state
        prefs.edit(commit = true) {
            putBoolean("recording", s.recording).putLong("startedAt", s.startedAt).putBoolean("manual", s.manual)
                .putBoolean("carConnected", s.carConnected).putLong("disconnectAt", s.disconnectAt)
                .putString("device", s.device)
        }
        _active.value = s.recording || finishingCount.get() > 0 || _watch.value != null
    }

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
    }

    /**
     * A vehicle's Bluetooth device connected ([address]; null: the vehicle used last, as before
     * the garage). A device no vehicle lists is ignored.
     */
    fun carConnected(source: String = "", address: String? = null) = onMain {
        val s = settings.current
        val vehicle = if (address == null) s.vehicle(s.lastVehicleId) else Garage.forDevice(s.vehicles, address, s.lastVehicleId) ?: return@onMain
        log?.add(LogKind.CAR_CONNECTED, source)
        val adopting = machine.state.recording && machine.state.device == null && address != null
        if (!machine.state.recording) {
            pendingVehicle = vehicle.id
            pendingPassenger = false
        }
        apply(machine.onCarConnected(now(), s.autoRecord && vehicle.autoStart, address))
        pendingVehicle = null
        // A drive started by hand that the vehicle's own Bluetooth then joins is that vehicle's.
        if (adopting && machine.state.device != null) setTripVehicle(vehicle.id)
    }

    fun carDisconnected(at: Long = now(), source: String = "", address: String? = null) = onMain {
        val s = settings.current
        val vehicle = if (address == null) s.vehicle(currentVehicle) else Garage.forDevice(s.vehicles, address, s.lastVehicleId) ?: return@onMain
        log?.add(LogKind.CAR_DISCONNECTED, source)
        apply(machine.onCarDisconnected(at, address, vehicle.endOnDisconnect))
        if (!machine.state.carConnected && _watch.value != null) endWatch()
    }

    fun manualStart() = onMain { apply(machine.onManualStart(now())) }

    /** The drive being recorded is in [vehicleId] (also the vehicle the next manual start uses). */
    fun setTripVehicle(vehicleId: Long) = onMain {
        currentVehicle = vehicleId
        still?.let { old -> still = newStill(vehicleId, startedAt).also { it.state = old.state } }
        _live.value = _live.value?.copy(vehicleId = vehicleId)
        scope.launch { settings.update { it.copy(lastVehicleId = vehicleId) } }
    }

    fun setTripPassenger(passenger: Boolean) = onMain {
        currentPassenger = passenger
        _live.value = _live.value?.copy(passenger = passenger)
    }

    /** "Keep recording": the drive does not end by standing still for a while. */
    fun keepRecording() = onMain {
        still?.hold(now())
        persistStill()
        cancelStillWarning()
    }

    /** True while a start from outside the app is tried: a refusal is then not reported as a problem. */
    private var quietStartFailure = false

    /**
     * Starts recording from outside the app (the Quick Settings tile), on the main thread.
     * Returns false if Android did not allow it; the caller then opens the app to start there.
     */
    fun tryManualStart(): Boolean {
        quietStartFailure = true
        try {
            apply(machine.onManualStart(now()))
        } finally {
            quietStartFailure = false
        }
        return _live.value != null
    }

    fun manualStop() = onMain {
        if (!machine.state.recording && _watch.value != null) {
            endWatch()
            return@onMain
        }
        apply(machine.onManualStop(now()))
    }

    private val timer = Runnable { apply(machine.onTimer(now())) }

    private fun apply(effects: List<Effect>) {
        val startedAt = _live.value?.startedAt ?: prefs.getLong("startedAt", 0)
        persist()
        for (e in effects) when (e) {
            is Effect.Start -> start(e)
            is Effect.Stop -> stop(startedAt, e.endAt, discardNext).also { discardNext = false }
            is Effect.Schedule -> {
                main.removeCallbacks(timer)
                main.postDelayed(timer, max(0L, e.at - now()))
            }
            Effect.CancelSchedule -> main.removeCallbacks(timer)
        }
    }

    private fun start(e: Effect.Start) {
        session = UUID.randomUUID().toString()
        lastPoint = null
        trace.reset()
        autoStartPending = !e.manual
        val s = settings.current
        val active = Garage.active(s.vehicles)
        val vehicleId = pendingVehicle ?: active.firstOrNull { it.id == s.lastVehicleId }?.id ?: active.firstOrNull()?.id ?: Vehicle.FIRST_ID
        currentVehicle = vehicleId
        currentPassenger = pendingVehicle != null && pendingPassenger
        endWatch()
        still = newStill(vehicleId, e.at)
        stillWarningShown = false
        persistStill()
        _live.value = LiveState(e.at, e.manual, vehicleId = vehicleId, passenger = currentPassenger)
        log?.add(LogKind.REC_STARTED, if (e.manual) DriveLog.MANUAL else DriveLog.AUTO)
        locationPrompt.onDriveStart(settings.current.locationPrompts)
        launchService()
    }

    private fun launchService(): Boolean = try {
        ContextCompat.startForegroundService(app, Intent(app, RecordingService::class.java))
        true
    } catch (ex: Exception) {
        // Android refused a background start (missing "Allow all the time" or battery exemption).
        startFailed(app.getString(R.string.problem_background_start))
        false
    }

    /** Called when recording could not begin; nothing has been recorded. */
    fun startFailed(reason: String) = onMain {
        val id = session
        machine.state = RecordingStateMachine.State(carConnected = machine.state.carConnected, device = machine.state.device.takeIf { machine.state.carConnected })
        main.removeCallbacks(timer)
        session = null
        _live.value = null
        still = null
        trace.reset()
        persist()
        locationPrompt.onDriveEnd(enabled = false)
        log?.add(LogKind.START_REFUSED, reason)
        if (!quietStartFailure) reportProblem(reason)
        if (id != null) scope.launch { finalizer.finalizeOrphan(id) }
    }

    fun reportProblem(reason: String) {
        scope.launch { settings.update { it.copy(lastProblem = reason, lastProblemAt = now()) } }
    }

    private fun stop(startedAt: Long, endAt: Long, discard: Boolean = false) {
        val id = session ?: return
        val vehicleId = currentVehicle
        val passenger = currentPassenger
        session = null
        _live.value = null
        still = null
        cancelStillWarning()
        trace.reset()
        finishingCount.incrementAndGet()
        _finishing.value = true
        _active.value = true
        scope.launch {
            try {
                flushLock.withLock { buffer.flush() }
                runCatching { beforeFinalize?.invoke(id) }
                if (discard) finalizer.discard(id) else finalizer.finalize(id, startedAt, max(endAt, startedAt + 1), vehicleId, passenger)
            } catch (ex: Exception) {
                reportProblem(app.getString(R.string.problem_save_failed, ex.message ?: ex.javaClass.simpleName))
            } finally {
                onMain {
                    locationPrompt.onDriveEnd(settings.current.locationPrompts)
                    _finishing.value = finishingCount.decrementAndGet() > 0
                    _active.value = machine.state.recording || finishingCount.get() > 0 || _watch.value != null
                }
            }
        }
    }

    /** A new GPS fix from the service (main thread). */
    fun onLocation(p: RawPoint) {
        val live = _live.value ?: return
        val id = session ?: return
        locationPrompt.onFix()
        buffer.append(id, p)
        var distance = live.distanceM
        val fused = !p.fDist.isNaN()
        val stopped = p.fState == MotionState.STOPPED.ordinal
        val shown = if (!p.fSpeed.isNaN()) p.fSpeed else if (p.speed.isNaN() || stopped) 0f else max(0f, p.speed)
        if (fused) distance += p.fDist
        if (p.acc.isNaN() || p.acc <= TripProcessor.MAX_ACCURACY_M) {
            val last = lastPoint
            if (!fused && last != null && p.t > last.t) {
                // No fusion (no sensor worker, or a gap): the straight line, when clearly moving.
                val d = Geo.distance(last.lat, last.lon, p.lat, p.lon)
                val speed = d / ((p.t - last.t) / 1000.0)
                val moving = if (p.speed.isNaN()) speed > 1.0 else p.speed > 1.0f && !stopped
                if (moving && speed < 70) distance += d
            }
            lastPoint = p
            trace.add(p, moving = !stopped)
        }
        when {
            live.lastFixAt == 0L -> log?.add(LogKind.FIRST_FIX, ((p.t - live.startedAt) / 1000).coerceAtLeast(0).toString())
            !live.hasFix -> log?.add(LogKind.GPS_REGAINED, ((p.t - live.lastFixAt) / 1000).toString())
        }
        val gap = p.fState >= 0 && p.fSpeed.isNaN()
        _live.value = live.copy(distanceM = distance, hasFix = true, lastFixAt = p.t, last = p, speed = shown, gap = gap)
        still?.onFix(p.t, if (!p.fSpeed.isNaN()) p.fSpeed else p.speed)
        checkStill()
        if (autoStartPending) {
            autoStartPending = false
            scope.launch { settings.update { it.copy(lastAutoStart = now()) } }
        }
        if (buffer.pendingCount >= BATCH_SIZE || p.t - lastFlush >= BATCH_MS) {
            lastFlush = p.t
            // A failed write keeps its fixes for the next flush (see RawBuffer.flush); not a crash.
            scope.launch { runCatching { flushLock.withLock { buffer.flush() } } }
        }
    }

    /** The live fused picture between fixes (about ten times a second), from the sensor worker. */
    fun onFused(r: FusedReading) {
        val live = _live.value ?: return
        _live.value = live.copy(speed = r.speed, accel = r.accel, motion = r.state, speedSigma = r.speedSigma, gap = r.gap)
    }

    /** Called regularly by the service: flags GPS loss (tunnel) for the notification. */
    fun checkFix() {
        checkStill()
        val live = _live.value ?: return
        if (live.hasFix && now() - live.lastFixAt > FIX_LOST_MS) {
            _live.value = live.copy(hasFix = false)
            log?.add(LogKind.GPS_LOST)
        }
    }

    private fun newStill(vehicleId: Long, startedAt: Long): StillWatch {
        val v = settings.current.vehicle(vehicleId)
        return StillWatch(v.kind.movingKmh, v.stillMin * 60_000L, startedAt)
    }

    private fun persistStill() {
        val st = still?.state ?: return
        prefs.edit {
            putLong("stillSince", st.slowSince).putBoolean("stillMoved", st.everMoved)
                .putLong("stillHold", st.holdUntil).putBoolean("stillWarned", st.warned)
        }
    }

    private fun restoreStill(vehicleId: Long, startedAt: Long) {
        still = newStill(vehicleId, startedAt).also {
            it.state = StillWatch.State(
                everMoved = prefs.getBoolean("stillMoved", false),
                slowSince = prefs.getLong("stillSince", startedAt),
                holdUntil = prefs.getLong("stillHold", 0),
                warned = prefs.getBoolean("stillWarned", false),
            )
        }
    }

    /** Ends the drive once it has stood still long enough; warns a few minutes before. */
    private fun checkStill() {
        val w = still ?: return
        if (!machine.state.recording) return
        val before = w.state
        when (val a = w.check(now())) {
            StillWatch.Action.Warn -> {
                notifier.stillWarning(w.minutesLeft(now()))
                stillWarningShown = true
            }
            is StillWatch.Action.End -> endStill(a)
            StillWatch.Action.None -> if (w.state.slowSince == 0L) cancelStillWarning()
        }
        if (w.state != before) persistStill()
    }

    private fun cancelStillWarning() {
        if (!stillWarningShown) return
        stillWarningShown = false
        notifier.cancelStillWarning()
    }

    private fun endStill(a: StillWatch.Action.End) {
        val vehicleId = currentVehicle
        val passenger = currentPassenger
        val rest = lastPoint
        log?.add(if (a.neverMoved) LogKind.NEVER_MOVED else LogKind.STILL_ENDED)
        discardNext = a.neverMoved
        apply(machine.onStill(max(a.at, startedAt + 1)))
        discardNext = false
        // Still connected to the vehicle (parked with the engine on, a bike's Bluetooth at home):
        // moving on within the hour carries on, and joins this drive.
        if (machine.state.carConnected && rest != null) {
            _watch.value = Watch(rest.lat, rest.lon, now() + StillWatch.WATCH_MS, vehicleId, passenger)
            main.removeCallbacks(watchTimer)
            main.postDelayed(watchTimer, StillWatch.WATCH_MS)
            persist()
        }
    }

    /** A low-power fix while watching for moving on. */
    fun onWatchFix(lat: Double, lon: Double, speed: Float) = onMain {
        val w = _watch.value ?: return@onMain
        if (machine.state.recording) return@onMain
        val kind = settings.current.vehicle(w.vehicleId).kind
        val moved = Geo.distance(w.lat, w.lon, lat, lon) >= StillWatch.WATCH_MOVED_M || (!speed.isNaN() && speed * 3.6f >= kind.movingKmh * 2)
        if (!moved) return@onMain
        log?.add(LogKind.MOVED_AGAIN)
        pendingVehicle = w.vehicleId
        pendingPassenger = w.passenger
        apply(machine.onMovedAgain(now()))
        pendingVehicle = null
    }

    private fun endWatch() {
        main.removeCallbacks(watchTimer)
        if (_watch.value == null) return
        _watch.value = null
        persist()
    }

    /**
     * Runs once when the app process starts. Saves fixes left over from a crash and, if a drive
     * was in progress, carries on recording it (or closes it when the car is no longer connected).
     */
    fun recover() {
        // What was saved before this process started. The car may connect (or the user tap Start)
        // while recovery runs; such a new recording must be left alone.
        val saved = machine.state
        val activeId = session
        scope.launch {
            buffer.recover()
            for (orphan in rawDao.sessions()) if (orphan != activeId && orphan != session) finalizer.finalizeOrphan(orphan)
            finalizer.purgeObd(session ?: activeId)
            val lastTime = activeId?.let { rawDao.lastTime(it) }
            val points = activeId?.let { id -> rawDao.points(id).map(RawBuffer::toRaw) }.orEmpty()
            val distance = if (points.isEmpty()) 0.0 else liveDistance(points)
            onMain {
                if (machine.state == saved && session == activeId) {
                    trace.load(points.filter { it.acc.isNaN() || it.acc <= TripProcessor.MAX_ACCURACY_M })
                    resume(activeId, lastTime, distance)
                }
            }
        }
    }

    private fun resume(activeId: String?, lastTime: Long?, distance: Double) {
        val s = machine.state
        if (!s.recording) return
        if (activeId == null) {
            machine.state = RecordingStateMachine.State(carConnected = s.carConnected, device = s.device.takeIf { s.carConnected })
            persist()
            return
        }
        // Interrupted long ago (app killed, phone off): that drive is over. Close it at its last fix
        // instead of carrying on with a huge hole in the middle.
        val lastSeen = lastTime ?: s.startedAt
        if (now() - lastSeen > STALE_MS) {
            log?.add(LogKind.STALE_CLOSED)
            // The drive is over, but whether the car is still connected is not: keep it, so its disconnect still counts.
            machine.state = RecordingStateMachine.State(carConnected = s.carConnected, device = s.device.takeIf { s.carConnected })
            main.removeCallbacks(timer)
            persist()
            stop(s.startedAt, lastSeen)
            checkCarStillConnected(lastTime)
            return
        }
        log?.add(LogKind.RECOVERED)
        restoreStill(currentVehicle, s.startedAt)
        if (_live.value == null) _live.value = LiveState(s.startedAt, s.manual, distance, lastFixAt = lastTime ?: 0, vehicleId = currentVehicle, passenger = currentPassenger)
        if (!launchService()) return
        if (s.disconnectAt != 0L) {
            apply(machine.onTimer(now()))
            return
        }
        checkCarStillConnected(lastTime)
    }

    /** We may have missed the disconnect while the app was not running: check the vehicle's device directly. */
    private fun checkCarStillConnected(lastTime: Long?) {
        val s = settings.current
        val address = machine.state.device ?: s.vehicle(currentVehicle).devices.firstOrNull()?.address
        if (address != null && machine.state.carConnected) {
            CarBluetooth.isConnected(app, address) { connected ->
                if (!connected && machine.state.carConnected && machine.state.disconnectAt == 0L) {
                    carDisconnected(lastTime ?: now(), address = address.takeIf { machine.state.device != null })
                }
            }
        }
    }

    /** Distance of the fixes so far: the fused metres where known, else the straight line while moving. */
    private fun liveDistance(points: List<RawPoint>): Double {
        var d = 0.0
        val clean = TripProcessor.cleanKeepingDistance(points)
        for (i in 1 until clean.size) {
            val p = clean[i]
            if (!p.fDist.isNaN()) d += p.fDist
            else if (p.speed.isNaN() || p.speed > 1f) d += Geo.distance(clean[i - 1].lat, clean[i - 1].lon, p.lat, p.lon)
        }
        return d
    }

    companion object {
        private const val KEY_SESSION = "session"
        private const val KEY_VEHICLE = "vehicleId"
        private const val KEY_PASSENGER = "passenger"
        private const val BATCH_SIZE = 30
        private const val BATCH_MS = 30_000L
        private const val FIX_LOST_MS = 15_000L
        private const val STALE_MS = 30 * 60_000L
    }
}
