package com.canis.hejje.engine

import android.content.Context
import com.canis.hejje.R
import com.canis.hejje.domain.Formatter
import com.canis.hejje.ui.ObdFormat
import kotlin.math.roundToInt

/** What the engine remembers of a week, month or year: its drives together. */
class EnginePeriod(
    val drives: Int,
    val laneMs: LongArray,
    /** Every drive kept its moods, so labouring can be counted. */
    val detailed: Boolean,
    /** Labouring could be seen on every drive. */
    val sawLabour: Boolean,
    val lugCount: Int,
    val idleMs: Long?,
    val coldStarts: Int,
    val warnings: Int,
) {
    val total: Long get() = laneMs.sum()

    /** Share of the time with the engine on spent cruising or calm, 0..100. */
    val cruisePct: Int get() = if (total <= 0) 0 else ((laneMs[Lane.CRUISING.ordinal] + laneMs[Lane.CALM.ordinal]) * 100f / total).roundToInt()

    companion object {
        fun of(trips: List<EngineTrip>): EnginePeriod? {
            if (trips.isEmpty()) return null
            val lanes = LongArray(Lane.entries.size)
            trips.forEach { t -> t.laneMs.forEachIndexed { i, v -> lanes[i] += v } }
            val idle = trips.mapNotNull { it.idleMs }
            return EnginePeriod(
                trips.size, lanes, trips.all { it.detailed }, trips.all { it.sawLabour }, trips.sumOf { it.lugCount },
                if (idle.isEmpty()) null else idle.sum(), trips.count { it.coldStart != null }, trips.count { it.mil },
            )
        }
    }
}

/**
 * The engine's words: calm observations with no pronouns at all (no I, you, he or she), saying only
 * what the adapter read. Every number comes from the readings; where nothing could be seen, the
 * words say so or stay quiet.
 */
object EngineVoice {
    /** Under this, a drive is too short to say much about. */
    const val SHORT_DRIVE_MS = 60_000L
    const val IDLE_WORTH_MS = 3 * 60_000L
    /** Up to this RPM while still cold counts as gentle. */
    const val GENTLE_COLD_RPM = 3_000f

    /** RPM said in hundreds: "under" rounds up, "reached" rounds down, so both stay true. */
    private fun up(rpm: Float) = kotlin.math.ceil(rpm / 100f) * 100f
    private fun down(rpm: Float) = kotlin.math.floor(rpm / 100f) * 100f

    /** A figure and its unit kept on one line ("2,700 rpm", never "2,700 / rpm"). */
    private fun rpm(v: Float) = ObdFormat.rpm(v).replace(' ', '\u00A0')

    fun trip(c: Context, e: EngineTrip, f: Formatter): List<String> {
        val out = ArrayList<String>()
        val main = e.main
        if (main != null && e.total >= SHORT_DRIVE_MS) {
            out += when (main) {
                Lane.CRUISING -> c.getString(R.string.engine_main_cruising, f.duration(e.ms(Lane.CRUISING)))
                Lane.CALM -> c.getString(R.string.engine_main_calm, f.duration(e.ms(Lane.CALM)))
                Lane.IDLING -> c.getString(R.string.engine_main_idling, f.duration(e.ms(Lane.IDLING)))
                Lane.PUSHING -> c.getString(R.string.engine_main_pushing, f.duration(e.ms(Lane.PUSHING)))
                Lane.COLD -> c.getString(R.string.engine_main_cold)
                Lane.LABOURING -> c.getString(R.string.engine_main_labouring, f.duration(e.ms(Lane.LABOURING)))
                Lane.HOT, Lane.WARNING -> c.getString(R.string.engine_main_other)
            }
        } else if (main != null) {
            out += c.getString(R.string.engine_main_short)
        }
        if (e.sawLabour) {
            val moving = e.ms(Lane.CRUISING) + e.ms(Lane.CALM) + e.ms(Lane.PUSHING) + e.ms(Lane.LABOURING)
            if (e.lugCount > 0) {
                out += c.resources.getQuantityString(R.plurals.engine_lugged, e.lugCount, e.lugCount, f.duration(e.lugMs.coerceAtLeast(1_000)))
            } else if (moving >= 5 * 60_000L) {
                out += c.getString(R.string.engine_never_lugged)
            }
        }
        e.coldStart?.let { cold ->
            val start = ObdFormat.temp(cold)
            out += when {
                e.warmUpMs == null -> c.getString(R.string.engine_cold_never_warm, start)
                e.coldRpmMax == null -> c.getString(R.string.engine_cold_start, start, f.duration(e.warmUpMs))
                e.coldRpmMax <= GENTLE_COLD_RPM -> c.getString(R.string.engine_cold_gentle, start, f.duration(e.warmUpMs), rpm(up(e.coldRpmMax)))
                else -> c.getString(R.string.engine_cold_hard, start, f.duration(e.warmUpMs), rpm(down(e.coldRpmMax)))
            }
        }
        e.coolantMax?.takeIf { it > EngineMood.HOT_C }?.let { out += c.getString(R.string.engine_hot, ObdFormat.temp(it)) }
        if (e.mil) {
            out += if (e.codes.isNotEmpty()) c.getString(R.string.engine_warning_codes, e.codes.joinToString(", "))
            else c.getString(R.string.engine_warning)
        }
        val idle = e.idleMs
        if (main != Lane.IDLING && idle != null && idle >= IDLE_WORTH_MS) out += c.getString(R.string.engine_idled, f.duration(idle))
        if (!e.detailed) out += c.getString(R.string.engine_rough_diary)
        else if (!e.sawLabour) out += c.getString(R.string.engine_no_load)
        return out
    }

    /** The engine on a period, compared with the one before ([before], null when it saw none of it). */
    fun period(c: Context, p: EnginePeriod, before: EnginePeriod?, f: Formatter): List<String> {
        val out = ArrayList<String>()
        out += c.resources.getQuantityString(R.plurals.engine_period_drives, p.drives, p.drives)
        val cruise = p.cruisePct
        out += when {
            before == null || before.total <= 0 -> c.getString(R.string.engine_period_cruise, cruise)
            cruise > before.cruisePct -> c.getString(R.string.engine_period_cruise_up, cruise, before.cruisePct)
            cruise < before.cruisePct -> c.getString(R.string.engine_period_cruise_down, cruise, before.cruisePct)
            else -> c.getString(R.string.engine_period_cruise_same, cruise)
        }
        if (p.sawLabour) {
            val b = before?.takeIf { it.sawLabour }
            out += when {
                p.lugCount == 0 -> c.getString(R.string.engine_period_never_lugged)
                b == null -> c.resources.getQuantityString(R.plurals.engine_period_lugged, p.lugCount, p.lugCount)
                p.lugCount < b.lugCount -> c.resources.getQuantityString(R.plurals.engine_period_lugged_down, p.lugCount, p.lugCount, b.lugCount)
                p.lugCount > b.lugCount -> c.resources.getQuantityString(R.plurals.engine_period_lugged_up, p.lugCount, p.lugCount, b.lugCount)
                else -> c.resources.getQuantityString(R.plurals.engine_period_lugged_same, p.lugCount, p.lugCount)
            }
        }
        p.idleMs?.takeIf { it >= IDLE_WORTH_MS }?.let { out += c.getString(R.string.engine_idled, f.duration(it)) }
        if (p.coldStarts > 0) out += c.resources.getQuantityString(R.plurals.engine_period_cold, p.coldStarts, p.coldStarts)
        if (p.warnings > 0) out += c.resources.getQuantityString(R.plurals.engine_period_warning, p.warnings, p.warnings)
        if (!p.detailed) out += c.getString(R.string.engine_rough_diary_period)
        return out
    }
}
