package com.canis.hejje.domain.ask

import com.canis.hejje.domain.Insights
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale

/** Days [from]..[to] (inclusive) and how to name them, e.g. "Last week" or "1–15 Oct". */
data class DateSpan(val from: LocalDate, val to: LocalDate, val label: String) {
    operator fun contains(day: LocalDate) = day >= from && day <= to
    val days: Long get() = to.toEpochDay() - from.toEpochDay() + 1
}

/** A part of the day trips start in, by hour [from] (inclusive) to [to] (exclusive; may wrap past midnight). */
enum class Daypart(val from: Int, val to: Int, val label: String) {
    MORNING(5, 12, "mornings"), AFTERNOON(12, 17, "afternoons"), EVENING(17, 21, "evenings"), NIGHT(21, 5, "nights");

    operator fun contains(hour: Int) = if (from < to) hour in from until to else hour >= from || hour < to
}

/** What the date words of a question said, and the words left over. */
data class DateWords(
    val spans: List<DateSpan>,
    val daypart: Daypart?,
    /** true: weekends only, false: weekdays only, null: every day. */
    val weekends: Boolean?,
    val rest: List<String>,
)

/**
 * Reads the dates in a question: "today", "last week", "this month", "in October", "October 2025",
 * "last 3 months", "past 10 days", "1-15 Oct", "Oct 1 to 15", "on 5 Oct", "on Monday", "2025",
 * "all time", plus "weekends", "weekdays", "mornings", "evenings" and "nights".
 */
object AskDates {
    private val MONTHS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
    private val DAYS = DayOfWeek.entries.associateBy { it.getDisplayName(TextStyle.FULL, Locale.ENGLISH).lowercase() }
    private val NUMBERS = mapOf(
        "a" to 1, "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6,
        "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10, "twelve" to 12, "couple" to 2, "few" to 3,
    )

    fun month(word: String): Int? {
        if (word.length < 3) return null
        val i = MONTHS.indexOf(word.take(3))
        if (i < 0) return null
        val full = java.time.Month.of(i + 1).getDisplayName(TextStyle.FULL, Locale.ENGLISH).lowercase()
        // "mar", "march", "sept" and "sep" are months; "mayor" or "decent" are not.
        return if (full.startsWith(word) || word == "sept") i + 1 else null
    }

    private fun day(word: String): Int? = word.removeSuffix("st").removeSuffix("nd").removeSuffix("rd").removeSuffix("th")
        .toIntOrNull()?.takeIf { it in 1..31 }

    private fun count(word: String): Int? = word.toIntOrNull()?.takeIf { it in 1..400 } ?: NUMBERS[word]

    private fun monthLabel(d: LocalDate) = d.month.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)
    private fun fullMonth(d: LocalDate) = d.month.getDisplayName(TextStyle.FULL, Locale.ENGLISH)

    fun read(words: List<String>, today: LocalDate): DateWords {
        val spans = ArrayList<DateSpan>()
        var daypart: Daypart? = null
        var weekends: Boolean? = null
        val rest = ArrayList<String>()
        val w = words
        var i = 0
        fun at(k: Int) = w.getOrNull(k)
        fun monthSpan(m: Int, year: Int?): DateSpan {
            // A month without a year is the latest one that has started.
            var start = LocalDate.of(year ?: today.year, m, 1)
            if (year == null && start > today) start = start.minusYears(1)
            val end = start.plusMonths(1).minusDays(1)
            val label = if (year == null && start.year == today.year) fullMonth(start) else "${fullMonth(start)} ${start.year}"
            return DateSpan(start, end, label)
        }
        fun dayOf(m: Int, d: Int, year: Int?): LocalDate? = runCatching {
            var date = LocalDate.of(year ?: today.year, m, d)
            if (year == null && date > today) date = date.minusYears(1)
            date
        }.getOrNull()
        fun dayLabel(d: LocalDate) = if (d.year == today.year) "${d.dayOfMonth} ${monthLabel(d)}" else "${d.dayOfMonth} ${monthLabel(d)} ${d.year}"
        fun range(a: LocalDate, b: LocalDate): DateSpan {
            val (x, y) = if (a <= b) a to b else b to a
            val label = when {
                x.month == y.month && x.year == y.year -> "${x.dayOfMonth}–${y.dayOfMonth} ${monthLabel(y)}" + if (y.year != today.year) " ${y.year}" else ""
                else -> dayLabel(x) + " – " + dayLabel(y)
            }
            return DateSpan(x, y, label)
        }
        fun year(k: Int): Int? = at(k)?.toIntOrNull()?.takeIf { it in 2000..2100 }

        while (i < w.size) {
            val a = w[i]
            val b = at(i + 1)
            val c = at(i + 2)
            when {
                a == "today" || (a == "this" && b in setOf("morning", "evening", "afternoon")) -> {
                    spans += DateSpan(today, today, "Today")
                    if (a == "this") { daypart = Daypart.valueOf(b!!.uppercase()); i++ }
                }
                a == "tonight" -> { spans += DateSpan(today, today, "Today"); daypart = Daypart.NIGHT }
                a == "yesterday" -> spans += DateSpan(today.minusDays(1), today.minusDays(1), "Yesterday")
                a == "day" && b == "before" && c == "yesterday" -> { spans += DateSpan(today.minusDays(2), today.minusDays(2), dayLabel(today.minusDays(2))); i += 2 }
                (a == "this" || a == "current") && b == "week" -> { spans += DateSpan(Insights.weekStart(today), today, "This week"); i++ }
                (a == "this" || a == "current") && b == "month" -> { spans += DateSpan(today.withDayOfMonth(1), today, "This month"); i++ }
                (a == "this" || a == "current") && b == "year" -> { spans += DateSpan(today.withDayOfYear(1), today, "This year"); i++ }
                (a == "last" || a == "previous" || a == "past") && b == "week" -> {
                    val s = Insights.weekStart(today).minusWeeks(1); spans += DateSpan(s, s.plusDays(6), "Last week"); i++
                }
                (a == "last" || a == "previous" || a == "past") && b == "month" -> {
                    val s = today.withDayOfMonth(1).minusMonths(1); spans += DateSpan(s, s.plusMonths(1).minusDays(1), "Last month"); i++
                }
                (a == "last" || a == "previous" || a == "past") && b == "year" -> {
                    val s = today.withDayOfYear(1).minusYears(1); spans += DateSpan(s, s.plusYears(1).minusDays(1), "Last year"); i++
                }
                (a == "last" || a == "past" || a == "previous") && b != null && count(b) != null && c != null && c.trimEnd('s') in setOf("day", "week", "month", "year") -> {
                    val n = count(b)!!
                    val unit = c.trimEnd('s')
                    val from = when (unit) {
                        "day" -> today.minusDays(n - 1L)
                        "week" -> today.minusWeeks(n.toLong()).plusDays(1)
                        "month" -> today.minusMonths(n.toLong()).plusDays(1)
                        else -> today.minusYears(n.toLong()).plusDays(1)
                    }
                    spans += DateSpan(from, today, "Last $n ${unit}s".let { if (n == 1) "Last $unit" else it })
                    i += 2
                }
                a == "all" && b == "time" -> { spans += DateSpan(LocalDate.of(2000, 1, 1), today, "All time"); i++ }
                a == "ever" || a == "alltime" -> spans += DateSpan(LocalDate.of(2000, 1, 1), today, "All time")
                a == "on" && b != null && DAYS.containsKey(b.trimEnd('s')) && !b.endsWith("s") -> {
                    val d = DAYS.getValue(b)
                    var date = today
                    while (date.dayOfWeek != d) date = date.minusDays(1)
                    spans += DateSpan(date, date, dayLabel(date)); i++
                }
                a == "last" && b != null && DAYS.containsKey(b) -> {
                    var date = today.minusDays(1)
                    while (date.dayOfWeek != DAYS.getValue(b)) date = date.minusDays(1)
                    spans += DateSpan(date, date, dayLabel(date)); i++
                }
                a in setOf("weekend", "weekends", "saturdays", "sundays") -> weekends = true
                a in setOf("weekday", "weekdays") -> weekends = false
                a in setOf("morning", "mornings") -> daypart = Daypart.MORNING
                a in setOf("afternoon", "afternoons") -> daypart = Daypart.AFTERNOON
                a in setOf("evening", "evenings") -> daypart = Daypart.EVENING
                a in setOf("night", "nights", "nighttime") && b?.startsWith("drive") != true -> daypart = Daypart.NIGHT
                // 1-15 oct, 1 to 15 oct, 1st oct, 5 oct 2025
                day(a) != null && b == "-" && c != null && day(c) != null && at(i + 3)?.let(::month) != null -> {
                    val m = month(w[i + 3])!!; val y = year(i + 4)
                    val x = dayOf(m, day(a)!!, y); val z = dayOf(m, day(c)!!, y)
                    if (x != null && z != null) spans += range(x, z)
                    i += 3 + if (y != null) 1 else 0
                }
                day(a) != null && b != null && month(b) != null && c in setOf("-", "to", "till", "until") && at(i + 3)?.let(::day) != null && at(i + 4)?.let(::month) != null -> {
                    val y = year(i + 5)
                    val x = dayOf(month(b)!!, day(a)!!, y); val z = dayOf(month(w[i + 4])!!, day(w[i + 3])!!, y)
                    if (x != null && z != null) spans += range(x, z)
                    i += 4 + if (y != null) 1 else 0
                }
                day(a) != null && b != null && month(b) != null -> {
                    val y = year(i + 2)
                    dayOf(month(b)!!, day(a)!!, y)?.let { spans += DateSpan(it, it, dayLabel(it)) }
                    i += 1 + if (y != null) 1 else 0
                }
                // oct 1-15, oct 1 to 15, oct 5, october 2025, october
                month(a) != null && b != null && day(b) != null && c in setOf("-", "to", "till", "until") && at(i + 3)?.let(::day) != null -> {
                    val m = month(a)!!; val y = year(i + 4)
                    val x = dayOf(m, day(b)!!, y); val z = dayOf(m, day(w[i + 3])!!, y)
                    if (x != null && z != null) spans += range(x, z)
                    i += 3 + if (y != null) 1 else 0
                }
                month(a) != null && b != null && year(i + 1) == null && day(b) != null -> {
                    val y = year(i + 2)
                    dayOf(month(a)!!, day(b)!!, y)?.let { spans += DateSpan(it, it, dayLabel(it)) }
                    i += 1 + if (y != null) 1 else 0
                }
                month(a) != null && (rest.lastOrNull() in setOf("in", "during", "for", "of", "since", "vs", "and", "than") || b == null ||
                    year(i + 1) != null || a.length > 3 || spans.isNotEmpty()) -> {
                    val y = year(i + 1)
                    spans += monthSpan(month(a)!!, y)
                    if (y != null) i++
                    if (rest.lastOrNull() in setOf("in", "during", "of")) rest.removeAt(rest.size - 1)
                }
                year(i) != null && rest.lastOrNull() in setOf("in", "during", "of", "for") -> {
                    val y = year(i)!!
                    spans += DateSpan(LocalDate.of(y, 1, 1), minOf(LocalDate.of(y, 12, 31), today), "$y")
                    rest.removeAt(rest.size - 1)
                }
                else -> rest += a
            }
            i++
        }
        // "in", "on", "during" left dangling before a date that was read.
        while (rest.isNotEmpty() && rest.last() in setOf("in", "on", "during", "for", "of", "since")) rest.removeAt(rest.size - 1)
        return DateWords(spans, daypart, weekends, rest)
    }
}
