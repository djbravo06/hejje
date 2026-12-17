package com.canis.hejje.obd

import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable

/** What a checked adapter and car can do; saved, and used to reconnect quickly. */
@Serializable
data class ObdProfile(
    val elm: String,
    /** ELM protocol number ('1'..'C') as a string. */
    val protocol: String,
    val pids: List<Int>,
    val vin: String? = null,
    val volts: Float = Float.NaN,
    /** Readings per second measured in the test. */
    val rate: Float = 0f,
    /** Several PIDs per request work (CAN only). */
    val multi: Boolean = false,
) {
    val can: Boolean get() = Elm.isCan(protocol.firstOrNull())
    val protocolName: String get() = Elm.protocolName(protocol.firstOrNull())
    fun has(pid: Int) = pid in pids

    /** What this car reports, so screens leave out what it never will. */
    val reports: ObdReports get() = ObdReports(
        speed = has(Pid.SPEED), rpm = has(Pid.RPM), coolant = has(Pid.COOLANT),
        fuel = has(Pid.MAF) || has(Pid.FUEL_RATE) || (has(Pid.MAP) && has(Pid.IAT) && has(Pid.RPM)),
    )
}

/** Which figures a car's adapter reports: speed, RPM, coolant, and any way of working out fuel. */
data class ObdReports(val speed: Boolean, val rpm: Boolean, val coolant: Boolean, val fuel: Boolean) {
    /** Idling with the engine on needs both the engine (RPM) and standing still (speed). */
    val idle: Boolean get() = speed && rpm

    companion object {
        /** Not known yet (no checked profile): everything is shown, as before. */
        val ALL = ObdReports(true, true, true, true)
    }
}

enum class HandshakeStep { CONNECT, ADAPTER, PROTOCOL, ENGINE, TEST }

/** Why a check failed, for the user: which step, and what to try. */
enum class HandshakeFailure { NO_LINK, NOT_ELM, NO_CAR, NO_SPEED, UNSTABLE }

sealed interface HandshakeEvent {
    data class Running(val step: HandshakeStep, val detail: String = "") : HandshakeEvent
    data class Passed(val step: HandshakeStep, val detail: String) : HandshakeEvent
    data class Failed(val step: HandshakeStep, val why: HandshakeFailure, val detail: String) : HandshakeEvent
    data class Done(val profile: ObdProfile) : HandshakeEvent
}

/**
 * The checks an adapter must pass before Hejje uses it, and the quick set-up on each reconnect.
 *
 * Full check: the adapter answers (ATZ, echo/spaces/headers off), the car's protocol is found
 * automatically (ATSP0 then 0100), the supported readings and VIN are read, and ten seconds of
 * speed and RPM are polled to measure rate and errors.
 */
class ObdHandshake(private val elm: ElmSession, private val clock: () -> Long = System::currentTimeMillis) {

    /** Runs the full check; reports each step to [report]. Returns the profile, or null if a step failed. */
    suspend fun check(testMs: Long = TEST_MS, report: (HandshakeEvent) -> Unit): ObdProfile? {
        report(HandshakeEvent.Running(HandshakeStep.ADAPTER))
        val version = reset() ?: run {
            report(HandshakeEvent.Failed(HandshakeStep.ADAPTER, HandshakeFailure.NOT_ELM, ""))
            return null
        }
        val volts = Elm.volts(elm.send("ATRV").lines)
        report(HandshakeEvent.Passed(HandshakeStep.ADAPTER, version + if (volts.isNaN()) "" else " · %.1f V".format(volts)))

        report(HandshakeEvent.Running(HandshakeStep.PROTOCOL))
        elm.send("ATSP0")
        val first = elm.send("0100", SEARCH_TIMEOUT_MS)
        if (!first.ok) {
            report(HandshakeEvent.Failed(HandshakeStep.PROTOCOL, HandshakeFailure.NO_CAR, first.error?.name ?: "timeout"))
            return null
        }
        val protocol = Elm.protocol(elm.send("ATDPN").lines) ?: '0'
        report(HandshakeEvent.Passed(HandshakeStep.PROTOCOL, Elm.protocolName(protocol)))

        report(HandshakeEvent.Running(HandshakeStep.ENGINE))
        val pids = supported(Elm.mode01(first.lines))
        if (Pid.SPEED !in pids && Pid.RPM !in pids) {
            report(HandshakeEvent.Failed(HandshakeStep.ENGINE, HandshakeFailure.NO_SPEED, ""))
            return null
        }
        val now = Elm.mode01(elm.send("010C").lines + elm.send("010D").lines)
        val rpm = now[Pid.RPM]?.let { Pid.value(Pid.RPM, it) }
        val speed = now[Pid.SPEED]?.let { Pid.value(Pid.SPEED, it) }
        if (rpm == null && speed == null) {
            report(HandshakeEvent.Failed(HandshakeStep.ENGINE, HandshakeFailure.NO_SPEED, ""))
            return null
        }
        val vin = runCatching { Elm.vin(elm.send("0902", 4_000).lines) }.getOrNull()
        report(HandshakeEvent.Passed(HandshakeStep.ENGINE, "RPM ${rpm?.toInt() ?: "–"} · speed ${speed?.toInt() ?: "–"} km/h"))

        report(HandshakeEvent.Running(HandshakeStep.TEST))
        val can = Elm.isCan(protocol)
        val multi = can && Pid.SPEED in pids && Pid.RPM in pids &&
            Elm.mode01(elm.send("010C0D").lines).let { Pid.RPM in it && Pid.SPEED in it }
        val fast = listOf(Pid.SPEED, Pid.RPM).filter { it in pids }
        var ok = 0
        var bad = 0
        val start = clock()
        while (clock() - start < testMs) {
            if (multi) {
                val r = elm.send("01" + fast.joinToString("") { "%02X".format(it) })
                if (r.ok && Elm.mode01(r.lines).keys.containsAll(fast)) ok += fast.size else bad++
            } else for (pid in fast) {
                val r = elm.send("01%02X".format(pid))
                if (r.ok && pid in Elm.mode01(r.lines)) ok++ else bad++
            }
        }
        val seconds = ((clock() - start).coerceAtLeast(1)) / 1000f
        val rate = ok / seconds
        val share = if (ok + bad == 0) 0f else ok.toFloat() / (ok + bad)
        if (share < MIN_SUCCESS || rate < MIN_RATE) {
            report(HandshakeEvent.Failed(HandshakeStep.TEST, HandshakeFailure.UNSTABLE, "%.1f/s · %d%% ok".format(rate, (share * 100).toInt())))
            return null
        }
        report(HandshakeEvent.Passed(HandshakeStep.TEST, "%.1f readings/s · %d%% ok".format(rate, (share * 100).toInt())))
        val profile = ObdProfile(version, protocol.toString(), pids.sorted(), vin, volts, rate, multi)
        report(HandshakeEvent.Done(profile))
        return profile
    }

    /**
     * Quick set-up on reconnect with a known [profile]: reset, the saved protocol, one request.
     * Falls back to automatic search if the saved protocol no longer answers. True when ready.
     */
    suspend fun resume(profile: ObdProfile): Boolean {
        reset() ?: return false
        elm.send("ATSP" + profile.protocol)
        if (elm.send("0100", SEARCH_TIMEOUT_MS).ok) return true
        elm.send("ATSP0")
        return elm.send("0100", SEARCH_TIMEOUT_MS).ok
    }

    /** Resets the adapter and sets the reply format; returns its version, or null if it does not answer. */
    private suspend fun reset(): String? {
        var version: String? = null
        for (attempt in 0 until 3) {
            val z = elm.send("ATZ", RESET_TIMEOUT_MS)
            version = Elm.version(z.raw) ?: Elm.version(elm.send("ATI").raw)
            if (version != null) break
            delay(300)
        }
        version ?: return null
        for (c in listOf("ATE0", "ATL0", "ATS0", "ATH0", "ATAT1")) elm.send(c)
        return version
    }

    /** All supported PIDs, following the chain of bitmaps (0100 → 0120 → ...). */
    private suspend fun supported(first: Map<Int, IntArray>): Set<Int> {
        val maps = HashMap(first)
        var base = 0x00
        while (base < 0xC0 && (maps[base]?.let { (it[3] and 1) != 0 } == true)) {
            base += 0x20
            val r = elm.send("01%02X".format(base))
            Elm.mode01(r.lines)[base]?.let { maps[base] = it } ?: break
        }
        return Pid.supported(maps)
    }

    companion object {
        const val TEST_MS = 10_000L
        const val SEARCH_TIMEOUT_MS = 12_000L
        const val RESET_TIMEOUT_MS = 3_000L
        const val MIN_SUCCESS = 0.8f
        const val MIN_RATE = 2f
    }
}
