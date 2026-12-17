package com.canis.hejje.domain

/**
 * Ends a drive that has stopped moving. Pure logic, fed GPS speeds and the clock.
 *
 * - Moving means faster than walking pace ([movingKmh]) for 3 fixes in a row, so a brief GPS speed
 *   spike while parked does not count, and walking away after parking does not either.
 * - The countdown runs from the first slow fix after the last movement; with no fixes at all it
 *   keeps running only if the last thing seen was slow (a tunnel at speed starts no countdown).
 * - [WARN_BEFORE_MS] before the end it asks once; "keep recording" holds the end off by [HOLD_MS].
 * - The drive ends at the moment it came to rest, so the wait is not added to it.
 */
class StillWatch(private val movingKmh: Float, private val stillMs: Long, startedAt: Long) {
    sealed interface Action {
        data object None : Action
        data object Warn : Action
        /** The drive is over: it ended at [at]; [neverMoved] when it never got going (nothing to keep). */
        data class End(val at: Long, val neverMoved: Boolean) : Action
    }

    data class State(
        val movingRun: Int = 0,
        val everMoved: Boolean = false,
        /** When it came to rest (0 while moving). */
        val slowSince: Long = 0,
        val holdUntil: Long = 0,
        val warned: Boolean = false,
    )

    var state = State(slowSince = startedAt)

    val enabled: Boolean get() = stillMs > 0

    /** A GPS fix with its speed, m/s (NaN: unknown, changes nothing). */
    fun onFix(t: Long, speed: Float) {
        if (speed.isNaN()) return
        val s = state
        state = if (speed * 3.6f >= movingKmh) {
            val run = s.movingRun + 1
            if (run >= MOVING_FIXES) State(run, everMoved = true, slowSince = 0, holdUntil = 0, warned = false)
            else s.copy(movingRun = run)
        } else {
            s.copy(movingRun = 0, slowSince = if (s.slowSince == 0L) t else s.slowSince)
        }
    }

    /** "Keep recording": no end for [HOLD_MS] from [now]. */
    fun hold(now: Long) {
        state = state.copy(holdUntil = now + HOLD_MS, warned = false)
    }

    fun check(now: Long): Action {
        val s = state
        if (!enabled || s.slowSince == 0L) return Action.None
        val deadline = maxOf(s.slowSince + stillMs, s.holdUntil)
        return when {
            now >= deadline -> Action.End(s.slowSince, !s.everMoved)
            now >= deadline - WARN_BEFORE_MS && !s.warned -> {
                state = s.copy(warned = true)
                Action.Warn
            }
            else -> Action.None
        }
    }

    /** Whole minutes until the drive ends without movement. */
    fun minutesLeft(now: Long): Int {
        val s = state
        if (s.slowSince == 0L) return 0
        val deadline = maxOf(s.slowSince + stillMs, s.holdUntil)
        return ((deadline - now + 59_999) / 60_000).toInt().coerceAtLeast(1)
    }

    companion object {
        const val MOVING_FIXES = 3
        const val WARN_BEFORE_MS = 3 * 60_000L
        const val HOLD_MS = 30 * 60_000L
        /** After a drive ends by standing still with its Bluetooth still connected: how long to watch for moving on. */
        const val WATCH_MS = 60 * 60_000L
        /** Moving on: this far from where it stopped. */
        const val WATCH_MOVED_M = 200.0
    }
}
