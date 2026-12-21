package com.canis.hejje.engine

import com.canis.hejje.domain.Segment
import com.canis.hejje.obd.ObdFuel
import com.canis.hejje.obd.ObdStats
import com.canis.hejje.obd.ObdTrack

/** A stretch of a drive in one mood, wall-clock [from]..[to] ms, with what the readings said there. */
data class EngineRun(
    val lane: Lane, val from: Long, val to: Long,
    /** Mean RPM with the engine on, NaN unknown. */
    val rpm: Float,
    /** Mean OBD speed km/h, NaN unknown. */
    val speed: Float,
    /** Highest coolant °C, NaN unknown. */
    val coolant: Float,
) {
    val ms: Long get() = to - from
}

/**
 * What the engine remembers of one drive, only from what the adapter read. [detailed]: its moods
 * were kept for every moment (trips saved from 1.36.0); older trips only allow cruising, idling,
 * cold, hot and revving high, from the per-window figures, so it never claims calm or labouring there.
 */
class EngineTrip(
    val detailed: Boolean,
    /** Its moods were kept and the car reported load: labouring could be seen, so it can be counted (or said not to have happened). */
    val sawLabour: Boolean,
    val runs: List<EngineRun>,
    /** Ms in each [Lane]. */
    val laneMs: LongArray,
    val start: Long,
    val end: Long,
    /** Separate times it laboured (detailed only), and for how long in all. */
    val lugCount: Int,
    val lugMs: Long,
    /** Coolant at the start when it was a cold start (under 50 °C), else null. */
    val coldStart: Float?,
    val warmUpMs: Long?,
    /** Highest RPM while the coolant was under 50 °C. */
    val coldRpmMax: Float?,
    val coolantMax: Float?,
    val idleMs: Long?,
    val mil: Boolean,
    val codes: List<String>,
) {
    val total: Long get() = laneMs.sum()
    fun ms(l: Lane) = laneMs[l.ordinal]

    /** The mood of most of the drive. */
    val main: Lane? get() = Lane.entries.maxByOrNull { laneMs[it.ordinal] }?.takeIf { laneMs[it.ordinal] > 0 }

    companion object {
        /** A window counts only if the adapter saw at least this share of it. */
        const val SEEN = .3f

        /**
         * The engine's memory of [segments], or null when the adapter saw none of them (nothing is
         * said then). [maxRpm] is the engine's highest RPM (0 not set), [stats] the trip's car figures.
         */
        fun of(segments: List<Segment>, stats: ObdStats?, maxRpm: Int): EngineTrip? {
            val sorted = segments.sortedBy { it.start }
            val tracks = sorted.mapNotNull { s -> s.data.obd?.takeIf { it.size == s.data.profile.size && it.size > 0 }?.let { s to it } }
            if (tracks.isEmpty() || stats == null) return null
            val detailed = tracks.all { it.second.hasMoods }
            val laneMs = LongArray(Lane.entries.size)
            val runs = ArrayList<EngineRun>()
            var lugCount = 0
            var lugMs = 0L
            var coldRpm = Float.NaN
            for ((s, t) in tracks) {
                val step = s.data.profile.stepMs
                var open: Lane? = null
                var from = 0
                var lugging = false
                fun close(to: Int) {
                    val l = open ?: return
                    runs += run(l, t, s.start, step, from, to)
                    open = null
                }
                for (i in 0 until t.size) {
                    val l = laneAt(t, i, step, maxRpm, detailed)
                    if (l != null) laneMs[l.ordinal] += t.covered[i].toLong()
                    if (l != open) { close(i); if (l != null) { open = l; from = i } }
                    if (detailed) {
                        val lug = t.lugMs[i] > 0
                        if (lug && !lugging) lugCount++
                        lugging = lug
                        lugMs += t.lugMs[i]
                    }
                    if (!t.coolant[i].isNaN() && t.coolant[i] < EngineMood.COLD_C && !t.rpmMax[i].isNaN() && t.rpmMax[i] >= ObdFuel.ENGINE_ON_RPM)
                        coldRpm = if (coldRpm.isNaN()) t.rpmMax[i] else maxOf(coldRpm, t.rpmMax[i])
                }
                close(t.size)
            }
            if (laneMs.sum() <= 0) return null
            val first = tracks.first().second
            val cold = first.coolantStart.takeIf { !it.isNaN() && it < EngineMood.COLD_C }
            return EngineTrip(
                detailed, detailed && tracks.all { it.second.hasLoad }, mergeShort(runs), laneMs, sorted.first().start, sorted.last().end, lugCount, lugMs,
                cold, stats.warmUpMs, if (cold != null) coldRpm.takeUnless { it.isNaN() } else null,
                stats.coolantMax, stats.idleMs, stats.mil, stats.codes,
            )
        }

        /**
         * The mood of window [i]: kept as the trip was saved, or for older trips only what the
         * window's figures show for certain.
         */
        fun laneAt(t: ObdTrack, i: Int, step: Int, maxRpm: Int, detailed: Boolean): Lane? {
            if (t.covered[i] < step * SEEN) return null
            if (detailed) return t.lane[i].toInt().let { if (it in Lane.entries.indices) Lane.entries[it] else null }
            val c = t.coolant[i]
            val on = !t.rpm[i].isNaN() && t.rpm[i] >= ObdFuel.ENGINE_ON_RPM || t.movingMs[i] > 0
            if (!on) return null
            return when {
                c > EngineMood.HOT_C -> Lane.HOT
                c < EngineMood.COLD_C -> Lane.COLD
                maxRpm > 0 && !t.rpmMax[i].isNaN() && t.rpmMax[i] >= EngineMood.REV_SHARE * maxRpm -> Lane.PUSHING
                t.movingMs[i] * 2 > t.covered[i] -> Lane.CRUISING
                t.idleMs[i] * 2 > t.covered[i] -> Lane.IDLING
                else -> null
            }
        }

        private fun run(l: Lane, t: ObdTrack, segStart: Long, step: Int, from: Int, to: Int): EngineRun {
            var rpm = 0.0; var rpmMs = 0L; var sp = 0.0; var spMs = 0L; var c = Float.NaN
            for (i in from until to) {
                val ms = t.covered[i].toLong()
                if (!t.rpm[i].isNaN()) { rpm += t.rpm[i] * ms.toDouble(); rpmMs += ms }
                if (t.speed.size == t.size && !t.speed[i].isNaN()) { sp += t.speed[i] * ms.toDouble(); spMs += ms }
                if (!t.coolant[i].isNaN()) c = if (c.isNaN()) t.coolant[i] else maxOf(c, t.coolant[i])
            }
            return EngineRun(
                l, segStart + from.toLong() * step, segStart + to.toLong() * step,
                if (rpmMs > 0) (rpm / rpmMs).toFloat() else Float.NaN, if (spMs > 0) (sp / spMs).toFloat() else Float.NaN, c,
            )
        }

        /** Runs shorter than this join the one before, so the graph reads as moods, not noise. */
        const val SHORT_MS = 15_000L
        private val KEEP = setOf(Lane.LABOURING, Lane.HOT, Lane.WARNING)

        private fun mergeShort(runs: List<EngineRun>): List<EngineRun> {
            val out = ArrayList<EngineRun>()
            for (r in runs) {
                val last = out.lastOrNull()
                // Labouring, heat and the warning are always kept, however short: they matter most.
                if (last != null && last.to == r.from && (last.lane == r.lane || r.ms < SHORT_MS && r.lane !in KEEP && last.lane !in KEEP)) out[out.size - 1] = last.copy(to = r.to)
                else out += r
            }
            return out
        }
    }
}
