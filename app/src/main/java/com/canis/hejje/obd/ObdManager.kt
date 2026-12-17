package com.canis.hejje.obd

import android.content.Context
import android.os.SystemClock
import com.canis.hejje.data.DriveLog
import com.canis.hejje.data.LogKind
import com.canis.hejje.data.SettingsData
import com.canis.hejje.data.SettingsStore
import com.canis.hejje.data.db.ObdDao
import com.canis.hejje.data.db.ObdPointEntity
import com.canis.hejje.domain.HejjeJson
import com.canis.hejje.domain.VehicleKind
import com.canis.hejje.recording.RecordingController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.IOException

enum class ObdStatus { OFF, CONNECTING, LIVE, LOST }

/**
 * What the screens show from the adapter. [perHour] is the fuel flow now (fuel unit per hour) and
 * [economy] the distance per unit over the last few seconds of driving, both estimates (NaN unknown).
 */
data class ObdLive(
    val status: ObdStatus = ObdStatus.OFF,
    val sample: ObdSample? = null,
    val attempt: Int = 0,
    val perHour: Float = Float.NaN,
    val economy: Float = Float.NaN,
    val fuelUnit: String = "L",
    /** The adapter answered at some point in this drive: when missing it was "lost", not "not found". */
    val connected: Boolean = false,
    /** This drive so far, while the adapter answered: fuel used (NaN if it can't be estimated) and idle time. */
    val tripFuel: Float = Float.NaN,
    val tripIdleMs: Long = 0,
    /** Distance per unit of fuel over the drive so far, NaN until there is enough to say. */
    val tripEconomy: Float = Float.NaN,
    /** The check-engine lamp, read once each time the adapter connects. */
    val mil: Boolean = false,
    /** What the car reports (everything while not known). */
    val reports: ObdReports = ObdReports.ALL,
)

/**
 * Runs the OBD adapter while a drive is recorded: connects when recording starts (the car's
 * Bluetooth started it), sets the adapter up for the saved profile, polls, and reconnects with
 * back-off when the link drops. Readings go to the speed fusion ([listener]), to the screens
 * ([live]) and to the database for the trip. Nothing runs while OBD is off in Settings.
 */
class ObdManager(
    private val app: Context,
    private val settings: SettingsStore,
    private val dao: ObdDao,
    private val controller: RecordingController,
    private val scope: CoroutineScope,
    private val log: DriveLog? = null,
) {
    private val _live = MutableStateFlow(ObdLive())
    val live: StateFlow<ObdLive> = _live.asStateFlow()

    /** The check-engine lamp from this connection's first reading of it. */
    @Volatile private var mil = false

    /** The car screen shows the combustion chamber: poll air flow, oxygen and fuel system status quickly. */
    @Volatile var detail = false

    /** Gets every reading (the recording service passes them to the speed fusion). Any thread. */
    @Volatile var listener: ((ObdSample) -> Unit)? = null

    /** The wheel speed correction of the car being driven, shared with the fusion and saved with that car. */
    val calibration = ObdCalibration()

    /**
     * The adapter connected to, for the vehicle being driven (two may share one adapter); null
     * [adapterId]: a drive started by hand, which looks for one ([ObdSearch]).
     */
    private data class Target(val adapterId: Long?, val vehicleId: Long)

    /** The adapter a hand-started drive found. */
    @Volatile private var found: Long? = null

    @Volatile private var target: Target? = null
    /** The car [calibration] belongs to. */
    @Volatile private var calibratedFor: Long? = null

    private val checking = MutableStateFlow(false)
    @Volatile private var job: Job? = null
    @Volatile private var stopping: Job? = null
    private val pending = ArrayList<ObdPointEntity>()
    private val pendingLock = Mutex()
    private var lastStored = 0L
    private var savedCount = 0
    @Volatile private var totals = ObdTripTotals()

    init {
        controller.beforeFinalize = { flush() }
        scope.launch {
            combine(controller.live, settings.data, checking) { live, s, check ->
                when {
                    live == null || !s.obdEnabled || !s.obdAuto || check -> null
                    live.manual -> if (ObdSearch.searches(s, live.vehicleId)) Target(null, live.vehicleId) else null
                    else -> s.adapterFor(live.vehicleId)?.takeIf { it.profile() != null }?.let { Target(it.id, live.vehicleId) }
                }
            }.distinctUntilChanged().collect { retarget(it) }
        }
    }

    /** Connects to [next]'s adapter (or none), and keeps the speed correction with the car driven. */
    private fun retarget(next: Target?) {
        val old = target
        target = next
        when {
            next == null -> stop()
            old == null -> { loadCalibration(next.vehicleId); start() }
            old.adapterId != next.adapterId -> { stop(); loadCalibration(next.vehicleId); start() }
            // The same adapter, now in another car (the drive's vehicle was changed): no new link.
            old.vehicleId != next.vehicleId -> {
                val done = captureCalibration()
                scope.launch { saveCalibration(done) }
                loadCalibration(next.vehicleId)
            }
        }
    }

    /** What the adapter in use reports (everything while none is known). */
    val reports: ObdReports get() {
        val t = target ?: return ObdReports.ALL
        val id = t.adapterId ?: found ?: return ObdReports.ALL
        return settings.current.adapters.firstOrNull { it.id == id }?.profile()?.reports ?: ObdReports.ALL
    }

    /** The checked profile of the adapter [vehicleId] uses (the first adapter's with none given). */
    fun profile(s: SettingsData = settings.current, vehicleId: Long? = null): ObdProfile? =
        (if (vehicleId == null) s.adapters.firstOrNull() else s.adapterFor(vehicleId))?.profile()

    private fun car() = settings.current.car(target?.vehicleId)

    private fun start() {
        if (job?.isActive == true) return
        totals = ObdTripTotals()
        found = null
        job = scope.launch(Dispatchers.IO) { loop() }
    }

    private fun stop() {
        val j = job ?: return
        job = null
        stopping = j
        j.cancel()
        _live.value = ObdLive()
        val done = captureCalibration()
        scope.launch {
            j.join()
            flush()
            saveCalibration(done)
        }
    }

    private suspend fun loop() {
        var attempt = 0
        var connected = false
        // One log line per outage (not one per try): "not found" before any answer, "lost" after.
        var logged = false
        // A hand-started drive: which saved adapter is being tried, and how many times so far.
        var searchIndex = 0
        var searchTries = 0
        while (currentCoroutineContext().isActive) {
            val t = target ?: return
            val s = settings.current
            val searching = t.adapterId == null && found == null
            val adapterId = t.adapterId ?: found ?: ObdSearch.candidates(s, t.vehicleId).getOrNull(searchIndex)?.id ?: run {
                // None answered: the drive goes on without OBD, and nothing warns about it.
                log?.add(LogKind.OBD_NOT_FOUND, "no saved adapter answered")
                _live.value = ObdLive()
                return
            }
            val adapter = s.adapters.firstOrNull { it.id == adapterId } ?: return
            val profile = adapter.profile() ?: return
            val address = adapter.address
            val status = if (attempt == 0 || searching) ObdStatus.CONNECTING else ObdStatus.LOST
            _live.value = withTotals(ObdLive(status, attempt = if (searching) 0 else attempt, fuelUnit = car().fuel.unit, connected = connected))
            var port: ObdPort? = null
            try {
                if (!ObdScanner.canConnect(app)) throw IOException("no Bluetooth permission")
                val (p, transport) = withTimeout(CONNECT_MS) { ObdConnector.open(app, address, ObdTransport.of(adapter.transport)) }
                port = p
                if (transport.key != adapter.transport) {
                    settings.update { it.withAdapters(it.adapters.map { a -> if (a.id == adapter.id) a.copy(transport = transport.key) else a }) }
                }
                val elm = ElmSession(p)
                if (!withTimeout(SETUP_MS) { ObdHandshake(elm).resume(profile) }) throw IOException("car does not answer")
                if (searching) {
                    found = adapter.id
                    // The adapter tells which vehicle this is: the drive moves to it when it was another.
                    ObdSearch.owner(settings.current, adapter.id, t.vehicleId)?.let { controller.setTripVehicle(it) }
                }
                // Readings left out as adapter errors: the first of each connection is logged as it was.
                var leftOut = 0
                val poller = ObdPoller(
                    elm, profile, System::currentTimeMillis, SystemClock::elapsedRealtimeNanos, { detail },
                    rpmLimit = { car().rpmLimit },
                    onLeftOut = { what -> if (leftOut++ == 0) log?.add(LogKind.OBD_LEFT_OUT, what.take(60)) },
                )
                attempt = 0
                connected = true
                logged = false
                log?.add(LogKind.OBD_CONNECTED, profile.protocolName)
                mil = false
                runCatching { poller.health() }.getOrNull()?.let { h ->
                    mil = h.mil
                    controller.currentSession?.let { id -> pendingLock.withLock { pending += ObdRows.row(id, System.currentTimeMillis(), h) } }
                }
                poller.run { sample -> deliver(sample) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!logged && !(searching && found == null)) {
                    logged = true
                    log?.add(if (connected) LogKind.OBD_LOST else LogKind.OBD_NOT_FOUND, (e.message ?: e.javaClass.simpleName).take(60))
                }
            } finally {
                port?.close()
            }
            if (searching && found == null) {
                if (++searchTries >= ObdSearch.TRIES) {
                    searchIndex++
                    searchTries = 0
                }
                delay(SEARCH_PAUSE_MS)
                continue
            }
            totals.gap()
            attempt++
            _live.value = _live.value.copy(status = ObdStatus.LOST, attempt = attempt)
            delay(backoff(attempt))
        }
    }

    private suspend fun deliver(sample: ObdSample) {
        listener?.invoke(sample)
        // The car's settings each time: the drive's vehicle may be changed while it is recorded.
        val car = car()
        val fuel = car.fuel
        val perHour = ObdFuel.perHour(sample, fuel, car.engineCc)
        val prev = _live.value
        // Distance per unit, smoothed over about ten seconds of driving.
        val instant = if (!perHour.isNaN() && perHour > 0.05f && !sample.speed.isNaN() && sample.speed > 5f) sample.speed / perHour else Float.NaN
        val economy = when {
            instant.isNaN() -> prev.economy
            prev.economy.isNaN() -> instant
            else -> prev.economy + (instant - prev.economy) * 0.05f
        }
        totals.add(sample, perHour, calibration::corrected)
        _live.value = withTotals(ObdLive(ObdStatus.LIVE, sample, 0, perHour, economy, fuel.unit, connected = true, mil = mil, reports = reports))
        val session = controller.currentSession ?: return
        if (sample.t - lastStored >= STORE_EVERY_MS) {
            lastStored = sample.t
            val size = pendingLock.withLock {
                pending += ObdRows.row(session, sample)
                pending.size
            }
            if (size >= BATCH) flush()
        }
    }

    private fun withTotals(live: ObdLive): ObdLive {
        val t = totals
        return live.copy(tripFuel = if (t.hasFuel) t.fuel.toFloat() else Float.NaN, tripIdleMs = t.idleMs, tripEconomy = t.economy)
    }

    /** Shows [state] as if an adapter were connected (screen tests, without Bluetooth). */
    @androidx.annotation.VisibleForTesting
    fun showForTest(state: ObdLive) {
        _live.value = state
    }

    /** Writes the readings not yet stored. */
    suspend fun flush() = withContext(NonCancellable + Dispatchers.IO) {
        val batch = pendingLock.withLock { ArrayList(pending).also { pending.clear() } }
        if (batch.isNotEmpty()) runCatching { dao.insert(batch) }
    }

    private class Learned(val vehicleId: Long, val scale: Float, val count: Int)

    private fun loadCalibration(vehicleId: Long) {
        val car = settings.current.car(vehicleId)
        calibration.load(car.speedScale, car.speedScaleCount)
        savedCount = car.speedScaleCount
        calibratedFor = vehicleId
    }

    /** What was learned since the last save, for the car it was learned in (taken now, saved later). */
    private fun captureCalibration(): Learned? {
        val id = calibratedFor ?: return null
        val count = calibration.count
        if (count == savedCount) return null
        savedCount = count
        return Learned(id, calibration.scale, count)
    }

    private suspend fun saveCalibration(l: Learned?) {
        l ?: return
        settings.update { it.withVehicle(l.vehicleId) { v -> v.copy(speedScale = l.scale, speedScaleCount = l.count) } }
    }

    /**
     * Checks an adapter step by step (connect, adapter, protocol, engine, ten-second test). Any
     * recording connection is paused meanwhile. The last event is [HandshakeEvent.Done] on success.
     */
    fun check(address: String): Flow<CheckEvent> = callbackFlow {
        checking.value = true
        val work = launch(Dispatchers.IO) {
            // Let a recording's connection close first: one link to the adapter at a time.
            withTimeoutOrNull(3_000) { while (job?.isActive == true) delay(50) }
            stopping?.join()
            send(CheckEvent(HandshakeEvent.Running(HandshakeStep.CONNECT)))
            val opened = try {
                withTimeout(CONNECT_MS + 10_000) { ObdConnector.open(app, address, null) }
            } catch (e: CancellationException) {
                if (e is kotlinx.coroutines.TimeoutCancellationException) null else throw e
            } catch (_: Exception) {
                null
            }
            if (opened == null) {
                send(CheckEvent(HandshakeEvent.Failed(HandshakeStep.CONNECT, HandshakeFailure.NO_LINK, "")))
                return@launch
            }
            val (port, transport) = opened
            try {
                send(CheckEvent(HandshakeEvent.Passed(HandshakeStep.CONNECT, transport.key), transport))
                ObdHandshake(ElmSession(port)).check { trySend(CheckEvent(it, transport)) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                send(CheckEvent(HandshakeEvent.Failed(HandshakeStep.ADAPTER, HandshakeFailure.NOT_ELM, "link dropped"), transport))
            } finally {
                port.close()
            }
        }
        awaitClose {
            work.cancel()
            checking.value = false
        }
    }.flowOn(Dispatchers.IO)

    /**
     * Saves a checked adapter: a new one is added to the list, one already there (the same
     * address) is updated. [forVehicle]: the car it was added for uses it from now on. Returns its id.
     */
    suspend fun use(address: String, name: String, transport: ObdTransport, profile: ObdProfile, forVehicle: Long? = null): Long {
        var id = 0L
        settings.update { s ->
            val list = s.adapters.toMutableList()
            // Cars on "the first adapter" keep the one they use now, whatever is added.
            var base = s
            list.firstOrNull()?.let { first ->
                for (v in s.vehicles) if (v.usesObd && v.kind == VehicleKind.CAR && v.adapterId == null) base = base.withVehicle(v.copy(adapterId = first.id))
            }
            val i = list.indexOfFirst { it.address.equals(address, ignoreCase = true) }
            val adapter = ObdAdapter(
                if (i >= 0) list[i].id else ObdAdapters.nextId(list), address, if (i >= 0) list[i].name else name, transport.key,
                HejjeJson.encodeToString(ObdProfile.serializer(), profile), System.currentTimeMillis(),
            )
            id = adapter.id
            if (i >= 0) list[i] = adapter else list += adapter
            val withList = base.withAdapters(list).copy(obdEnabled = true)
            if (forVehicle == null) withList else withList.withVehicle(forVehicle) { it.copy(obd = true, adapterId = adapter.id) }
        }
        return id
    }

    fun rename(adapterId: Long, name: String) = scope.launch {
        settings.update { s -> s.withAdapters(s.adapters.map { if (it.id == adapterId) it.copy(name = name) else it }) }
    }

    /** Removes an adapter; the cars that used it are set to none (they pick another in the Garage). */
    suspend fun forget(adapterId: Long) = settings.update { s ->
        val users = s.vehicles.filter { s.adapterFor(it.id)?.id == adapterId }.map { it.id }.toSet()
        var next = s.withAdapters(s.adapters.filter { it.id != adapterId })
        for (v in users) next = next.withVehicle(v) { it.copy(obd = false, adapterId = null) }
        next
    }

    companion object {
        private const val CONNECT_MS = 20_000L
        private const val SETUP_MS = 30_000L
        /** Between the tries of a hand-started drive's search. */
        private const val SEARCH_PAUSE_MS = 2_000L
        private const val STORE_EVERY_MS = 500L
        private const val BATCH = 120

        fun backoff(attempt: Int): Long = when (attempt) {
            1 -> 2_000L
            2 -> 5_000L
            3 -> 10_000L
            else -> 20_000L
        }
    }
}

/** A check step, with the transport that connected (known once connected). */
data class CheckEvent(val event: HandshakeEvent, val transport: ObdTransport? = null)
