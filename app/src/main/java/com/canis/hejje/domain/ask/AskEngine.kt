package com.canis.hejje.domain.ask

import com.canis.hejje.domain.Formatter
import com.canis.hejje.domain.Geo
import com.canis.hejje.domain.Insights
import com.canis.hejje.domain.NamedPlace
import com.canis.hejje.domain.Period
import com.canis.hejje.domain.PeriodKind
import com.canis.hejje.domain.Periods
import com.canis.hejje.domain.StatsCalculator
import com.canis.hejje.domain.StretchPass
import com.canis.hejje.domain.Stretches
import com.canis.hejje.domain.TripSummary
import com.canis.hejje.domain.TripTrack
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** One trip, with what questions need. */
class AskTrip(
    val id: Long,
    val start: Long,
    val end: Long,
    val distanceM: Double,
    val movingMs: Long,
    val maxSpeed: Float,
    val startLat: Double,
    val startLon: Double,
    val endLat: Double,
    val endLon: Double,
    val startPlace: String? = null,
    val endPlace: String? = null,
    val tags: List<String> = emptyList(),
    val idleMs: Long = 0,
    val elevGain: Float = 0f,
    val altMax: Float? = null,
    val hardBrakes: Int = 0,
    val hardAccels: Int = 0,
    val smoothness: Int = 0,
    val stopCount: Int = 0,
    val stopMs: Long = 0,
    val nightShare: Float = 0f,
    val bandsMs: List<Long>? = null,
    val cruising: Float? = null,
    val fuel: Double? = null,
    val circuity: Double? = null,
    val twistiness: Double? = null,
)

/** A saved segment: its name and two ends. */
class SavedRoad(val id: Long, val name: String, val points: DoubleArray)

/** Everything an answer may use. Routes and map lookups are only fetched when a question needs them. */
class AskData(
    val trips: List<AskTrip>,
    val places: List<NamedPlace>,
    val segments: List<SavedRoad>,
    val today: LocalDate,
    val zone: ZoneId,
    val f: Formatter,
    /** The unit of fuel ("L", "kg"…) when the OBD adapter is on; null otherwise. */
    val fuelUnit: String?,
    /** Map lookups are allowed (the "Look up place names" setting). */
    val lookup: Boolean,
    val tracks: suspend () -> List<TripTrack>,
    /** Searches the map near the drives; null when the search failed (offline). */
    val search: suspend (name: String, box: DoubleArray?) -> List<MapHit>?,
)

class Fact(val label: String, val value: String, val tripId: Long? = null)

class Bar(val label: String, val value: Double, val text: String)

/** One answer card. */
class Answer(
    val title: String,
    val headline: String? = null,
    val sub: String? = null,
    val facts: List<Fact> = emptyList(),
    val note: String? = null,
    val tripIds: List<Long> = emptyList(),
    val bars: List<Bar> = emptyList(),
    val map: Boolean = false,
    /** A segment the answer is about (aLat, aLon, bLat, bLon), to open or save. */
    val segment: DoubleArray? = null,
    val segmentName: String? = null,
    /** Questions to tap: "Did you mean" or examples. */
    val suggestions: List<String> = emptyList(),
    val understood: Boolean = true,
)

/** Works out answers from the trips. Every figure comes from the stored data; nothing is guessed. */
class AskEngine(private val d: AskData) {
    private val f get() = d.f
    private var tracksCache: List<TripTrack>? = null
    private suspend fun tracks() = tracksCache ?: d.tracks().also { tracksCache = it }

    /** Names this phone knows, for [AskParser]. */
    fun known(): List<KnownName> {
        val out = ArrayList<KnownName>()
        d.places.forEach { out += KnownName(it.name, KnownName.Kind.PLACE, it.lat, it.lon, it.radiusM) }
        d.segments.forEach { out += KnownName(it.name, KnownName.Kind.SEGMENT, points = it.points) }
        d.trips.flatMap { it.tags }.distinct().forEach { out += KnownName(it, KnownName.Kind.TAG) }
        val seen = HashSet<String>(out.map { AskParser.normal(it.name) })
        for (t in d.trips.sortedByDescending { it.start }) {
            for ((name, lat, lon) in listOf(Triple(t.endPlace, t.endLat, t.endLon), Triple(t.startPlace, t.startLat, t.startLon))) {
                val n = name?.substringBefore(", ")?.trim()?.takeIf { it.length >= 3 } ?: continue
                if (seen.add(AskParser.normal(n))) out += KnownName(n, KnownName.Kind.AREA, lat, lon, AREA_M)
            }
        }
        return out
    }

    suspend fun answer(text: String): Answer {
        val q = AskParser.parse(text, d.today, known())
        if (d.trips.isEmpty()) return Answer("Ask", "No drives yet", understood = true)
        val a = runCatching { route(q) }.getOrElse { e ->
            if (e is kotlinx.coroutines.CancellationException) throw e
            Answer(q.text, "Couldn't work that out", note = "Try asking another way.", suggestions = examples(), understood = false)
        }
        if (q.alternatives.isEmpty() || !a.understood) return a
        val more = q.alternatives.mapNotNull { rephrase(it, q) }.filter { !it.equals(q.text, ignoreCase = true) }
        return if (more.isEmpty()) a else Answer(a.title, a.headline, a.sub, a.facts, a.note, a.tripIds, a.bars, a.map, a.segment, a.segmentName, more, true)
    }

    // ---------------------------------------------------------------- places

    private sealed class Target(val name: String) {
        class Spot(name: String, val lat: Double, val lon: Double, val radiusM: Double, val area: String?, val note: String?) : Target(name)
        class Road(name: String, val points: DoubleArray, val note: String?) : Target(name)
    }

    private class Miss(text: String) : Exception(text)

    private suspend fun resolve(ref: PlaceRef): Target {
        ref.known?.let { k ->
            return when (k.kind) {
                KnownName.Kind.PLACE -> Target.Spot(k.name, k.lat, k.lon, maxOf(k.radiusM, PLACE_MIN_M), null, null)
                KnownName.Kind.SEGMENT -> Target.Road(k.name, k.points!!, null)
                KnownName.Kind.AREA -> Target.Spot(k.name, k.lat, k.lon, AREA_M, k.name, null)
                KnownName.Kind.TAG -> throw Miss("“${k.name}” is a tag, not a place.")
            }
        }
        val text = ref.text
        val pretty = text.split(' ').joinToString(" ") { w -> w.replaceFirstChar { it.titlecase() } }
        // Part of a name Hejje knows, e.g. "silk board" for the segment "Silk Board flyover".
        val n = AskParser.normal(text)
        if (n.length >= 5) known().firstOrNull { k -> k.kind != KnownName.Kind.TAG && AskParser.normal(k.name).contains(n) }?.let { return resolve(PlaceRef(it.name, it, ref.role)) }
        if (text in AskParser.GENERIC) throw Miss("No saved place called $pretty yet. Name it from a trip that ends there.")
        if (!d.lookup) throw Miss("“$pretty” isn't a saved place. Turn on Look up place names in Settings to find places on the map.")
        val hits = d.search(text, box()) ?: throw Miss("Couldn't reach the map to look up “$pretty”. Check the internet connection.")
        if (hits.isEmpty()) throw Miss("Couldn't find “$pretty” on the map near your drives.")
        val roads = hits.filter { it.road }
        val wantsRoad = ref.role == Role.ON || ROAD_WORDS.any { it in text.split(' ') }
        if (roads.isNotEmpty() && (wantsRoad || hits.first().road)) {
            val name = roads.first().name
            val seg = RoadMatch.segment(roads.flatMap { it.lines }, tracks()) ?: throw Miss("None of your drives used $name.")
            val note = if (text.split(' ').any { it in setOf("flyover", "bridge", "decker", "elevated", "overpass") }) FLYOVER_NOTE else null
            return Target.Road(name, seg.points, note)
        }
        val hit = hits.first()
        val radius = hit.sizeM.coerceIn(SPOT_MIN_M, 15_000.0)
        val near = Stretches.snap(hit.lat, hit.lon, tracks(), radius + 3_000) ?: throw Miss("You haven't driven near ${hit.name}.")
        val away = Geo.distance(hit.lat, hit.lon, near.first, near.second)
        val note = if (away > radius) "Nearest you've been: ${f.distance(away)} from ${hit.name}." else null
        return if (away > radius) Target.Spot(hit.name, near.first, near.second, SPOT_MIN_M, null, note)
        else Target.Spot(hit.name, hit.lat, hit.lon, radius, null, null)
    }

    /** The area of all drives, a little wider: (west, north, east, south), to keep map lookups near them. */
    private fun box(): DoubleArray? {
        val lats = d.trips.flatMap { listOf(it.startLat, it.endLat) }.filter { it != 0.0 }
        val lons = d.trips.flatMap { listOf(it.startLon, it.endLon) }.filter { it != 0.0 }
        if (lats.isEmpty()) return null
        return doubleArrayOf(lons.min() - 0.3, lats.max() + 0.3, lons.max() + 0.3, lats.min() - 0.3)
    }

    /** A trip ends at a place: within its circle, or for an area name, a trip whose end has that name. */
    private fun endsAt(t: AskTrip, s: Target.Spot) = at(t.endLat, t.endLon, t.endPlace, s)

    private fun startsAt(t: AskTrip, s: Target.Spot) = at(t.startLat, t.startLon, t.startPlace, s)

    private fun at(lat: Double, lon: Double, place: String?, s: Target.Spot): Boolean {
        val d = Geo.distance(lat, lon, s.lat, s.lon)
        if (s.area == null) return d <= s.radiusM
        // Areas next to each other are close together: go by the name when the trip has one.
        return place?.substringBefore(", ")?.trim()?.equals(s.area, true) ?: (d <= AREA_NEAR_M)
    }

    // ---------------------------------------------------------------- dates

    private fun day(ms: Long) = Insights.dayOf(ms, d.zone)
    private fun hour(ms: Long) = Instant.ofEpochMilli(ms).atZone(d.zone).hour

    private fun allTime() = DateSpan(LocalDate.of(2000, 1, 1), d.today, "All time")

    /** The dates asked about, or [default]. */
    private fun span(q: Query, default: DateSpan = allTime()) = q.dates.spans.firstOrNull() ?: default

    private fun thisWeek() = DateSpan(Insights.weekStart(d.today), d.today, "This week")

    private fun inScope(t: AskTrip, q: Query, s: DateSpan): Boolean {
        if (day(t.start) !in s) return false
        q.dates.daypart?.let { if (hour(t.start) !in it) return false }
        q.dates.weekends?.let { w -> val dow = day(t.start).dayOfWeek; if ((dow == DayOfWeek.SATURDAY || dow == DayOfWeek.SUNDAY) != w) return false }
        if (q.tags.isNotEmpty() && t.tags.none { tag -> q.tags.any { it.equals(tag, true) } }) return false
        return true
    }

    private fun scopeLabel(q: Query, s: DateSpan): String {
        val parts = ArrayList<String>()
        parts += s.label
        q.dates.weekends?.let { parts += if (it) "weekends" else "weekdays" }
        q.dates.daypart?.let { parts += it.label }
        if (q.tags.isNotEmpty()) parts += q.tags.joinToString(", ")
        return parts.joinToString(" · ")
    }

    private fun dateText(ms: Long): String {
        val dd = day(ms)
        val dow = dd.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)
        val mon = dd.month.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)
        return when (dd) {
            d.today -> "Today"
            d.today.minusDays(1) -> "Yesterday"
            else -> "$dow ${dd.dayOfMonth} $mon" + if (dd.year != d.today.year) " ${dd.year}" else ""
        }
    }

    /** "today", "yesterday" or "on Sat 12 Oct". */
    private fun onDay(ms: Long) = dateText(ms).let { if (it == "Today" || it == "Yesterday") it.lowercase() else "on $it" }

    private fun clock(ms: Long) = f.time(ms, d.zone)
    private fun clockOfMinutes(min: Int) = String.format(Locale.US, "%02d:%02d", (min / 60) % 24, min % 60)
    private fun hourText(h: Int) = String.format(Locale.US, "%02d:00", h)

    private fun ago(ms: Long): String {
        val days = d.today.toEpochDay() - day(ms).toEpochDay()
        return when {
            days == 0L -> "today"
            days == 1L -> "yesterday"
            days < 60 -> "$days days ago"
            days < 730 -> "${days / 30} months ago"
            else -> "${days / 365} years ago"
        }
    }

    private fun tripName(t: AskTrip): String {
        val end = placeName(t.endLat, t.endLon) ?: t.endPlace?.substringBefore(", ")
        val start = placeName(t.startLat, t.startLon) ?: t.startPlace?.substringBefore(", ")
        return when {
            start != null && end != null && start != end -> "$start → $end"
            end != null -> "To $end"
            else -> dateText(t.start)
        }
    }

    private fun placeName(lat: Double, lon: Double) = com.canis.hejje.domain.Places.placeAt(lat, lon, d.places)?.name

    private fun count(n: Int, one: String, many: String = one + "s") = "$n " + if (n == 1) one else many

    // ---------------------------------------------------------------- questions

    private suspend fun route(q: Query): Answer = try {
        when (q.intent) {
            AskIntent.BEST_TIME -> bestTime(q)
            AskIntent.ROAD_TIME -> onRoad(q)
            AskIntent.NEAR_TIME -> nearPlace(q)
            AskIntent.TOTAL -> total(q)
            AskIntent.LAST_VISIT -> lastVisit(q)
            AskIntent.TRIPS -> trips(q, map = false)
            AskIntent.MAP -> trips(q, map = true)
            AskIntent.LONGEST, AskIntent.TOP_SPEED, AskIntent.HIGHEST, AskIntent.SMOOTHEST -> record(q)
            AskIntent.STREAK -> streak(q)
            AskIntent.DEPARTURE -> departure(q)
            AskIntent.BUSIEST_DAY -> busiestDay(q)
            AskIntent.MOST_VISITED -> mostVisited(q)
            AskIntent.NEW_PLACES -> newPlaces(q)
            AskIntent.FARTHEST -> farthest(q)
            AskIntent.PARKED -> parked()
            AskIntent.COMPARE -> compare(q)
            AskIntent.HARD -> hard(q)
            AskIntent.FUEL -> fuel(q)
            AskIntent.STOPS -> stops(q)
            AskIntent.MILESTONE -> milestone(q)
            AskIntent.SUMMARY -> summary(q)
            AskIntent.CHART -> chart(q)
            AskIntent.UNKNOWN -> notUnderstood(q)
        }
    } catch (m: Miss) {
        Answer(q.text, m.message, suggestions = examples(), understood = true)
    }

    private fun notUnderstood(q: Query) = Answer(
        q.text, "I'm not sure what you're asking", sub = "Ask about distances, times, places, roads or trips.", suggestions = examples(), understood = false,
    )

    /** Example questions with this phone's own place names. */
    fun examples(): List<String> {
        val places = d.places.map { it.name }
        val home = places.firstOrNull { it.equals("home", true) } ?: places.firstOrNull()
        val other = places.firstOrNull { it != home }
        val area = d.trips.sortedByDescending { it.start }.firstNotNullOfOrNull { t -> t.endPlace?.substringBefore(", ")?.takeIf { it != home } }
        val out = ArrayList<String>()
        if (home != null && other != null) out += "Best time from $home to $other"
        d.segments.firstOrNull()?.let { out += "Time on ${it.name} this week" }
        out += "How far did I drive last month"
        if (area != null) out += "When did I last go to $area"
        out += "Summarise last week"
        out += "Longest trip this year"
        return out.take(5)
    }

    /** A plain question for another reading of [q], for "Did you mean". */
    private fun rephrase(intent: AskIntent, q: Query): String? {
        val s = q.dates.spans.firstOrNull()?.label?.lowercase()?.let { " $it" } ?: ""
        val p = q.places.firstOrNull()?.text
        return when (intent) {
            AskIntent.BEST_TIME -> if (q.from != null && q.to != null) "Best time from ${q.from!!.text} to ${q.to!!.text}" else null
            AskIntent.ROAD_TIME -> p?.let { "Time on $it$s" }
            AskIntent.NEAR_TIME -> p?.let { "Time around $it$s" }
            AskIntent.TOTAL -> "How far did I drive$s"
            AskIntent.LAST_VISIT -> p?.let { "When did I last go to $it" }
            AskIntent.TRIPS -> p?.let { "Trips to $it$s" } ?: "Trips$s"
            AskIntent.MAP -> "Drives$s on a map"
            AskIntent.LONGEST -> "Longest trip$s"
            AskIntent.TOP_SPEED -> "Top speed$s"
            AskIntent.SUMMARY -> "Summarise$s".let { if (s.isEmpty()) "Summarise this week" else it }
            AskIntent.COMPARE -> "Compare this month with last month"
            AskIntent.CHART -> "Distance per month"
            AskIntent.HARD -> "Hard braking$s"
            AskIntent.STOPS -> "Stops$s"
            AskIntent.DEPARTURE -> p?.let { "When do I usually leave for $it" } ?: "When do I usually leave"
            else -> null
        }
    }

    private suspend fun bestTime(q: Query): Answer {
        val fromRef = q.from ?: q.places.getOrNull(0)
        val toRef = q.to?.takeIf { it !== fromRef } ?: q.places.getOrNull(1)
        if (fromRef == null || toRef == null) {
            // A tag such as Commute: its trips' usual time.
            if (q.tags.isNotEmpty()) return tagTimes(q)
            return onRoad(q)
        }
        val a = resolve(fromRef)
        val b = resolve(toRef)
        val s = span(q)
        val passes: List<StretchPass>
        var segment: DoubleArray? = null
        if (a is Target.Spot && b is Target.Spot) {
            val trips = d.trips.filter { inScope(it, q, s) && startsAt(it, a) && endsAt(it, b) }
            val byTrip = tracks().associateBy { it.tripId }
            val whole = trips.mapNotNull { t -> byTrip[t.id]?.let { Stretches.slice(it, t.start, t.end) } }
            passes = whole.ifEmpty {
                // Drives that passed both on the way somewhere else.
                val pa = Stretches.snap(a.lat, a.lon, tracks(), minOf(a.radiusM, 1_500.0))
                val pb = Stretches.snap(b.lat, b.lon, tracks(), minOf(b.radiusM, 1_500.0))
                if (pa == null || pb == null) emptyList()
                else Stretches.find(pa.first, pa.second, pb.first, pb.second, tracks()).filter { p -> d.trips.firstOrNull { it.id == p.tripId }?.let { inScope(it, q, s) } == true }
                    .also { segment = doubleArrayOf(pa.first, pa.second, pb.first, pb.second) }
            }
        } else {
            val pa = point(a, start = true)
            val pb = point(b, start = false)
            segment = doubleArrayOf(pa.first, pa.second, pb.first, pb.second)
            passes = Stretches.find(pa.first, pa.second, pb.first, pb.second, tracks()).filter { p -> d.trips.firstOrNull { it.id == p.tripId }?.let { inScope(it, q, s) } == true }
        }
        val title = "${a.name} → ${b.name}" + if (s.label != "All time") " · ${scopeLabel(q, s)}" else ""
        val summary = Stretches.summarize(passes, d.zone)
            ?: throw Miss("No drives from ${a.name} to ${b.name}" + if (s.label != "All time") " ${s.label.lowercase()}." else " yet.")
        val fastest = summary.fastest
        val seg = segment ?: doubleArrayOf(fastest.lat.first(), fastest.lon.first(), fastest.lat.last(), fastest.lon.last()).takeIf { fastest.lat.isNotEmpty() }
        val facts = ArrayList<Fact>()
        facts += Fact("Fastest", f.duration(fastest.durationMs) + " · " + dateText(fastest.start) + " " + clock(fastest.start), fastest.tripId)
        facts += Fact("Slowest", f.duration(summary.slowest.durationMs) + " · " + dateText(summary.slowest.start), summary.slowest.tripId)
        facts += Fact("Drives", summary.passes.size.toString())
        facts += Fact("Distance", f.distance(summary.distanceM))
        summary.bestHour?.let { (h, ms) -> facts += Fact("Best time to leave", "Around ${hourText(h)} · ${f.duration(ms)}") }
        summary.worstHour?.let { (h, ms) -> facts += Fact("Worst time to leave", "Around ${hourText(h)} · ${f.duration(ms)}") }
        // Is it getting faster? Usual time per month, when there are several months.
        val months = summary.passes.groupBy { day(it.start).withDayOfMonth(1) }.toSortedMap()
        val bars = if (months.size >= 3) months.entries.toList().takeLast(6).map { (m, list) ->
            val ms = list.map { it.durationMs }.sorted()[list.size / 2]
            Bar(m.month.getDisplayName(TextStyle.SHORT, Locale.ENGLISH), ms / 60_000.0, f.duration(ms))
        } else emptyList()
        val notes = listOfNotNull((a as? Target.Spot)?.note, (b as? Target.Spot)?.note, (a as? Target.Road)?.note, (b as? Target.Road)?.note)
        return Answer(
            title, f.duration(summary.typicalMs), "usually", facts, notes.joinToString(" ").ifEmpty { null },
            summary.passes.take(MAX_TRIPS).map { it.tripId }.distinct(), bars, segment = seg, segmentName = "${a.name} → ${b.name}",
        )
    }

    private fun point(t: Target, start: Boolean): Pair<Double, Double> = when (t) {
        is Target.Spot -> t.lat to t.lon
        is Target.Road -> if (start) t.points[0] to t.points[1] else t.points[2] to t.points[3]
    }

    private fun tagTimes(q: Query): Answer {
        val s = span(q)
        val trips = d.trips.filter { inScope(it, q, s) }
        if (trips.isEmpty()) throw Miss("No ${q.tags.joinToString()} trips ${s.label.lowercase()}.")
        val durations = trips.map { it.end - it.start }.sorted()
        val fastest = trips.minBy { it.end - it.start }
        return Answer(
            "${q.tags.joinToString()} · ${s.label}", f.duration(durations[durations.size / 2]), "usually",
            listOf(
                Fact("Fastest", f.duration(fastest.end - fastest.start) + " · " + dateText(fastest.start), fastest.id),
                Fact("Trips", trips.size.toString()),
                Fact("Distance", f.distance(trips.sumOf { it.distanceM })),
            ),
            tripIds = trips.sortedByDescending { it.start }.take(MAX_TRIPS).map { it.id },
        )
    }

    private suspend fun onRoad(q: Query): Answer {
        val ref = q.places.firstOrNull() ?: return notUnderstood(q)
        val target = resolve(ref)
        if (target is Target.Spot) return nearPlace(q, target)
        val road = target as Target.Road
        val p = road.points
        val s = span(q)
        val forward = Stretches.find(p[0], p[1], p[2], p[3], tracks())
        val back = Stretches.find(p[2], p[3], p[0], p[1], tracks())
        val all = (forward + back)
        if (all.isEmpty()) throw Miss("None of your drives used ${road.name}.")
        val tripOf = d.trips.associateBy { it.id }
        val inSpan = all.filter { pass -> tripOf[pass.tripId]?.let { inScope(it, q, s) } == true && day(pass.start) in s }
        val usual = Stretches.summarize(all, d.zone)!!
        val facts = ArrayList<Fact>()
        val title = road.name + " · " + scopeLabel(q, s)
        val (headline, sub) = if (inSpan.isEmpty()) "Not driven" to (s.label.lowercase().replaceFirstChar { it.uppercase() }.let { "$it: no drives on it" })
        else f.duration(inSpan.sumOf { it.durationMs }) to count(inSpan.size, "drive")
        if (inSpan.size > 1) inSpan.sortedBy { it.start }.forEach { facts += Fact(dateText(it.start) + " " + clock(it.start), f.duration(it.durationMs), it.tripId) }
        else inSpan.firstOrNull()?.let { facts += Fact("When", dateText(it.start) + " " + clock(it.start), it.tripId) }
        facts += Fact("Usually", f.duration(usual.typicalMs) + " · ${count(all.size, "drive")}")
        facts += Fact("Fastest", f.duration(usual.fastest.durationMs) + " · " + dateText(usual.fastest.start), usual.fastest.tripId)
        facts += Fact("Length", f.distance(usual.distanceM))
        if (forward.isNotEmpty() && back.isNotEmpty()) facts += Fact("Each way", "${forward.size} one way · ${back.size} the other")
        val seg = if (back.size > forward.size) doubleArrayOf(p[2], p[3], p[0], p[1]) else p
        return Answer(
            title, headline, sub, facts.take(10), road.note, inSpan.map { it.tripId }.distinct(), segment = seg, segmentName = road.name,
        )
    }

    private suspend fun nearPlace(q: Query, given: Target.Spot? = null): Answer {
        val ref = q.places.firstOrNull() ?: return notUnderstood(q)
        val target = given ?: resolve(ref)
        if (target is Target.Road) return onRoad(q)
        val spot = target as Target.Spot
        val radius = if (spot.area != null) spot.radiusM else minOf(spot.radiusM, NEAR_MAX_M)
        val s = span(q)
        val byTrip = tracks().associateBy { it.tripId }
        val visits = ArrayList<Pair<AskTrip, Long>>()
        for (t in d.trips) {
            if (!inScope(t, q, s)) continue
            val track = byTrip[t.id] ?: continue
            val ms = timeWithin(track, spot.lat, spot.lon, radius)
            if (ms > 0) visits += t to ms
        }
        val title = spot.name + " · " + scopeLabel(q, s)
        if (visits.isEmpty()) throw Miss("No driving around ${spot.name}" + if (s.label != "All time") " ${s.label.lowercase()}." else ".")
        val total = visits.sumOf { it.second }
        val longest = visits.maxBy { it.second }
        val facts = ArrayList<Fact>()
        facts += Fact("Drives", visits.size.toString())
        facts += Fact("Longest", f.duration(longest.second) + " · " + dateText(longest.first.start), longest.first.id)
        if (visits.size > 1) facts += Fact("Usually", f.duration(visits.map { it.second }.sorted()[visits.size / 2]))
        val note = listOfNotNull(spot.note, "Driving time within ${f.distance(radius)} of it.").joinToString(" ")
        return Answer(title, f.duration(total), "driving around it", facts, note, visits.sortedByDescending { it.first.start }.take(MAX_TRIPS).map { it.first.id })
    }

    /** Driving time (ms) of [track] within [radius] of a point, along its route line. */
    private fun timeWithin(track: TripTrack, lat: Double, lon: Double, radius: Double): Long {
        var ms = 0L
        for (s in track.segments) {
            val r = s.data.route
            for (e in 0 until r.size - 1) {
                val inA = Geo.distance(r.lat[e], r.lon[e], lat, lon) <= radius
                val inB = Geo.distance(r.lat[e + 1], r.lon[e + 1], lat, lon) <= radius
                if (inA && inB) ms += (r.t[e + 1] - r.t[e]) * 1000L
                else if (inA || inB) ms += (r.t[e + 1] - r.t[e]) * 500L
            }
        }
        return ms
    }

    private suspend fun spotFilter(q: Query): Pair<(AskTrip) -> Boolean, String?> {
        val ref = q.places.firstOrNull() ?: return ({ _: AskTrip -> true } to null)
        return when (val t = resolve(ref)) {
            is Target.Spot -> when (ref.role) {
                Role.FROM -> ({ x: AskTrip -> startsAt(x, t) } to "From ${t.name}")
                Role.AT, Role.ON -> ({ x: AskTrip -> startsAt(x, t) || endsAt(x, t) } to t.name)
                else -> ({ x: AskTrip -> endsAt(x, t) } to "To ${t.name}")
            }
            is Target.Road -> {
                val p = t.points
                val ids = (Stretches.find(p[0], p[1], p[2], p[3], tracks()) + Stretches.find(p[2], p[3], p[0], p[1], tracks())).map { it.tripId }.toSet()
                ({ x: AskTrip -> x.id in ids } to "On ${t.name}")
            }
        }
    }

    private suspend fun total(q: Query): Answer {
        val s = span(q)
        val (where, whereLabel) = spotFilter(q)
        val trips = d.trips.filter { inScope(it, q, s) && where(it) }
        val title = listOfNotNull(whereLabel, scopeLabel(q, s)).joinToString(" · ")
        if (trips.isEmpty()) throw Miss("No drives" + (whereLabel?.let { " ${it.replaceFirstChar { c -> c.lowercase() }}" } ?: "") + " " + s.label.lowercase().let { if (it == "all time") "yet" else it } + ".")
        val dist = trips.sumOf { it.distanceM }
        val moving = trips.sumOf { it.movingMs }
        val ids = trips.sortedByDescending { it.start }.take(MAX_TRIPS).map { it.id }
        val basics = listOf(Fact("Trips", trips.size.toString()), Fact("Distance", f.distance(dist)), Fact("Driving time", f.duration(moving)))
        return when (q.metric) {
            Metric.DISTANCE -> Answer(title, f.distance(dist), count(trips.size, "trip"), listOf(
                Fact("Driving time", f.duration(moving)), Fact("Per trip", f.distance(dist / trips.size)),
                trips.maxBy { it.distanceM }.let { Fact("Longest", f.distance(it.distanceM) + " · " + dateText(it.start), it.id) },
            ), tripIds = ids)
            Metric.TRIPS -> Answer(title, trips.size.toString(), if (trips.size == 1) "trip" else "trips", basics.drop(1), tripIds = ids)
            Metric.TIME -> Answer(title, f.duration(moving), "driving", listOf(
                Fact("On the road", f.duration(trips.sumOf { it.end - it.start })), Fact("Standing still", f.duration(trips.sumOf { it.idleMs })),
            ) + basics.take(2), tripIds = ids)
            Metric.IDLE -> {
                val idle = trips.sumOf { it.idleMs }
                val worst = trips.maxBy { it.idleMs }
                Answer(title, f.duration(idle), "standing still with the engine on", listOf(
                    Fact("Share of driving", "${(idle * 100.0 / (moving + idle).coerceAtLeast(1)).roundToInt()} %"),
                    Fact("Most in one trip", f.duration(worst.idleMs) + " · " + dateText(worst.start), worst.id),
                    Fact("Crawling, ${f.band(0)} ${f.speedUnit}", f.duration(trips.mapNotNull { it.bandsMs?.firstOrNull() }.sum())),
                ) + basics.take(1), tripIds = ids)
            }
            Metric.CLIMB -> {
                val top = trips.maxBy { it.elevGain }
                Answer(title, f.height(trips.sumOf { it.elevGain.toDouble() }.toFloat()), "climbed", listOf(
                    Fact("Most in one trip", f.height(top.elevGain) + " · " + dateText(top.start), top.id),
                    trips.filter { it.altMax != null }.maxByOrNull { it.altMax!! }?.let { Fact("Highest point", f.height(it.altMax!!), it.id) },
                ).filterNotNull() + basics.take(1), tripIds = ids)
            }
            Metric.AVG_SPEED -> {
                val avg = if (moving > 0) (dist / (moving / 1000.0)).toFloat() else 0f
                val cruising = trips.mapNotNull { it.cruising }.filter { !it.isNaN() }.sorted().let { if (it.isEmpty()) null else it[it.size / 2] }
                Answer(title, f.speed(avg), "average while moving", listOfNotNull(
                    cruising?.let { Fact("Cruising speed", f.speed(it)) },
                    trips.maxBy { it.maxSpeed }.let { Fact("Top speed", f.speed(it.maxSpeed) + " · " + dateText(it.start), it.id) },
                ) + basics.take(2), tripIds = ids)
            }
            Metric.ABOVE_SPEED -> {
                val asked = q.number ?: 90
                val kmh = if (f.miles) asked * 1.609344 else asked.toDouble()
                val limits = StatsCalculator.BANDS_KMH
                // The bands above the nearest band limit.
                val k = limits.indices.minBy { abs(limits[it] - kmh) }
                val ms = trips.sumOf { t -> t.bandsMs?.drop(k + 1)?.sum() ?: 0L }
                val shown = if (f.miles) (limits[k] / 1.609344).roundToInt() else limits[k]
                val note = if (abs(limits[k] - kmh) > 1) "Speeds are kept in bands of ${limits[0]} km/h, so this is time above ${limits[k]} km/h." else null
                Answer(title, f.duration(ms), "above $shown ${f.speedUnit}", listOf(
                    Fact("Share of driving", "${(ms * 100.0 / moving.coerceAtLeast(1)).roundToInt()} %"),
                ) + basics.take(2), note, ids)
            }
            Metric.NIGHT -> {
                val night = trips.filter { it.nightShare >= 0.5f }
                Answer(title, night.size.toString(), if (night.size == 1) "drive mostly after dark" else "drives mostly after dark", listOf(
                    Fact("Distance at night", f.distance(trips.sumOf { it.distanceM * it.nightShare })),
                    Fact("Share of driving", "${(trips.sumOf { it.movingMs * it.nightShare.toDouble() } * 100 / moving.coerceAtLeast(1)).roundToInt()} %"),
                ), tripIds = night.sortedByDescending { it.start }.take(MAX_TRIPS).map { it.id })
            }
        }
    }

    private suspend fun lastVisit(q: Query): Answer {
        val ref = q.places.firstOrNull() ?: return notUnderstood(q)
        val target = resolve(ref)
        val s = span(q)
        val name = target.name
        val trip: AskTrip?
        var passed = false
        when (target) {
            is Target.Spot -> {
                trip = d.trips.filter { inScope(it, q, s) && endsAt(it, target) }.maxByOrNull { it.start }
                    ?: run {
                        val byTrip = tracks().associateBy { it.tripId }
                        d.trips.filter { inScope(it, q, s) }.sortedByDescending { it.start }.firstOrNull { t ->
                            byTrip[t.id]?.let { Stretches.timeNear(it, target.lat, target.lon, minOf(target.radiusM, NEAR_MAX_M)) } != null
                        }?.also { passed = true }
                    }
            }
            is Target.Road -> {
                val p = target.points
                val passes = Stretches.find(p[0], p[1], p[2], p[3], tracks()) + Stretches.find(p[2], p[3], p[0], p[1], tracks())
                val ids = passes.map { it.tripId }.toSet()
                trip = d.trips.filter { it.id in ids && inScope(it, q, s) }.maxByOrNull { it.start }
                passed = true
            }
        }
        if (trip == null) throw Miss("You haven't driven to $name" + if (s.label != "All time") " ${s.label.lowercase()}." else " yet.")
        val visits = when (target) {
            is Target.Spot -> d.trips.count { inScope(it, q, s) && endsAt(it, target) }
            else -> 0
        }
        val facts = ArrayList<Fact>()
        facts += Fact("Trip", tripName(trip) + " · " + f.distance(trip.distanceM), trip.id)
        facts += Fact("Time", clock(trip.start) + " – " + clock(trip.end))
        if (visits > 1) facts += Fact("Trips there", visits.toString() + if (s.label != "All time") " · ${s.label.lowercase()}" else "")
        return Answer(
            name, dateText(trip.start), listOfNotNull(if (passed) "drove past" else null, ago(trip.start).takeIf { it != "today" && it != "yesterday" }).joinToString(" · ").ifEmpty { null }, facts,
            (target as? Target.Spot)?.note ?: (target as? Target.Road)?.note, listOf(trip.id),
        )
    }

    private suspend fun trips(q: Query, map: Boolean): Answer {
        val s = span(q, if (map && q.places.isEmpty() && q.tags.isEmpty()) DateSpan(d.today.withDayOfMonth(1), d.today, "This month") else allTime())
        val (where, whereLabel) = spotFilter(q)
        val trips = d.trips.filter { inScope(it, q, s) && where(it) }.sortedByDescending { it.start }
        val title = listOfNotNull(whereLabel, scopeLabel(q, s)).joinToString(" · ")
        if (trips.isEmpty()) throw Miss("No drives" + (whereLabel?.let { " ${it.replaceFirstChar { c -> c.lowercase() }}" } ?: "") + " " + s.label.lowercase().let { if (it == "all time") "yet" else it } + ".")
        return Answer(
            title, count(trips.size, "trip"), f.distance(trips.sumOf { it.distanceM }) + " · " + f.duration(trips.sumOf { it.movingMs }),
            tripIds = trips.take(if (map) MAX_MAP else MAX_TRIPS).map { it.id }, map = map,
            note = if (map && trips.size > MAX_MAP) "Showing the latest $MAX_MAP." else null,
        )
    }

    private fun record(q: Query): Answer {
        val s = span(q)
        val trips = d.trips.filter { inScope(it, q, s) }
        val title = scopeLabel(q, s)
        if (trips.isEmpty()) throw Miss("No drives ${s.label.lowercase()}.")
        val (label, trip, value) = when (q.intent) {
            AskIntent.LONGEST -> trips.maxBy { it.distanceM }.let { Triple("Longest trip", it, f.distance(it.distanceM)) }
            AskIntent.TOP_SPEED -> trips.maxBy { it.maxSpeed }.let { Triple("Top speed", it, f.speed(it.maxSpeed)) }
            AskIntent.HIGHEST -> trips.filter { it.altMax != null }.maxByOrNull { it.altMax!! }?.let { Triple("Highest point", it, f.height(it.altMax!!)) }
                ?: throw Miss("No heights recorded ${s.label.lowercase()}.")
            else -> trips.filter { it.distanceM >= 2_000 && it.smoothness > 0 }.maxByOrNull { it.smoothness }?.let { Triple("Smoothest trip", it, "${it.smoothness} / 100") }
                ?: throw Miss("No trips long enough to score ${s.label.lowercase()}.")
        }
        val facts = ArrayList<Fact>()
        facts += Fact("Trip", tripName(trip), trip.id)
        facts += Fact("When", dateText(trip.start) + " " + clock(trip.start))
        if (q.intent != AskIntent.LONGEST) facts += Fact("Distance", f.distance(trip.distanceM))
        facts += Fact("Driving time", f.duration(trip.movingMs))
        return Answer("$label · $title", value, null, facts, tripIds = listOf(trip.id))
    }

    private fun streak(q: Query): Answer {
        val s = span(q)
        val summaries = d.trips.filter { inScope(it, q, s) }.map { summary(it) }
        if (summaries.isEmpty()) throw Miss("No drives ${s.label.lowercase()}.")
        val p = Periods.compute(summaries, Period(PeriodKind.ALL, s.from, s.to, 0), d.today, d.zone)
        return Answer(
            "Longest streak · ${scopeLabel(q, s)}", count(p.longestStreak, "day"), "in a row with a drive",
            if (p.currentStreak > 0 && d.today in s) listOf(Fact("Current streak", count(p.currentStreak, "day"))) else emptyList(),
        )
    }

    private suspend fun departure(q: Query): Answer {
        val s = span(q)
        val (where, whereLabel) = spotFilter(q)
        val trips = d.trips.filter { inScope(it, q, s) && where(it) }
        if (trips.isEmpty()) throw Miss("No drives" + (whereLabel?.let { " ${it.replaceFirstChar { c -> c.lowercase() }}" } ?: "") + " to look at.")
        val minutes = trips.map { Instant.ofEpochMilli(it.start).atZone(d.zone).let { z -> z.hour * 60 + z.minute } }.sorted()
        val title = listOfNotNull(whereLabel?.let { "Leaving · $it" } ?: "When you leave", scopeLabel(q, s)).joinToString(" · ")
        // Mornings and evenings both matter: the two busiest hours.
        val byHour = minutes.groupBy { it / 60 }.entries.sortedByDescending { it.value.size }
        val facts = ArrayList<Fact>()
        byHour.take(3).forEach { (h, list) -> facts += Fact("${hourText(h)}–${hourText((h + 1) % 24)}", count(list.size, "trip")) }
        facts += Fact("Earliest", clockOfMinutes(minutes.first()))
        facts += Fact("Latest", clockOfMinutes(minutes.last()))
        val head = if (whereLabel != null) "Around " + clockOfMinutes(minutes[minutes.size / 2]) else "Around " + hourText(byHour.first().key)
        return Answer(title, head, "usually · ${count(trips.size, "trip")}", facts)
    }

    private fun busiestDay(q: Query): Answer {
        val s = span(q)
        val trips = d.trips.filter { inScope(it, q, s) }
        if (trips.isEmpty()) throw Miss("No drives ${s.label.lowercase()}.")
        val byDay = DayOfWeek.entries.associateWith { dow -> trips.filter { day(it.start).dayOfWeek == dow } }
        val top = byDay.maxBy { it.value.sumOf { t -> t.distanceM } }
        val total = trips.sumOf { it.distanceM }.coerceAtLeast(1.0)
        val bars = byDay.map { (dow, list) ->
            val m = list.sumOf { it.distanceM }
            Bar(dow.getDisplayName(TextStyle.SHORT, Locale.ENGLISH), m, f.distance(m))
        }
        return Answer(
            "Busiest day · ${scopeLabel(q, s)}", top.key.getDisplayName(TextStyle.FULL, Locale.ENGLISH),
            "${(top.value.sumOf { it.distanceM } * 100 / total).roundToInt()} % of your distance · ${count(top.value.size, "trip")}",
            bars = bars,
        )
    }

    private fun endName(t: AskTrip) = placeName(t.endLat, t.endLon) ?: t.endPlace?.substringBefore(", ")

    private fun mostVisited(q: Query): Answer {
        val s = span(q)
        val trips = d.trips.filter { inScope(it, q, s) }
        val groups = trips.groupBy { endName(it) }.filterKeys { it != null }.entries.sortedByDescending { it.value.size }
        if (groups.isEmpty()) throw Miss("No named places ${s.label.lowercase()} yet.")
        val top = groups.first()
        return Answer(
            "Most visited · ${scopeLabel(q, s)}", top.key, count(top.value.size, "trip") + " ended there",
            bars = groups.take(6).map { (name, list) -> Bar(name!!, list.size.toDouble(), list.size.toString()) },
            tripIds = top.value.sortedByDescending { it.start }.take(MAX_TRIPS).map { it.id },
        )
    }

    private fun newPlaces(q: Query): Answer {
        val s = span(q, DateSpan(d.today.withDayOfMonth(1), d.today, "This month"))
        val before = d.trips.filter { day(it.start) < s.from }.flatMap { listOfNotNull(endName(it), placeName(it.startLat, it.startLon) ?: it.startPlace?.substringBefore(", ")) }.toSet()
        val fresh = d.trips.filter { inScope(it, q, s) }.sortedBy { it.start }.mapNotNull { t -> endName(t)?.takeIf { it !in before }?.let { it to t } }.distinctBy { it.first }
        if (fresh.isEmpty()) throw Miss("No new places ${s.label.lowercase()}.")
        return Answer(
            "New places · ${scopeLabel(q, s)}", fresh.size.toString(), if (fresh.size == 1) "new place" else "new places",
            fresh.take(8).map { (name, t) -> Fact(name, dateText(t.start), t.id) },
        )
    }

    private fun home(): NamedPlace? = d.places.firstOrNull { it.icon == "home" } ?: d.places.firstOrNull { it.name.equals("home", true) }

    private fun farthest(q: Query): Answer {
        val s = span(q)
        val h = home() ?: throw Miss("Save your Home place first: name it from a trip that ends there.")
        val trips = d.trips.filter { inScope(it, q, s) }
        if (trips.isEmpty()) throw Miss("No drives ${s.label.lowercase()}.")
        val t = trips.maxBy { maxOf(Geo.distance(h.lat, h.lon, it.endLat, it.endLon), Geo.distance(h.lat, h.lon, it.startLat, it.startLon)) }
        val farEnd = Geo.distance(h.lat, h.lon, t.endLat, t.endLon) >= Geo.distance(h.lat, h.lon, t.startLat, t.startLon)
        val m = if (farEnd) Geo.distance(h.lat, h.lon, t.endLat, t.endLon) else Geo.distance(h.lat, h.lon, t.startLat, t.startLon)
        val name = if (farEnd) endName(t) else (placeName(t.startLat, t.startLon) ?: t.startPlace?.substringBefore(", "))
        return Answer(
            "Farthest from ${h.name} · ${scopeLabel(q, s)}", f.distance(m), listOfNotNull(name, "in a straight line").joinToString(" · "),
            listOf(Fact("Trip", tripName(t) + " · " + dateText(t.start), t.id)), tripIds = listOf(t.id),
        )
    }

    private fun parked(): Answer {
        val t = d.trips.maxBy { it.end }
        val name = endName(t)
        return Answer(
            "Where you parked", name ?: "At the end of your last trip", "since ${clock(t.end)} · ${dateText(t.end)}",
            listOf(Fact("Last trip", tripName(t), t.id)), tripIds = listOf(t.id), map = true,
        )
    }

    private fun compare(q: Query): Answer {
        val spans = q.dates.spans
        val (a, b) = when {
            spans.size >= 2 -> spans[0] to spans[1]
            spans.size == 1 -> spans[0] to previous(spans[0])
            else -> DateSpan(d.today.withDayOfMonth(1), d.today, "This month") to previous(DateSpan(d.today.withDayOfMonth(1), d.today, "This month"))
        }
        val ta = d.trips.filter { inScope(it, q, a) }
        val tb = d.trips.filter { inScope(it, q, b) }
        fun change(x: Double, y: Double) = when {
            y <= 0 && x <= 0 -> "same"
            y <= 0 -> "new"
            else -> ((x - y) * 100 / y).roundToInt().let { if (it > 0) "+$it %" else if (it < 0) "$it %" else "same" }
        }
        val da = ta.sumOf { it.distanceM }
        val db = tb.sumOf { it.distanceM }
        return Answer(
            "${a.label} vs ${b.label.replaceFirstChar { it.lowercase() }}", f.distance(da), "vs ${f.distance(db)} · ${change(da, db)}",
            listOf(
                Fact("Trips", "${ta.size} vs ${tb.size}"),
                Fact("Driving time", "${f.duration(ta.sumOf { it.movingMs })} vs ${f.duration(tb.sumOf { it.movingMs })}"),
                Fact("Standing still", "${f.duration(ta.sumOf { it.idleMs })} vs ${f.duration(tb.sumOf { it.idleMs })}"),
                Fact("Hard braking", "${ta.sumOf { it.hardBrakes }} vs ${tb.sumOf { it.hardBrakes }}"),
            ),
            note = if (a.to == d.today && b.days >= a.days) "${b.label} counted up to the same day." else null,
            bars = listOf(Bar(a.label, da, f.distance(da)), Bar(b.label, db, f.distance(db))),
        )
    }

    /** The same stretch of the period before [s]: last month up to the same day while this month is running. */
    private fun previous(s: DateSpan): DateSpan {
        val len = s.days
        val calendarMonth = s.from.dayOfMonth == 1 && (s.to == s.from.plusMonths(1).minusDays(1) || s.to == d.today)
        if (calendarMonth && s.days <= 31) {
            val from = s.from.minusMonths(1)
            val to = minOf(from.plusDays(len - 1), from.plusMonths(1).minusDays(1))
            val full = to == from.plusMonths(1).minusDays(1)
            return DateSpan(from, to, from.month.getDisplayName(TextStyle.FULL, Locale.ENGLISH) + if (full) "" else " (same days)")
        }
        val from = s.from.minusDays(len)
        return DateSpan(from, s.from.minusDays(1), when (s.label) { "This week" -> "Last week"; "Today" -> "Yesterday"; else -> "The ${len} days before" })
    }

    private fun hard(q: Query): Answer {
        val s = span(q)
        val trips = d.trips.filter { inScope(it, q, s) }
        if (trips.isEmpty()) throw Miss("No drives ${s.label.lowercase()}.")
        val brakes = trips.sumOf { it.hardBrakes }
        val accels = trips.sumOf { it.hardAccels }
        val km = trips.sumOf { it.distanceM } / (if (f.miles) 1609.344 else 1000.0)
        val worst = trips.maxBy { it.hardBrakes + it.hardAccels }
        val facts = ArrayList<Fact>()
        facts += Fact("Hard acceleration", accels.toString())
        if (km >= 10) facts += Fact("Per 100 ${f.distanceUnit}", String.format(Locale.US, "%.1f", (brakes + accels) * 100 / km))
        if (worst.hardBrakes + worst.hardAccels > 0) facts += Fact("Most in one trip", "${worst.hardBrakes + worst.hardAccels} · " + dateText(worst.start), worst.id)
        return Answer("Hard braking · ${scopeLabel(q, s)}", brakes.toString(), if (brakes == 1) "hard brake" else "hard brakes", facts,
            note = "Open a trip to see each one on its map and chart.", tripIds = trips.filter { it.hardBrakes + it.hardAccels > 0 }.sortedByDescending { it.hardBrakes + it.hardAccels }.take(MAX_TRIPS).map { it.id })
    }

    private fun fuel(q: Query): Answer {
        val s = span(q)
        val trips = d.trips.filter { inScope(it, q, s) && (it.fuel ?: 0.0) > 0 }
        val unit = d.fuelUnit ?: "L"
        if (trips.isEmpty()) throw Miss("No trips with fuel figures ${s.label.lowercase()}. They come from the OBD adapter.")
        val used = trips.sumOf { it.fuel!! }
        val dist = trips.sumOf { it.distanceM }
        val per = dist / 1000 / used
        val best = trips.filter { it.distanceM >= 2_000 }.maxByOrNull { it.distanceM / 1000 / it.fuel!! }
        return Answer(
            "Fuel · ${scopeLabel(q, s)}", String.format(Locale.US, "%.1f km/%s", per, unit), "on average",
            listOfNotNull(
                Fact("Fuel used", String.format(Locale.US, "%.1f %s", used, unit)),
                Fact("Trips with fuel figures", "${trips.size} · ${f.distance(dist)}"),
                best?.let { Fact("Best trip", String.format(Locale.US, "%.1f km/%s", it.distanceM / 1000 / it.fuel!!, unit) + " · " + dateText(it.start), it.id) },
            ),
            note = "Estimated from the car's own data.", tripIds = trips.sortedByDescending { it.start }.take(MAX_TRIPS).map { it.id },
        )
    }

    private fun stops(q: Query): Answer {
        val s = span(q)
        val trips = d.trips.filter { inScope(it, q, s) }
        if (trips.isEmpty()) throw Miss("No drives ${s.label.lowercase()}.")
        val n = trips.sumOf { it.stopCount }
        val most = trips.maxBy { it.stopMs }
        return Answer(
            "Stops · ${scopeLabel(q, s)}", n.toString(), (if (n == 1) "stop" else "stops") + " of 15 min or more",
            listOfNotNull(
                Fact("Time stopped", f.duration(trips.sumOf { it.stopMs })),
                if (most.stopMs > 0) Fact("Most in one trip", f.duration(most.stopMs) + " · " + dateText(most.start), most.id) else null,
            ),
            tripIds = trips.filter { it.stopCount > 0 }.sortedByDescending { it.stopMs }.take(MAX_TRIPS).map { it.id },
        )
    }

    private fun milestone(q: Query): Answer {
        val unitM = if (f.miles) 1609.344 else 1000.0
        val total = d.trips.sumOf { it.distanceM }
        val recent = d.trips.filter { day(it.start) > d.today.minusDays(90) }.sumOf { it.distanceM } / 90.0
        val goal = q.number?.takeIf { it * unitM > total }?.let { it * unitM }
            ?: (((total / unitM) / 1000).toInt() + 1) * 1000 * unitM
        val facts = ArrayList<Fact>()
        facts += Fact("Trips", d.trips.size.toString())
        facts += Fact("Driving time", f.duration(d.trips.sumOf { it.movingMs }))
        facts += Fact("Since", dateText(d.trips.minOf { it.start }))
        if (recent > 0) {
            val days = ((goal - total) / recent).roundToLong()
            facts += Fact("${f.distance(goal)} reached", "Around " + d.today.plusDays(days).let { "${it.dayOfMonth} ${it.month.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)} ${it.year}" } + " · in ${count(days.toInt(), "day")}")
        }
        return Answer("All time", f.distance(total), "driven in total", facts, note = if (recent > 0) "At your pace of the last 90 days: ${f.distance(recent * 7)} a week." else null)
    }

    private fun summary(it: AskTrip) = TripSummary(
        it.id, it.start, it.end, it.distanceM, it.movingMs, it.maxSpeed, endName(it), it.tags, it.circuity, it.twistiness,
        it.altMax, it.nightShare, it.idleMs, it.bandsMs, it.cruising, it.hardBrakes + it.hardAccels,
    )

    private fun summary(q: Query): Answer {
        val s = span(q, thisWeek())
        val trips = d.trips.filter { inScope(it, q, s) }
        val title = "Summary · ${scopeLabel(q, s)}"
        if (trips.isEmpty()) return Answer(title, "No drives", null)
        val p = Periods.compute(trips.map { summary(it) }, Period(PeriodKind.ALL, s.from, s.to, 0), d.today, d.zone)
        val prev = previous(s)
        val before = d.trips.filter { inScope(it, q, prev) }.sumOf { it.distanceM }
        val dist = trips.sumOf { it.distanceM }
        val lines = ArrayList<String>()
        lines += "You drove ${f.distance(dist)} in ${count(trips.size, "trip")}, ${f.duration(trips.sumOf { it.movingMs })} at the wheel" +
            if (before > 0) ", " + ((dist - before) * 100 / before).roundToInt().let { if (it >= 0) "$it % more than" else "${-it} % less than" } + " ${prev.label.replaceFirstChar { it.lowercase() }}." else "."
        p.longest?.let { l -> val t = trips.first { it.id == l.id }; lines += "Longest: ${f.distance(t.distanceM)}, ${tripName(t)}, ${onDay(t.start)}." }
        val idle = trips.sumOf { it.idleMs }
        if (idle >= 60_000) lines += "Standing still with the engine on: ${f.duration(idle)}."
        if (p.nightShare >= 0.05f) lines += "${(p.nightShare * 100).roundToInt()} % of the driving was at night."
        val hard = trips.sumOf { it.hardBrakes + it.hardAccels }
        lines += if (hard == 0) "No hard braking or acceleration." else "${count(hard, "hard brake or start", "hard brakes or starts")}."
        endNamesTop(trips)?.let { lines += "Most trips ended at $it." }
        return Answer(title, f.distance(dist), count(trips.size, "trip"), note = lines.joinToString(" "), tripIds = trips.sortedByDescending { it.start }.take(MAX_TRIPS).map { it.id })
    }

    private fun endNamesTop(trips: List<AskTrip>): String? =
        trips.groupBy { endName(it) }.filterKeys { it != null }.maxByOrNull { it.value.size }?.takeIf { it.value.size >= 2 }?.key

    private suspend fun chart(q: Query): Answer {
        if (q.places.size >= 2) return bestTime(q)
        if (q.tags.isNotEmpty() && q.metric == Metric.DISTANCE && q.text.contains("faster|slower|time|quicker".toRegex(RegexOption.IGNORE_CASE))) {
            val trips = d.trips.filter { t -> t.tags.any { tag -> q.tags.any { it.equals(tag, true) } } }
            val months = trips.groupBy { day(it.start).withDayOfMonth(1) }.toSortedMap().entries.toList().takeLast(6)
            if (months.isEmpty()) throw Miss("No ${q.tags.joinToString()} trips yet.")
            val bars = months.map { (m, l) -> val ms = l.map { it.end - it.start }.sorted()[l.size / 2]; Bar(m.month.getDisplayName(TextStyle.SHORT, Locale.ENGLISH), ms / 60_000.0, f.duration(ms)) }
            return Answer("${q.tags.joinToString()} · usual time per month", bars.last().text, if (months.last().key == d.today.withDayOfMonth(1)) "this month" else "latest month", bars = bars)
        }
        val s = q.dates.spans.firstOrNull()
        val weekly = q.text.contains("week", true) || (s != null && s.days <= 62)
        val trips = d.trips.filter { inScope(it, q, s ?: allTime()) }
        val bars: List<Bar>
        val title: String
        if (weekly) {
            val end = Insights.weekStart(s?.to ?: d.today)
            val weeks = (0 until (if (s != null) ((s.days + 6) / 7).toInt().coerceIn(1, 12) else 8)).map { end.minusWeeks(it.toLong()) }.reversed()
            bars = weeks.map { w ->
                val m = trips.filter { day(it.start) >= w && day(it.start) <= w.plusDays(6) }.sumOf { it.distanceM }
                Bar("${w.dayOfMonth} ${w.month.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)}", m, f.distance(m))
            }
            title = "Distance per week"
        } else {
            val end = (s?.to ?: d.today).withDayOfMonth(1)
            val n = if (s != null) ((s.days + 29) / 30).toInt().coerceIn(2, 12) else 6
            bars = (0 until n).map { end.minusMonths(it.toLong()) }.reversed().map { m ->
                val v = trips.filter { day(it.start).withDayOfMonth(1) == m }.sumOf { it.distanceM }
                Bar(m.month.getDisplayName(TextStyle.SHORT, Locale.ENGLISH), v, f.distance(v))
            }
            title = "Distance per month"
        }
        val avg = bars.map { it.value }.average()
        return Answer(title + (s?.let { " · ${it.label}" } ?: ""), f.distance(avg), if (weekly) "a week on average" else "a month on average", bars = bars)
    }

    companion object {
        /** Trips that start or end within this of an area's centre count as there. */
        const val AREA_M = 1_500.0
        const val PLACE_MIN_M = 150.0
        const val AREA_NEAR_M = 500.0
        const val SPOT_MIN_M = 300.0
        const val NEAR_MAX_M = 400.0
        const val MAX_TRIPS = 20
        const val MAX_MAP = 40
        val ROAD_WORDS = setOf("road", "rd", "flyover", "highway", "expressway", "bridge", "street", "st", "lane", "marg", "nh", "sh", "ring", "bypass", "elevated", "decker", "underpass", "overpass", "avenue", "main")
        const val FLYOVER_NOTE = "GPS can't tell a flyover from the road below it, so drives on either count."
    }
}
