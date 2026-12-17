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

    /** The wheel speed correction, shared with the fusion and saved after each drive. */
    val calibration = ObdCalibration(settings.current.obdScale, settings.current.obdScaleCount)

    private val checking = MutableStateFlow(false)
    @Volatile private var job: Job? = null
    @Volatile private var stopping: Job? = null
    private val pending = ArrayList<ObdPointEntity>()
    private val pendingLock = Mutex()
    private var lastStored = 0L
    private var savedCount = calibration.count
    @Volatile private var totals = ObdTripTotals()

    init {
        controller.beforeFinalize = { flush() }
        scope.launch {
            combine(controller.live, settings.data, checking) { live, s, check -> live != null && usable(s) && s.obdAuto && !check && s.vehicle(live.vehicleId).usesObd }
                .distinctUntilChanged()
                .collect { on -> if (on) start() else stop() }
        }
    }

    private fun usable(s: SettingsData) = s.obdEnabled && s.obdAddress != null && profile(s) != null

    fun profile(s: SettingsData = settings.current): ObdProfile? =
        s.obdProfile?.let { runCatching { HejjeJson.decodeFromString(ObdProfile.serializer(), it) }.getOrNull() }

    private fun start() {
        if (job?.isActive == true) return
        totals = ObdTripTotals()
        job = scope.launch(Dispatchers.IO) { loop() }
    }

    private fun stop() {
        val j = job ?: return
        job = null
        stopping = j
        j.cancel()
        _live.value = ObdLive()
        scope.launch {
            j.join()
            flush()
            saveCalibration()
        }
    }

    private suspend fun loop() {
        var attempt = 0
        var connected = false
        // One log line per outage (not one per try): "not found" before any answer, "lost" after.
        var logged = false
        while (currentCoroutineContext().isActive) {
            val s = settings.current
            val profile = profile(s) ?: return
            val address = s.obdAddress ?: return
            _live.value = withTotals(ObdLive(if (attempt == 0) ObdStatus.CONNECTING else ObdStatus.LOST, attempt = attempt, fuelUnit = fuel(s).unit, connected = connected))
            var port: ObdPort? = null
            try {
                if (!ObdScanner.canConnect(app)) throw IOException("no Bluetooth permission")
                val (p, transport) = withTimeout(CONNECT_MS) { ObdConnector.open(app, address, ObdTransport.of(s.obdTransport)) }
                port = p
                if (transport.key != s.obdTransport) settings.update { it.copy(obdTransport = transport.key) }
                val elm = ElmSession(p)
                if (!withTimeout(SETUP_MS) { ObdHandshake(elm).resume(profile) }) throw IOException("car does not answer")
                // Readings left out as adapter errors: the first of each connection is logged as it was.
                var leftOut = 0
                val poller = ObdPoller(
                    elm, profile, System::currentTimeMillis, SystemClock::elapsedRealtimeNanos, { detail },
                    rpmLimit = { RpmLimit.of(settings.current.maxRpm) },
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
                poller.run { sample -> deliver(sample, s) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!logged) {
                    logged = true
                    log?.add(if (connected) LogKind.OBD_LOST else LogKind.OBD_NOT_FOUND, (e.message ?: e.javaClass.simpleName).take(60))
                }
            } finally {
                port?.close()
            }
            totals.gap()
            attempt++
            _live.value = _live.value.copy(status = ObdStatus.LOST, attempt = attempt)
            delay(backoff(attempt))
        }
    }

    private fun fuel(s: SettingsData) = FuelType.entries.getOrElse(s.fuelType) { FuelType.PETROL }

    private suspend fun deliver(sample: ObdSample, s: SettingsData) {
        listener?.invoke(sample)
        val fuel = fuel(s)
        val perHour = ObdFuel.perHour(sample, fuel, s.engineCc)
        val prev = _live.value
        // Distance per unit, smoothed over about ten seconds of driving.
        val instant = if (!perHour.isNaN() && perHour > 0.05f && !sample.speed.isNaN() && sample.speed > 5f) sample.speed / perHour else Float.NaN
        val economy = when {
            instant.isNaN() -> prev.economy
            prev.economy.isNaN() -> instant
            else -> prev.economy + (instant - prev.economy) * 0.05f
        }
        totals.add(sample, perHour, calibration::corrected)
        _live.value = withTotals(ObdLive(ObdStatus.LIVE, sample, 0, perHour, economy, fuel.unit, connected = true, mil = mil))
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

    private suspend fun saveCalibration() {
        val count = calibration.count
        if (count == savedCount) return
        savedCount = count
        settings.update { it.copy(obdScale = calibration.scale, obdScaleCount = count) }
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

    /** Saves a checked adapter as the one to use. A different car starts its speed correction afresh. */
    suspend fun use(address: String, name: String, transport: ObdTransport, profile: ObdProfile) {
        val old = profile()
        val sameCar = old != null && old.vin != null && old.vin == profile.vin
        if (!sameCar) {
            calibration.load(1f, 0)
            savedCount = 0
        }
        settings.update {
            it.copy(
                obdEnabled = true, obdAddress = address, obdName = name, obdTransport = transport.key,
                obdProfile = HejjeJson.encodeToString(ObdProfile.serializer(), profile), obdCheckedAt = System.currentTimeMillis(),
                obdScale = if (sameCar) it.obdScale else 1f, obdScaleCount = if (sameCar) it.obdScaleCount else 0,
            )
        }
    }

    /** Forgets the adapter (OBD stays on, waiting for a new one). */
    suspend fun forget() {
        calibration.load(1f, 0)
        savedCount = 0
        forgetSettings()
    }

    private suspend fun forgetSettings() = settings.update {
        it.copy(obdAddress = null, obdName = null, obdTransport = null, obdProfile = null, obdCheckedAt = 0, obdScale = 1f, obdScaleCount = 0)
    }

    companion object {
        private const val CONNECT_MS = 20_000L
        private const val SETUP_MS = 30_000L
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
