package com.canis.hejje.domain

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

enum class PeriodKind { WEEK, MONTH, YEAR, ALL }

/** A calendar period, [from]..[to] inclusive; [back] counts periods before the current one. */
data class Period(val kind: PeriodKind, val from: LocalDate, val to: LocalDate, val back: Int) {
    operator fun contains(day: LocalDate) = day >= from && day <= to

    companion object {
        fun of(kind: PeriodKind, today: LocalDate, back: Int, firstDay: LocalDate?): Period = when (kind) {
            PeriodKind.WEEK -> Insights.weekStart(today).minusWeeks(back.toLong()).let { Period(kind, it, it.plusDays(6), back) }
            PeriodKind.MONTH -> today.withDayOfMonth(1).minusMonths(back.toLong()).let { Period(kind, it, it.plusMonths(1).minusDays(1), back) }
            PeriodKind.YEAR -> today.withDayOfYear(1).minusYears(back.toLong()).let { Period(kind, it, it.plusYears(1).minusDays(1), back) }
            PeriodKind.ALL -> Period(kind, minOf(firstDay ?: today, today), today, 0)
        }
    }
}

/** One bar of the overview chart: the distance driven [from]..[to]. */
data class Bucket(val from: LocalDate, val to: LocalDate, val distanceM: Double)

/** Places or tags: a name, the trips, and their distance. */
data class Group(val name: String, val ids: List<Long>, val distanceM: Double)

data class PeriodInsights(
    val period: Period,
    val totals: Totals,
    /** The same stretch of the period before: up to the same day while this one is still running. Null for all time. */
    val previous: Totals?,
    val buckets: List<Bucket>,
    val longest: TripSummary?,
    val topSpeed: TripSummary?,
    val highest: TripSummary?,
    val longestStreak: Int,
    /** Days in a row up to today (or yesterday); only meaningful while the period includes today. */
    val currentStreak: Int,
    val nightShare: Float,
    /** Share of driving time on weekdays 08-11 and 17-21. */
    val rushShare: Float,
    val idleMs: Long,
    val bandsMs: LongArray,
    /** Whose speed bands [bandsMs] uses (motor vehicles, or bicycles when the period has only those). */
    val bandsKind: VehicleKind = VehicleKind.CAR,
    /** The speed held longest across the period's trips, m/s; NaN with too little driving. */
    val cruising: Float,
    /** Hard accelerations and brakings per 100 km; NaN under 10 km. */
    val hardPer100Km: Float,
    val places: List<Group>,
    val tags: List<Group>,
    /** Typical (median) distance driven ÷ straight line of the period's trips of 1 km or more. */
    val circuity: Double?,
    val mostWinding: TripSummary?,
)

object Periods {
    val RUSH_HOURS = listOf(8..10, 17..20)

    fun compute(all: List<TripSummary>, period: Period, today: LocalDate, zone: ZoneId): PeriodInsights {
        val day = { t: TripSummary -> Insights.dayOf(t.start, zone) }
        val trips = all.filter { day(it) in period }
        val previous = previousRange(period, today)?.let { (a, b) -> Insights.totals(all.filter { day(it) in a..b }) }
        val days = trips.groupBy(day).keys
        val drivenDays = all.map(day).toSet()
        var current = 0
        var cursor = if (today in drivenDays) today else today.minusDays(1)
        while (cursor in drivenDays) { current++; cursor = cursor.minusDays(1) }

        // Speed bands only add up across trips that share them: motor vehicles, or else bicycles.
        val bandsKind = if (trips.isEmpty() || trips.any { it.kind.motorised }) VehicleKind.CAR else VehicleKind.BICYCLE
        val bands = LongArray(bandsKind.bandsKmh.size + 1)
        trips.filter { it.kind.bandsKmh.contentEquals(bandsKind.bandsKmh) }
            .forEach { t -> t.bandsMs?.forEachIndexed { i, v -> if (i < bands.size) bands[i] += v } }
        val moving = trips.sumOf { it.movingMs }.coerceAtLeast(1)
        val duration = trips.sumOf { it.end - it.start }.coerceAtLeast(1)
        val km = trips.sumOf { it.distanceM } / 1000
        val circuities = trips.filter { it.distanceM >= 1_000 }.mapNotNull { it.circuity }.sorted()
        fun groups(of: (TripSummary) -> List<String>) = trips.flatMap { t -> of(t).map { it to t } }.groupBy({ it.first }, { it.second })
            .map { (name, list) -> Group(name, list.map { it.id }, list.sumOf { it.distanceM }) }
            .sortedWith(compareByDescending<Group> { it.ids.size }.thenByDescending { it.distanceM })

        return PeriodInsights(
            period = period,
            totals = Insights.totals(trips),
            previous = previous,
            buckets = buckets(period, trips, day),
            longest = trips.maxByOrNull { it.distanceM },
            topSpeed = trips.maxByOrNull { it.maxSpeed },
            highest = trips.filter { it.altMax != null }.maxByOrNull { it.altMax!! },
            longestStreak = longestRun(days),
            currentStreak = if (today in period) current else 0,
            nightShare = (trips.sumOf { it.nightShare.toDouble() * it.movingMs } / moving).toFloat(),
            rushShare = (trips.sumOf { rushMs(it, zone) }.toDouble() / duration).toFloat(),
            idleMs = trips.sumOf { it.idleMs },
            bandsMs = bands,
            bandsKind = bandsKind,
            cruising = cruising(trips),
            // Hard braking depends on the vehicle: trips whose vehicle is not set yet are left out.
            hardPer100Km = trips.filter { it.vehicleId != Vehicle.UNSET_ID }.let { known ->
                val knownKm = known.sumOf { it.distanceM } / 1000
                if (knownKm < 10) Float.NaN else (known.sumOf { it.hardEvents } / knownKm * 100).toFloat()
            },
            places = groups { listOfNotNull(it.endPlace?.takeIf(String::isNotBlank)) }.take(5),
            tags = groups { it.tags },
            circuity = if (circuities.isEmpty()) null else circuities[circuities.size / 2],
            mostWinding = trips.filter { it.distanceM >= 2_000 && (it.twistiness ?: 0.0) >= RouteShape.STRAIGHT_MAX }.maxByOrNull { it.twistiness!! },
        )
    }

    /**
     * What a period is compared with: the period before, cut to as many days as have passed when
     * this one is still running, so a half-done month is not compared with a whole one.
     */
    fun previousRange(p: Period, today: LocalDate): Pair<LocalDate, LocalDate>? {
        val prevFrom = when (p.kind) {
            PeriodKind.WEEK -> p.from.minusWeeks(1)
            PeriodKind.MONTH -> p.from.minusMonths(1)
            PeriodKind.YEAR -> p.from.minusYears(1)
            PeriodKind.ALL -> return null
        }
        val prevTo = p.from.minusDays(1)
        if (today !in p) return prevFrom to prevTo
        val elapsed = ChronoUnit.DAYS.between(p.from, today)
        return prevFrom to minOf(prevTo, prevFrom.plusDays(elapsed))
    }

    private fun buckets(p: Period, trips: List<TripSummary>, day: (TripSummary) -> LocalDate): List<Bucket> {
        val byDay = trips.groupBy(day).mapValues { (_, l) -> l.sumOf { it.distanceM } }
        fun sum(a: LocalDate, b: LocalDate) = byDay.entries.filter { it.key >= a && it.key <= b }.sumOf { it.value }
        val months = ChronoUnit.MONTHS.between(p.from.withDayOfMonth(1), p.to.withDayOfMonth(1)).toInt() + 1
        return when {
            p.kind == PeriodKind.WEEK || p.kind == PeriodKind.MONTH ->
                generateSequence(p.from) { it.plusDays(1) }.takeWhile { it <= p.to }.map { Bucket(it, it, byDay[it] ?: 0.0) }.toList()
            p.kind == PeriodKind.YEAR || months <= 12 ->
                (0 until months).map { i -> p.from.withDayOfMonth(1).plusMonths(i.toLong()).let { m -> Bucket(m, m.plusMonths(1).minusDays(1), sum(m, m.plusMonths(1).minusDays(1))) } }
            else -> (p.from.year..p.to.year).map { y -> LocalDate.of(y, 1, 1).let { a -> Bucket(a, a.plusYears(1).minusDays(1), sum(a, a.plusYears(1).minusDays(1))) } }
        }
    }

    private fun longestRun(days: Set<LocalDate>): Int {
        var best = 0
        var run = 0
        var prev: LocalDate? = null
        for (d in days.sorted()) {
            run = if (prev != null && prev.plusDays(1) == d) run + 1 else 1
            best = maxOf(best, run)
            prev = d
        }
        return best
    }

    /** How much of a trip fell in weekday rush hours, ms. */
    fun rushMs(t: TripSummary, zone: ZoneId): Long {
        var total = 0L
        var day = Insights.dayOf(t.start, zone)
        val last = Insights.dayOf(t.end, zone)
        while (day <= last) {
            if (day.dayOfWeek != DayOfWeek.SATURDAY && day.dayOfWeek != DayOfWeek.SUNDAY) {
                for (h in RUSH_HOURS) {
                    val a = day.atTime(h.first, 0).atZone(zone).toInstant().toEpochMilli()
                    val b = day.atTime(h.last + 1, 0).atZone(zone).toInstant().toEpochMilli()
                    total += (minOf(b, t.end) - maxOf(a, t.start)).coerceAtLeast(0)
                }
            }
            day = day.plusDays(1)
        }
        return total
    }

    /** The cruising speed held for the most moving time across [trips], in the same 5 km/h steps as a trip's. */
    private fun cruising(trips: List<TripSummary>): Float {
        val steps = LongArray(400 / StatsCalculator.CRUISE_STEP_KMH)
        for (t in trips) {
            val c = t.cruising ?: continue
            if (c.isNaN()) continue
            val i = ((c * 3.6f) / StatsCalculator.CRUISE_STEP_KMH).toInt().coerceIn(0, steps.size - 1)
            steps[i] += t.movingMs
        }
        return StatsCalculator.cruising(steps)
    }
}
