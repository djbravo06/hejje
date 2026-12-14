package com.canis.hejje.domain

import java.text.Normalizer
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale

/** What search looks at in one trip. [from] and [to] are the names shown for its ends (a saved place, or the area). */
class SearchTrip(
    val id: Long,
    val start: Long,
    val distanceM: Double,
    val from: String?,
    val to: String?,
    val note: String = "",
    val tags: List<String> = emptyList(),
    /** Areas the route went through, between its ends. */
    val via: List<String> = emptyList(),
)

/** A trip that matches, how well, and why (for matches that the trip's title doesn't show). */
class SearchHit(val id: Long, val score: Double, val why: String? = null)

/**
 * Searches trips the way people type: every word must match somewhere — a place at either end, a
 * place passed on the way, the note, a tag — allowing typos and unfinished words; dates ("12 oct",
 * "october", "yesterday", "saturdays", "last week") and distances ("40 km", "over 100 km") filter.
 * Best matches come first, then the newest.
 */
object TripSearch {
    class Query(
        val words: List<String>,
        val dates: List<DateSpan>,
        val weekdays: Set<DayOfWeek>,
        val daypart: Daypart?,
        val weekends: Boolean?,
        /** Distance range in metres. */
        val distance: ClosedFloatingPointRange<Double>?,
    ) {
        val isEmpty: Boolean get() = words.isEmpty() && dates.isEmpty() && weekdays.isEmpty() && daypart == null && weekends == null && distance == null
    }

    private val WEEKDAYS: Map<String, DayOfWeek> = DayOfWeek.entries.flatMap { d ->
        val full = d.getDisplayName(TextStyle.FULL, Locale.ENGLISH).lowercase()
        listOf(full to d, full + "s" to d, full.take(3) to d)
    }.toMap()

    /** Words that often only join others ("home to office"): they count when they match, but need not. */
    val JOINERS = setOf("to", "from", "the", "a", "an", "and", "in", "on", "at", "of", "via", "trip", "trips", "drive", "drives", "for", "with", "near")

    fun normal(s: String): String = Normalizer.normalize(s.lowercase(Locale.ROOT), Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")

    fun parse(text: String, today: LocalDate, miles: Boolean = false): Query {
        var t = normal(text)
            .replace("→", " ").replace("->", " ")
            .replace(Regex("(?<=\\d),(?=\\d{3})"), "")
            .replace(Regex("(?<=\\d)\\s*[–—-]\\s*(?=\\d)"), " - ")
            .replace(Regex("(?<=\\d)(km|kms|mi)\\b"), " $1")
            .replace(Regex("(?<=\\d)\\+"), " +")
            .replace(Regex("([<>])(?=\\s*\\d)"), " $1 ")
        t = t.replace(Regex("['’]s\\b"), "").replace("'", "").replace("’", "")
        t = t.replace(Regex("[^\\p{L}\\p{N}<>+\\- ]"), " ")
        val tokens = t.split(' ').filter { it.isNotBlank() }

        // Distances: "40 km", "over 100 km", "> 100 km", "100+ km", "under 5 km".
        val unit = if (miles) 1609.344 else 1000.0
        var distance: ClosedFloatingPointRange<Double>? = null
        val rest = ArrayList<String>()
        var i = 0
        while (i < tokens.size) {
            val w = tokens[i]
            val n = w.toDoubleOrNull()
            val next = tokens.getOrNull(i + 1)
            val unitWord = next in setOf("km", "kms", "kilometres", "kilometers", "mi", "miles", "mile")
            val plus = next == "+" && tokens.getOrNull(i + 2)?.let { it in setOf("km", "kms", "mi", "miles") } == true
            if (n != null && (unitWord || plus)) {
                val m = n * if (next == "mi" || next == "miles" || next == "mile" || tokens.getOrNull(i + 2) in setOf("mi", "miles")) 1609.344 else unit
                val before = rest.lastOrNull()
                distance = when {
                    plus || before in setOf("over", "above", "more", ">", "longer", "least") -> m..Double.MAX_VALUE
                    before in setOf("under", "below", "less", "<", "shorter", "within") -> 0.0..m
                    else -> (m * 0.8).coerceAtMost(m - 1_000)..(m * 1.2).coerceAtLeast(m + 1_000)
                }
                if (before in setOf("over", "above", "more", ">", "longer", "under", "below", "less", "<", "shorter", "within")) rest.removeAt(rest.size - 1)
                if (rest.lastOrNull() == "than") { rest.removeAt(rest.size - 1); if (rest.lastOrNull() in setOf("more", "less", "longer", "shorter")) rest.removeAt(rest.size - 1) }
                if (rest.lastOrNull() == "at" && distance.endInclusive == Double.MAX_VALUE) rest.removeAt(rest.size - 1)
                i += if (plus) 3 else 2
                continue
            }
            rest += w
            i++
        }
        // Dates, then weekdays on their own ("saturdays": every Saturday).
        val dates = SearchDates.read(rest, today)
        val weekdays = HashSet<DayOfWeek>()
        val words = ArrayList<String>()
        for (w in dates.rest) {
            val d = WEEKDAYS[w]
            if (d != null) weekdays += d else words += w
        }
        return Query(
            words.filter { it != "-" && it != "+" && it.isNotBlank() }, dates.spans, weekdays, dates.daypart, dates.weekends, distance,
        )
    }

    fun search(q: Query, trips: List<SearchTrip>, zone: ZoneId): List<SearchHit> {
        if (q.isEmpty) return trips.sortedByDescending { it.start }.map { SearchHit(it.id, 0.0) }
        val out = ArrayList<Pair<SearchHit, Long>>()
        for (t in trips) {
            if (!filters(q, t, zone)) continue
            var total = 0.0
            var why: String? = null
            var bestWhy = 0.0
            var endsWhy: String? = null
            var all = true
            for (w in q.words) {
                var best = 0.0
                var bestField: String? = null
                fun field(text: String?, weight: Double, label: (String) -> String?) {
                    if (text.isNullOrBlank()) return
                    val s = match(w, text) * weight
                    if (s > best) { best = s; bestField = label(text) }
                }
                // A saved place and the area's name are joined with " · "; say which one matched.
                fun part(text: String) = text.split(" · ").maxBy { match(w, it) }.substringBefore(", ")
                field(t.to, 1.0) { "To " + part(it) }
                field(t.from, 0.95) { "From " + part(it) }
                t.tags.forEach { tag -> field(tag, 0.9) { "Tag: $it" } }
                field(t.note, 0.8) { "Note: " + excerpt(it, w) }
                t.via.forEach { v -> field(v, 0.7) { "Via $it" } }
                if (best <= 0.0) { if (w in JOINERS) continue; all = false; break }
                total += best
                // Where it started or ended is the weakest reason to show; the others say more.
                val ends = bestField?.let { it.startsWith("To ") || it.startsWith("From ") } == true
                if (ends) { if (endsWhy == null) endsWhy = bestField } else if (bestField != null && best > bestWhy) { bestWhy = best; why = bestField }
            }
            if (!all) continue
            out += SearchHit(t.id, total, why ?: endsWhy) to t.start
        }
        return out.sortedWith(compareByDescending<Pair<SearchHit, Long>> { it.first.score }.thenByDescending { it.second }).map { it.first }
    }

    private fun filters(q: Query, t: SearchTrip, zone: ZoneId): Boolean {
        val day = Insights.dayOf(t.start, zone)
        if (q.dates.isNotEmpty() && q.dates.none { day in it }) return false
        if (q.weekdays.isNotEmpty() && day.dayOfWeek !in q.weekdays) return false
        q.weekends?.let { w -> if ((day.dayOfWeek == DayOfWeek.SATURDAY || day.dayOfWeek == DayOfWeek.SUNDAY) != w) return false }
        q.daypart?.let { p -> if (java.time.Instant.ofEpochMilli(t.start).atZone(zone).hour !in p) return false }
        q.distance?.let { if (t.distanceM !in it) return false }
        return true
    }

    /**
     * How well one typed word matches a text (0..1): a whole word 1, the start of a word 0.9 (still
     * typing), inside a word or across a space 0.7 ("silkboard"), a typo 0.6 or 0.5.
     */
    fun match(word: String, text: String): Double {
        val w = normal(word)
        if (w.isEmpty()) return 0.0
        val n = normal(text)
        val parts = n.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
        var best = 0.0
        for (p in parts) {
            best = maxOf(best, when {
                p == w -> 1.0
                w.length >= 2 && p.startsWith(w) -> 0.9
                w.length >= 3 && p.contains(w) -> 0.7
                w.length >= 4 && typo(w, p) -> if (w.length >= 6) 0.6 else 0.55
                else -> 0.0
            })
            if (best == 1.0) return best
        }
        if (w.length >= 4 && best < 0.7) {
            val joined = parts.joinToString("")
            if (joined.contains(w)) best = maxOf(best, 0.7)
            else if (w.length >= 6 && joined.windowed(w.length, 1, partialWindows = false).any { distance(it, w) <= 1 }) best = maxOf(best, 0.5)
        }
        return best
    }

    /** A typo of the word, or of the start of a longer word: one change in up to 7 letters, two in longer. */
    private fun typo(w: String, p: String): Boolean {
        val allowed = if (w.length >= 8) 2 else 1
        if (distance(w, p) <= allowed) return true
        // Still typing: the start of a longer word with a typo ("koramnga" for "koramangala").
        return p.length > w.length && distance(w, p.take(w.length)) <= allowed && w.length >= 5
    }

    /** Edits between two words; swapping two letters counts as one. */
    fun distance(a: String, b: String): Int {
        if (kotlin.math.abs(a.length - b.length) > 2) return 3
        val d = Array(a.length + 1) { IntArray(b.length + 1) }
        for (i in 0..a.length) d[i][0] = i
        for (j in 0..b.length) d[0][j] = j
        for (i in 1..a.length) for (j in 1..b.length) {
            val cost = if (a[i - 1] == b[j - 1]) 0 else 1
            d[i][j] = minOf(d[i - 1][j] + 1, d[i][j - 1] + 1, d[i - 1][j - 1] + cost)
            if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) d[i][j] = minOf(d[i][j], d[i - 2][j - 2] + 1)
        }
        return d[a.length][b.length]
    }

    /** A few words of [text] around [word], for showing why a note matched. */
    private fun excerpt(text: String, word: String): String {
        if (text.length <= 40) return text
        val at = normal(text).indexOf(normal(word)).coerceAtLeast(0)
        val from = (at - 15).coerceAtLeast(0).let { s -> text.lastIndexOf(' ', s).let { if (it < 0) 0 else it + 1 } }
        val to = (at + 25).coerceAtMost(text.length).let { e -> text.indexOf(' ', e).let { if (it < 0) text.length else it } }
        return (if (from > 0) "…" else "") + text.substring(from, to).trim() + if (to < text.length) "…" else ""
    }
}

/** How close trips came to a place or road found on the map. */
object TripNear {
    /** One trip and its closest approach: metres, and whether it started or ended there. */
    class Near(val id: Long, val metres: Double, val started: Boolean, val ended: Boolean)

    /**
     * Trips that came within [radiusM] of [target] (lat, lon pairs: one point, or a road's line),
     * closest first.
     */
    fun find(target: List<DoubleArray>, tracks: List<TripTrack>, radiusM: Double): List<Near> {
        val grid = Grid(target, radiusM)
        val out = ArrayList<Near>()
        val step = (radiusM / 4).coerceIn(10.0, 200.0)
        for (track in tracks) {
            var best = Double.MAX_VALUE
            var first: Pair<Double, Double>? = null
            var last: Pair<Double, Double>? = null
            for (seg in track.segments) {
                val r = seg.data.route
                if (r.size == 0) continue
                if (first == null) first = r.lat[0] to r.lon[0]
                last = r.lat[r.size - 1] to r.lon[r.size - 1]
                if (r.size == 1) { grid.nearest(r.lat[0], r.lon[0])?.let { best = minOf(best, it) }; continue }
                for (e in 0 until r.size - 1) {
                    val d = Geo.distance(r.lat[e], r.lon[e], r.lat[e + 1], r.lon[e + 1])
                    val n = maxOf(1, (d / step).toInt())
                    for (k in 0..n) {
                        if (k == n && e < r.size - 2) continue
                        val u = k.toDouble() / n
                        grid.nearest(r.lat[e] + u * (r.lat[e + 1] - r.lat[e]), r.lon[e] + u * (r.lon[e + 1] - r.lon[e]))?.let { best = minOf(best, it) }
                    }
                }
            }
            if (best > radiusM) continue
            val started = first?.let { grid.nearest(it.first, it.second) } != null
            val ended = last?.let { grid.nearest(it.first, it.second) } != null
            out += Near(track.tripId, best, started, ended)
        }
        return out.sortedBy { it.metres }
    }

    /** Points of the target every few metres in cells of [radius], for "nearest within radius". */
    private class Grid(target: List<DoubleArray>, private val radius: Double) {
        private val lat = ArrayList<Double>()
        private val lon = ArrayList<Double>()
        private val cells = HashMap<Long, MutableList<Int>>()
        private val k: Double
        private val cell = radius.coerceAtLeast(20.0)

        init {
            val first = target.firstOrNull { it.size >= 2 }
            k = kotlin.math.cos(Math.toRadians(first?.get(0) ?: 0.0)) * 111_320.0
            val spacing = (radius / 3).coerceIn(5.0, 100.0)
            for (line in target) {
                if (line.size < 2) continue
                add(line[0], line[1])
                for (p in 1 until line.size / 2) {
                    val aLat = line[2 * p - 2]; val aLon = line[2 * p - 1]; val bLat = line[2 * p]; val bLon = line[2 * p + 1]
                    val n = maxOf(1, (Geo.distance(aLat, aLon, bLat, bLon) / spacing).toInt())
                    for (s in 1..n) add(aLat + (bLat - aLat) * s / n, aLon + (bLon - aLon) * s / n)
                }
            }
        }

        private fun key(x: Int, y: Int) = (x.toLong() shl 32) xor (y.toLong() and 0xffffffffL)
        private fun xOf(lo: Double) = kotlin.math.floor(lo * k / cell).toInt()
        private fun yOf(la: Double) = kotlin.math.floor(la * 111_320.0 / cell).toInt()

        private fun add(la: Double, lo: Double) {
            lat += la; lon += lo
            cells.getOrPut(key(xOf(lo), yOf(la))) { ArrayList() } += lat.size - 1
        }

        /** Metres to the nearest target point, or null when none is within the radius. */
        fun nearest(la: Double, lo: Double): Double? {
            val x = xOf(lo); val y = yOf(la)
            var best = Double.MAX_VALUE
            for (dx in -1..1) for (dy in -1..1) {
                val list = cells[key(x + dx, y + dy)] ?: continue
                for (i in list) {
                    val d = kotlin.math.hypot((lon[i] - lo) * k, (lat[i] - la) * 111_320.0)
                    if (d < best) best = d
                }
            }
            return if (best <= radius) best else null
        }
    }
}
