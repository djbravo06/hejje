package com.canis.hejje.domain

/**
 * Decides when a recording starts and stops. Pure logic with no Android dependency so it can be
 * tested with simulated Bluetooth events.
 *
 * - The car's Bluetooth connecting starts a recording (when auto-record is on).
 * - A disconnect does not stop immediately: the recording ends only if the car stays
 *   disconnected for [graceMs]. Short drop-outs ("flapping") are ignored.
 * - The recording then ends at the moment of the disconnect, not at the end of the grace period.
 * - A manual recording runs until stopped by hand, or until the car's Bluetooth, if it
 *   connected during the drive, disconnects.
 * - With several vehicles, the device that started (or joined) the drive is its device: another
 *   vehicle's device connecting or disconnecting meanwhile changes nothing.
 * - A vehicle can be set not to end on disconnect; it then ends by hand or by standing still.
 * - Movement detected without any device ([onMotionStart]) starts a drive like a manual one, but
 *   not marked manual: it ends by standing still (or by hand).
 */
class RecordingStateMachine(var state: State = State(), private val graceMs: Long = DEFAULT_GRACE_MS) {

    data class State(
        val recording: Boolean = false,
        val startedAt: Long = 0,
        val manual: Boolean = false,
        val carConnected: Boolean = false,
        /** Time of the Bluetooth disconnect we are waiting out, or 0. */
        val disconnectAt: Long = 0,
        /** The Bluetooth address of the vehicle device this drive belongs to (null: none, or not known). */
        val device: String? = null,
    )

    sealed interface Effect {
        data class Start(val at: Long, val manual: Boolean) : Effect
        data class Stop(val endAt: Long) : Effect
        /** Ask to be called back with [onTimer] at [at]. */
        data class Schedule(val at: Long) : Effect
        data object CancelSchedule : Effect
    }

    private fun other(device: String?) = device != null && state.device != null && !device.equals(state.device, ignoreCase = true)

    fun onCarConnected(now: Long, autoRecord: Boolean, device: String? = null): List<Effect> {
        val s = state
        // Another vehicle's device while this drive belongs to one: not ours.
        if (s.recording && other(device)) return emptyList()
        return when {
            // Back after the grace period, but its timer has not run yet: the drive ended at the
            // disconnect, as the timer would have said. Then this is a fresh connection.
            s.recording && s.disconnectAt != 0L && now >= s.disconnectAt + graceMs -> {
                state = State()
                listOf(Effect.CancelSchedule, Effect.Stop(s.disconnectAt)) + onCarConnected(now, autoRecord, device)
            }
            s.recording && s.disconnectAt != 0L -> {
                state = s.copy(carConnected = true, disconnectAt = 0, device = s.device ?: device)
                listOf(Effect.CancelSchedule)
            }
            s.recording -> {
                state = s.copy(carConnected = true, device = s.device ?: device)
                emptyList()
            }
            autoRecord -> {
                state = State(recording = true, startedAt = now, manual = false, carConnected = true, device = device)
                listOf(Effect.Start(now, manual = false))
            }
            else -> {
                state = s.copy(carConnected = true, device = device)
                emptyList()
            }
        }
    }

    /** @param endsDrive false for a vehicle set not to end its drives on disconnect. */
    fun onCarDisconnected(now: Long, device: String? = null, endsDrive: Boolean = true): List<Effect> {
        val s = state
        if (other(device)) return emptyList()
        if (!s.recording) {
            state = s.copy(carConnected = false, device = null)
            return emptyList()
        }
        if (!s.carConnected || s.disconnectAt != 0L) return emptyList()
        if (!endsDrive) {
            state = s.copy(carConnected = false)
            return emptyList()
        }
        state = s.copy(carConnected = false, disconnectAt = now)
        return listOf(Effect.Schedule(now + graceMs))
    }

    fun onTimer(now: Long): List<Effect> {
        val s = state
        if (!s.recording || s.disconnectAt == 0L) return emptyList()
        if (now < s.disconnectAt + graceMs) return listOf(Effect.Schedule(s.disconnectAt + graceMs))
        state = State()
        return listOf(Effect.Stop(s.disconnectAt))
    }

    fun onManualStart(now: Long): List<Effect> {
        val s = state
        if (s.recording) return emptyList()
        state = State(recording = true, startedAt = now, manual = true, carConnected = s.carConnected, device = s.device.takeIf { s.carConnected })
        return listOf(Effect.Start(now, manual = true))
    }

    /**
     * Movement was detected (Android's activity detection, or leaving the parking spot): a drive
     * starts that is not tied to a device, and ends by standing still or by hand. A device that is
     * already connected is kept, as for a manual start.
     */
    fun onMotionStart(now: Long): List<Effect> {
        val s = state
        if (s.recording) return emptyList()
        state = State(recording = true, startedAt = now, manual = false, carConnected = s.carConnected, device = s.device.takeIf { s.carConnected })
        return listOf(Effect.Start(now, manual = false))
    }

    fun onManualStop(now: Long): List<Effect> {
        val s = state
        if (!s.recording) return emptyList()
        val connected = s.carConnected && s.disconnectAt == 0L
        state = State(carConnected = connected, device = s.device.takeIf { connected })
        val endAt = if (s.disconnectAt != 0L) s.disconnectAt else now
        return listOf(Effect.CancelSchedule, Effect.Stop(endAt))
    }

    /** No movement for long enough: the drive ended at [endAt], when it came to rest. */
    fun onStill(endAt: Long): List<Effect> {
        val s = state
        if (!s.recording) return emptyList()
        val connected = s.carConnected && s.disconnectAt == 0L
        state = State(carConnected = connected, device = s.device.takeIf { connected })
        return listOf(Effect.CancelSchedule, Effect.Stop(endAt))
    }

    /** Moving again after a drive ended by standing still, with the vehicle's Bluetooth still connected. */
    fun onMovedAgain(now: Long): List<Effect> {
        val s = state
        if (s.recording || !s.carConnected) return emptyList()
        state = State(recording = true, startedAt = now, manual = false, carConnected = true, device = s.device)
        return listOf(Effect.Start(now, manual = false))
    }

    companion object {
        const val DEFAULT_GRACE_MS = 25_000L
    }
}
