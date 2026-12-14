package com.canis.hejje.domain.ask

import java.time.LocalDate

/** A name Hejje already knows: a saved place, a saved segment, a tag or an area trips started or ended in. */
class KnownName(
    val name: String,
    val kind: Kind,
    val lat: Double = 0.0,
    val lon: Double = 0.0,
    val radiusM: Double = 0.0,
    /** A segment's two ends: aLat, aLon, bLat, bLon. */
    val points: DoubleArray? = null,
) {
    enum class Kind { PLACE, SEGMENT, TAG, AREA }
}

/** How a place is used in the question: "from X", "to X", "on X" (a road) or "at X". */
enum class Role { FROM, TO, ON, AT, NONE }

/** A place named in the question: one Hejje knows, or [text] to look up on the map. */
class PlaceRef(val text: String, val known: KnownName?, val role: Role)

enum class AskIntent {
    BEST_TIME, ROAD_TIME, NEAR_TIME, TOTAL, LAST_VISIT, TRIPS,
    LONGEST, TOP_SPEED, HIGHEST, STREAK, SMOOTHEST,
    DEPARTURE, BUSIEST_DAY, MOST_VISITED, NEW_PLACES, FARTHEST, PARKED,
    COMPARE, HARD, FUEL, STOPS, MILESTONE, SUMMARY, CHART, MAP, UNKNOWN,
}

enum class Metric { DISTANCE, TIME, TRIPS, IDLE, CLIMB, AVG_SPEED, ABOVE_SPEED, NIGHT }

/** What a question asks, read by [AskParser]. */
class Query(
    val text: String,
    val intent: AskIntent,
    val metric: Metric = Metric.DISTANCE,
    val dates: DateWords = DateWords(emptyList(), null, null, emptyList()),
    val places: List<PlaceRef> = emptyList(),
    val tags: List<String> = emptyList(),
    /** A number in the question, e.g. 100 in "time above 100 km/h" or 10000 in "when will I reach 10,000 km". */
    val number: Int? = null,
    /** Other readings that scored almost as well, for "Did you mean". */
    val alternatives: List<AskIntent> = emptyList(),
) {
    val from: PlaceRef? get() = places.firstOrNull { it.role == Role.FROM }
    val to: PlaceRef? get() = places.firstOrNull { it.role == Role.TO }
}

/**
 * Reads a question in plain English without any AI: tidies the words, takes out the dates
 * ([AskDates]), finds the places (names Hejje knows, allowing small typos, or a name to look up on
 * the map), then picks the kind of question from its keywords and the places it names.
 */
object AskParser {
    /** Words that never name a place. */
    private val STOP = setOf(
        "a", "an", "the", "i", "im", "ive", "id", "me", "my", "mine", "we", "our", "you", "your", "it", "its", "is", "are", "was", "were",
        "be", "been", "am", "do", "does", "did", "done", "doing", "have", "has", "had", "can", "could", "would", "should", "will", "shall",
        "what", "whats", "when", "where", "which", "who", "how", "why", "whats", "that", "this", "these", "those", "there", "here",
        "and", "or", "but", "so", "of", "for", "with", "by", "about", "than", "then", "as", "if", "all", "any", "some", "much", "many",
        "please", "show", "tell", "give", "list", "find", "get", "see", "let", "know", "want", "need", "like", "just", "also", "only",
        "go", "went", "gone", "going", "goes", "drive", "drove", "driven", "driving", "drives", "trip", "trips", "ride", "rides", "travel",
        "travelled", "traveled", "spend", "spent", "spending", "take", "takes", "took", "taking", "time", "times", "long", "far", "total",
        "usually", "usual", "normally", "typical", "typically", "average", "avg", "mean", "most", "least", "more", "less", "best", "worst",
        "fastest", "quickest", "slowest", "fast", "quick", "slow", "longest", "shortest", "highest", "top", "max", "maximum", "speed",
        "km", "kms", "kilometres", "kilometers", "miles", "mile", "mi", "distance", "hours", "hour", "minutes", "mins", "min", "day", "days",
        "week", "weeks", "month", "months", "year", "years", "number", "count", "left", "leave", "leaving", "start", "started", "arrive",
        "reach", "reached", "get", "got", "last", "first", "latest", "recent", "recently", "ago", "since", "until", "till", "per", "each",
        "every", "via", "on", "at", "in", "to", "from", "near", "around", "between", "through", "along", "over", "past", "across", "into",
        "towards", "toward", "map", "chart", "graph", "trend", "summary", "summarise", "summarize", "recap", "overview", "compare",
        "vs", "versus", "compared", "stats", "statistics", "details", "data", "info", "kmh", "mph", "kmpl", "car", "parked", "park",
        "idle", "idling", "traffic", "stuck", "jam", "climb", "climbed", "elevation", "fuel", "petrol", "diesel", "mileage", "economy",
        "litres", "liters", "brake", "brakes", "braking", "hard", "harsh", "stop", "stops", "stopped", "streak", "smoothest", "smooth",
        "night", "visited", "visit", "visits", "place", "places", "new", "often", "busiest", "favourite", "favorite", "farthest",
        "furthest", "home", "milestone", "odometer", "getting", "faster", "slower", "better", "worse", "my", "up", "down", "out", "off",
        "much", "away", "lately", "now", "currently", "again", "spend", "inside", "within", "whole", "entire", "same", "other", "time",
        "how", "ever", "accelerations", "acceleration", "accelerate", "speeding", "above", "below", "under", "faster", "duration",
        "row", "point", "altitude", "biggest", "smallest", "cruising", "departure", "used", "use", "burn", "burned", "burnt", "breaks",
        "break", "hit", "cross", "monthly", "weekly", "daily", "consumption", "efficiency", "efficient", "hello", "hi", "hey", "thanks",
        "thank", "ok", "okay", "for", "head", "set", "show", "plot", "together", "altogether", "lifetime", "journey", "journeys",
    )

    /** Saved places people often mean by a common word; never looked up on the map. */
    val GENERIC = setOf("home", "work", "office", "school", "college", "gym", "house")

    private val PREP_ROLE = mapOf(
        "from" to Role.FROM, "to" to Role.TO, "towards" to Role.TO, "toward" to Role.TO, "till" to Role.TO, "until" to Role.TO, "reach" to Role.TO,
        "on" to Role.ON, "along" to Role.ON, "over" to Role.ON, "via" to Role.ON, "through" to Role.ON, "across" to Role.ON, "past" to Role.ON, "using" to Role.ON,
        "for" to Role.TO, "at" to Role.AT, "near" to Role.AT, "around" to Role.AT, "in" to Role.AT, "inside" to Role.AT, "visit" to Role.TO, "visited" to Role.TO,
    )

    /** Keyword patterns of each kind of question, with their weight. "*" ends a prefix; words of 5+ letters allow one typo. */
    private val RULES: List<Triple<AskIntent, Metric?, List<String>>> = listOf(
        Triple(AskIntent.BEST_TIME, null, listOf("best time", "fastest", "quickest", "shortest time", "best hour", "when should leave", "when to leave", "time to leave",
            "usually take", "how long take", "how long does", "how long it take", "usual time", "typical time", "worst time", "slowest", "commute time")),
        Triple(AskIntent.ROAD_TIME, null, listOf("how long on", "time on", "spend on", "spent on", "how long along", "time along", "how long over", "time over", "how long through")),
        Triple(AskIntent.NEAR_TIME, null, listOf("time around", "time near", "spend around", "spent around", "spend near", "spent near", "how long around", "how long near",
            "spend at", "spent at", "how long at", "time at", "time in", "spent in", "spend in")),
        Triple(AskIntent.TOTAL, Metric.DISTANCE, listOf("how far", "how much did drive", "how much have drive*", "how many km", "how many kms", "how many kilomet*", "how many miles", "distance", "kilomet*", "km", "kms", "miles")),
        Triple(AskIntent.TOTAL, Metric.TRIPS, listOf("how many trips", "how many drives", "how many times", "number of trips", "number of drives", "trip count", "how often")),
        Triple(AskIntent.TOTAL, Metric.TIME, listOf("how long did drive", "how much time", "how many hours", "time driving", "hours driving", "driving time", "time on road", "time behind wheel", "total time")),
        Triple(AskIntent.TOTAL, Metric.IDLE, listOf("idle", "idling", "stuck", "traffic", "standing still", "standstill", "jam")),
        Triple(AskIntent.TOTAL, Metric.CLIMB, listOf("climb*", "elevation gain", "uphill", "ascent", "how high did")),
        Triple(AskIntent.TOTAL, Metric.AVG_SPEED, listOf("average speed", "avg speed", "mean speed", "how fast on average", "usual speed", "cruising speed")),
        Triple(AskIntent.TOTAL, Metric.ABOVE_SPEED, listOf("above", "over", "faster than", "more than", "speeding")),
        Triple(AskIntent.TOTAL, Metric.NIGHT, listOf("night drive*", "drive at night", "drove at night", "driving at night", "night trips", "after dark")),
        Triple(AskIntent.LAST_VISIT, null, listOf("last time", "last go", "last went", "last visit*", "last drive", "last drove", "last been", "when did go", "when was",
            "when did visit", "when did drive", "when did i go", "most recent")),
        Triple(AskIntent.TRIPS, null, listOf("show trips", "show drives", "list trips", "list drives", "which trips", "which drives", "trips to", "drives to", "trips from",
            "drives from", "my trips", "my drives", "find trips", "~trips", "~drives")),
        Triple(AskIntent.LONGEST, null, listOf("longest trip", "longest drive", "longest ride", "biggest trip", "longest journey", "farthest trip", "~longest")),
        Triple(AskIntent.TOP_SPEED, null, listOf("top speed", "max speed", "maximum speed", "highest speed", "fastest speed", "fastest i drove", "fastest i went", "how fast did", "fastest ever")),
        Triple(AskIntent.HIGHEST, null, listOf("highest point", "highest place", "highest altitude", "highest elevation", "~highest", "altitude")),
        Triple(AskIntent.STREAK, null, listOf("streak", "days in a row", "in a row", "consecutive")),
        Triple(AskIntent.SMOOTHEST, null, listOf("smoothest", "smooth trip", "smooth drive", "best driven", "calmest")),
        Triple(AskIntent.DEPARTURE, null, listOf("usually leave", "when do leave", "what time leave", "what time do", "when do usually", "departure", "usually start",
            "what time start", "leave for", "leave home", "head out", "set off")),
        Triple(AskIntent.BUSIEST_DAY, null, listOf("which day", "what day", "busiest day", "day of week", "most driving day", "days do drive", "busiest")),
        Triple(AskIntent.MOST_VISITED, null, listOf("most visited", "visit most", "go most", "most often", "favourite place", "favorite place", "favourite places", "favorite places", "top places", "top place", "where do go",
            "where did go", "where have been", "places visited", "most frequent", "frequent")),
        Triple(AskIntent.NEW_PLACES, null, listOf("new places", "new place", "first time", "never been", "explored", "places new")),
        Triple(AskIntent.FARTHEST, null, listOf("farthest", "furthest", "far from home", "farthest from", "most distant")),
        Triple(AskIntent.PARKED, null, listOf("where parked", "where did park", "where is car", "where is my car", "parked", "parking", "where did leave car", "my car")),
        Triple(AskIntent.COMPARE, null, listOf("compare", "compared", "vs", "versus", "than last", "than previous", "difference", "more than", "less than", "against")),
        Triple(AskIntent.HARD, null, listOf("hard brak*", "brake", "brakes", "braking", "harsh", "hard accel*", "sudden", "jerky", "aggressive", "hard events", "accelerat*")),
        Triple(AskIntent.FUEL, null, listOf("fuel", "petrol", "diesel", "km/l", "kmpl", "mileage", "economy", "litre*", "liter*", "consumption", "efficiency")),
        Triple(AskIntent.STOPS, null, listOf("stop", "stops", "stopped", "longest stop", "breaks", "break", "halt*", "pauses")),
        Triple(AskIntent.MILESTONE, null, listOf("milestone", "odometer", "reach", "when will", "all together", "altogether", "lifetime", "so far in total", "in total ever")),
        Triple(AskIntent.SUMMARY, null, listOf("summary", "summari*", "summar*", "recap", "overview", "how was", "how did do", "report", "review")),
        Triple(AskIntent.CHART, null, listOf("per month", "per week", "each month", "each week", "by month", "by week", "monthly", "weekly", "chart", "graph", "trend",
            "getting faster", "getting slower", "getting better", "getting worse", "over time", "month by month", "week by week")),
        Triple(AskIntent.MAP, null, listOf("on a map", "on map", "map", "show me where", "plot")),
    )

    private val FILLERS = listOf(
        "on average", "in total", "in all", "so far", "per trip", "at all", "right now", "as of now", "kind of", "sort of",
    )

    fun tokens(text: String): List<String> {
        var s = text.lowercase()
            .replace("→", " to ").replace("->", " to ").replace("&", " and ")
            .replace("km/h", " kmh ").replace("km/l", " kmpl ").replace("kmph", " kmh ")
            .replace(Regex("(?<=\\d),(?=\\d{3})"), "")
            .replace(Regex("(?<=\\d)\\s*[–—-]\\s*(?=\\d)"), " - ")
            .replace(Regex("(?<=\\d)(k)\\b"), "000")
            .replace(Regex("(?<=\\d)(km|kms|mi)\\b"), " km")
            .replace(Regex("['’]s\\b"), "").replace("'", "").replace("’", "")
        s = s.replace(Regex("[^a-z0-9\\- ]"), " ").replace("-", " - ")
        return s.split(' ').filter { it.isNotBlank() }
    }

    fun parse(text: String, today: LocalDate, known: List<KnownName>): Query {
        var words = tokens(text)
        FILLERS.forEach { f ->
            val p = f.split(' ')
            var i = 0
            val out = ArrayList<String>()
            while (i < words.size) {
                if (i + p.size <= words.size && words.subList(i, i + p.size) == p) i += p.size else out += words[i++]
            }
            words = out
        }
        val dates = AskDates.read(words, today)
        val rest = dates.rest.filter { it != "-" }

        // Places Hejje knows, longest names first, anywhere in the question.
        val found = ArrayList<Pair<IntRange, KnownName>>()
        val byLength = known.sortedByDescending { normal(it.name).length }
        for (n in 4 downTo 1) {
            for (start in 0..rest.size - n) {
                val range = start until start + n
                if (found.any { it.first.first <= range.last && range.first <= it.first.last }) continue
                val phrase = rest.subList(start, start + n)
                if (phrase.all { it in STOP && it !in GENERIC } || phrase.first() in PREP_ROLE || phrase.last() in PREP_ROLE) continue
                val p = phrase.joinToString("")
                val hit = byLength.firstOrNull { k -> similar(p, normal(k.name)) } ?: continue
                found += range to hit
            }
        }
        found.sortBy { it.first.first }

        fun roleBefore(index: Int): Role {
            var k = index - 1
            while (k >= 0 && rest[k] in setOf("the", "my", "a")) k--
            val w = rest.getOrNull(k) ?: return Role.NONE
            if (w == "between") return Role.FROM
            if (w == "and" && rest.subList(0, k).contains("between")) return Role.TO
            return PREP_ROLE[w] ?: Role.NONE
        }

        val refs = ArrayList<Pair<Int, PlaceRef>>()
        val tags = ArrayList<String>()
        for ((range, k) in found) {
            if (k.kind == KnownName.Kind.TAG) { tags += k.name; continue }
            refs += range.first to PlaceRef(k.name, k, roleBefore(range.first))
        }
        // Names Hejje does not know: the words after a place word ("on", "to", "near"…) up to the next
        // non-place word, e.g. "on silk board double decker flyover".
        val used = BooleanArray(rest.size)
        found.forEach { (r, _) -> r.forEach { used[it] = true } }
        var i = 0
        while (i < rest.size) {
            val w = rest[i]
            if (!used[i] && (w in PREP_ROLE || w == "between" || (w == "and" && rest.subList(0, i).contains("between")))) {
                var j = i + 1
                while (j < rest.size && rest[j] in setOf("the", "my", "a")) j++
                val startName = j
                while (j < rest.size && !used[j] && rest[j] !in PREP_ROLE && rest[j] != "and" && rest[j] != "between" &&
                    (rest[j] !in STOP || rest[j] in GENERIC || (j > startName && rest[j] in setOf("road", "flyover", "bridge", "junction", "circle")))
                ) j++
                if (j > startName) {
                    val name = rest.subList(startName, j).joinToString(" ")
                    if (name.any { it.isLetter() } && name.length >= 3) {
                        refs += startName to PlaceRef(name, null, roleBefore(startName))
                        for (k in startName until j) used[k] = true
                    }
                }
                i = maxOf(i + 1, j)
            } else i++
        }
        refs.sortBy { it.first }
        var places = refs.map { it.second }

        // "X to Y" with both known: from and to.
        if (places.size == 2 && places[0].role in setOf(Role.NONE, Role.AT) && places[1].role in setOf(Role.TO, Role.NONE, Role.AT)) {
            places = listOf(PlaceRef(places[0].text, places[0].known, Role.FROM), PlaceRef(places[1].text, places[1].known, Role.TO))
        }
        // The kind of question, from the words left once places are taken out.
        val left = rest.filterIndexed { k, _ -> !used[k] || rest[k] in PREP_ROLE }
        val scores = HashMap<Pair<AskIntent, Metric?>, Int>()
        for ((intent, metric, patterns) in RULES) {
            var best = 0
            for (p in patterns) {
                val parts = p.split(' ')
                if (parts[0].startsWith("~")) { if (matches(left, listOf(parts[0].drop(1)))) best = maxOf(best, 1); continue }
                if (matches(left, parts)) best = maxOf(best, parts.size * 2 + if (parts.size == 1 && parts[0].length <= 3) 0 else 1)
            }
            if (best > 0) scores[intent to metric] = best
        }
        // A name with no place word before it, e.g. "silk board flyover today".
        if (places.isEmpty() && scores.isEmpty()) {
            val leftover = rest.withIndex().filter { (k, w) -> !used[k] && (w !in STOP || w in GENERIC) && w.any(Char::isLetter) && w.length >= 3 }.map { it.index }
            if (leftover.isNotEmpty()) {
                // The longest run of such words.
                var best = IntRange.EMPTY
                var s = leftover.first()
                var prev = s
                for (k in leftover.drop(1) + Int.MAX_VALUE) {
                    if (k != prev + 1) {
                        if (prev - s > best.last - best.first) best = s..prev
                        s = k
                    }
                    prev = k
                }
                if (best.isEmpty()) best = leftover.first()..leftover.first()
                val words = rest.subList(best.first, best.last + 1)
                // One unknown word on its own ("hello") is not a place; two words, a date or a road word make it one.
                if (words.size >= 2 || dates.spans.isNotEmpty() || words.any { it in GENERIC || it in AskEngine.ROAD_WORDS }) {
                    places = listOf(PlaceRef(words.joinToString(" "), null, Role.NONE))
                    for (k in best) used[k] = true
                }
            }
        }

        val number = rest.mapNotNull { it.toIntOrNull() }.firstOrNull { it >= 20 }

        val roads = places.count { it.role == Role.ON || it.known?.kind == KnownName.Kind.SEGMENT }
        fun bump(key: Pair<AskIntent, Metric?>, by: Int) { scores[key] = (scores[key] ?: 0) + by }
        // Context: what the places and numbers say.
        if (places.size >= 2 || (places.any { it.role == Role.FROM } && places.any { it.role == Role.TO })) {
            if (scores.keys.none { it.first in setOf(AskIntent.TOTAL, AskIntent.MAP, AskIntent.LAST_VISIT, AskIntent.DEPARTURE, AskIntent.CHART, AskIntent.HARD, AskIntent.FUEL) }) bump(AskIntent.BEST_TIME to null, 3)
            else bump(AskIntent.BEST_TIME to null, 1)
            scores.remove(AskIntent.ROAD_TIME to null); scores.remove(AskIntent.NEAR_TIME to null)
        } else if (places.size == 1) {
            scores.remove(AskIntent.BEST_TIME to null)?.let { if (roads > 0) bump(AskIntent.ROAD_TIME to null, it) }
            if (roads > 0 && (scores[AskIntent.NEAR_TIME to null] ?: 0) > 0) { bump(AskIntent.ROAD_TIME to null, scores.remove(AskIntent.NEAR_TIME to null)!!) }
            // "How much time … on X": time on that road or around that place.
            scores.remove(AskIntent.TOTAL to Metric.TIME)?.let { s ->
                val near = scores.remove(AskIntent.NEAR_TIME to null) ?: 0
                bump(if (roads > 0 || (scores[AskIntent.ROAD_TIME to null] ?: 0) > near) AskIntent.ROAD_TIME to null else AskIntent.NEAR_TIME to null, s + near)
            }
            scores.remove(AskIntent.SUMMARY to null)
        } else {
            scores.remove(AskIntent.BEST_TIME to null)?.let { s -> if (tags.isNotEmpty()) bump(AskIntent.BEST_TIME to null, s) }
            scores.remove(AskIntent.ROAD_TIME to null); scores.remove(AskIntent.NEAR_TIME to null)
        }
        // "Above"/"over" only means speed with a number of 20 or more.
        if (number == null || (rest.none { it in setOf("kmh", "mph", "speed", "speeding", "kph") } && number >= 200)) scores.remove(AskIntent.TOTAL to Metric.ABOVE_SPEED)
        if (number != null && number >= 200 && rest.none { it in setOf("kmh", "mph") }) bump(AskIntent.MILESTONE to null, if ("reach" in rest || "hit" in rest || "cross" in rest) 6 else 0)
        // "Longest stop" is about stops; "longest trip" a record.
        if ((scores[AskIntent.STOPS to null] ?: 0) > 0 && "longest" in rest) scores.remove(AskIntent.LONGEST to null)
        // A chart or map of anything wins over the thing itself.
        (scores[AskIntent.MAP to null])?.let { if (it > 0) bump(AskIntent.MAP to null, 4) }
        (scores[AskIntent.CHART to null])?.let { if (it > 0) bump(AskIntent.CHART to null, 3) }
        (scores[AskIntent.COMPARE to null])?.let { if (it > 0 || dates.spans.size >= 2) bump(AskIntent.COMPARE to null, 3) }
        if (dates.spans.size >= 2 && "and" in rest) bump(AskIntent.COMPARE to null, 4)
        (scores[AskIntent.SUMMARY to null])?.let { bump(AskIntent.SUMMARY to null, 2) }
        // Records and specific kinds beat plain totals.
        if (scores.keys.any { it.first in setOf(AskIntent.LONGEST, AskIntent.TOP_SPEED, AskIntent.HIGHEST, AskIntent.STREAK, AskIntent.SMOOTHEST, AskIntent.FARTHEST) }) {
            scores.remove(AskIntent.TOTAL to Metric.DISTANCE)
        }
        if ((scores[AskIntent.TOTAL to Metric.NIGHT] ?: 0) > 0) scores.remove(AskIntent.TOTAL to Metric.TRIPS)
        if (scores.keys.any { it.first == AskIntent.TOTAL && it.second != Metric.TRIPS } && (scores[AskIntent.TRIPS to null] ?: 0) <= 2) scores.remove(AskIntent.TRIPS to null)
        if (scores.keys.any { it.first == AskIntent.LAST_VISIT }) scores.remove(AskIntent.TRIPS to null)

        val ranked = scores.entries.sortedByDescending { it.value }
        val top = ranked.firstOrNull()
        val (intent, metric) = when {
            top != null -> top.key
            places.size >= 2 -> AskIntent.BEST_TIME to null
            places.size == 1 && roads > 0 -> AskIntent.ROAD_TIME to null
            places.size == 1 -> AskIntent.TRIPS to null
            tags.isNotEmpty() || dates.spans.isNotEmpty() -> AskIntent.SUMMARY to null
            else -> AskIntent.UNKNOWN to null
        }
        val alternatives = ranked.drop(1).filter { top != null && it.value >= top.value - 1 && it.key.first != intent }.map { it.key.first }.distinct().take(2)
        return Query(text.trim(), intent, metric ?: Metric.DISTANCE, dates, places, tags.distinct(), number, alternatives)
    }

    /** Letters and digits only, lower case: "Silk Board Flyover" → "silkboardflyover". */
    fun normal(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

    /** The same name, allowing small typos: none in short names, one in up to 7 letters, two in longer ones. */
    fun similar(a: String, b: String): Boolean {
        if (a == b) return true
        if (minOf(a.length, b.length) < 3 || maxOf(a.length, b.length) < 4) return false
        val allowed = if (maxOf(a.length, b.length) <= 7) 1 else 2
        if (kotlin.math.abs(a.length - b.length) > allowed) return false
        return distance(a, b) <= allowed
    }

    private fun matches(words: List<String>, parts: List<String>): Boolean {
        if (parts.size > words.size) return false
        // Pattern words in order, allowing up to two other words between them ("how long did it take").
        outer@ for (s in words.indices) {
            if (!word(words[s], parts[0])) continue
            var k = s
            // Two-word patterns must be side by side; longer ones may have up to two words between.
            val reach = if (parts.size == 2) 1 else 3
            for (p in parts.drop(1)) {
                var found = false
                for (j in k + 1..minOf(words.size - 1, k + reach)) if (word(words[j], p)) { k = j; found = true; break }
                if (!found) continue@outer
            }
            return true
        }
        return false
    }

    private fun word(w: String, p: String): Boolean = when {
        p.endsWith("*") -> w.startsWith(p.dropLast(1))
        w == p -> true
        // A typo of a keyword, but not another common word ("drive" is not "drives").
        p.length >= 5 && w.length >= 5 && w !in STOP -> distance(w, p) <= 1
        else -> false
    }

    /** Edits between two words, counting a swap of two letters as one. */
    fun distance(a: String, b: String): Int {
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
}
