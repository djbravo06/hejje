package com.canis.hejje.domain

/**
 * A drive started by motion (Android's activity detection, or leaving the parking spot) is only
 * kept once GPS shows real travel: faster than [fastKmh] for [CONFIRM_MS] in all, within
 * [WINDOW_MS] of the start. Walking, a lift, a phone shaken on a desk never get there, and are
 * thrown away without a trace. Pure logic, fed GPS speeds and the clock.
 */
class MotionCheck(private val fastKmh: Float, private val startedAt: Long) {
    enum class Result { PENDING, CONFIRMED, FAILED }

    data class State(val fastMs: Long = 0, val lastFastT: Long = 0, val confirmed: Boolean = false)

    var state = State()

    /** A GPS fix with its speed, m/s (NaN: unknown, changes nothing). */
    fun onFix(t: Long, speed: Float) {
        if (speed.isNaN() || state.confirmed) return
        val s = state
        state = if (speed * 3.6f >= fastKmh) {
            // Time between two fast fixes counts; a long gap (tunnel, lost fix) does not.
            val add = if (s.lastFastT != 0L && t > s.lastFastT && t - s.lastFastT <= MAX_STEP_MS) t - s.lastFastT else 0L
            val fast = s.fastMs + add
            State(fast, t, fast >= CONFIRM_MS)
        } else {
            s.copy(lastFastT = 0)
        }
    }

    fun check(now: Long): Result = when {
        state.confirmed -> Result.CONFIRMED
        now - startedAt >= WINDOW_MS -> Result.FAILED
        else -> Result.PENDING
    }

    companion object {
        const val CONFIRM_MS = 60_000L
        const val WINDOW_MS = 5 * 60_000L
        private const val MAX_STEP_MS = 10_000L

        /** Real travel, km/h: a vehicle's, or a bicycle's (slower). */
        fun fastKmh(kind: VehicleKind?): Float = if (kind == VehicleKind.BICYCLE) 8f else 15f

        /** No new motion drive this soon after one ended (waiting at a gate, a short stop). */
        const val COOLDOWN_MS = 3 * 60_000L

        /** Walking, with GPS slow this long, ends a motion drive early (at the moment it stopped). */
        const val WALK_END_MS = 2 * 60_000L
    }
}
