package com.canis.hejje.domain.nav

/** Something to say while following a route. */
sealed class Prompt {
    /** "In 400 metres, turn left onto Hosur Road" ([metres] rounded for speaking). */
    class Soon(val m: Maneuver, val metres: Double) : Prompt()
    /** "Turn left onto Hosur Road". */
    class Now(val m: Maneuver) : Prompt()
    class OffRoute(val bearing: Double, val metres: Double) : Prompt()
    object BackOn : Prompt()
    object Arrived : Prompt()
}

/**
 * When to speak: each turn once early (how early depends on the speed) and once as it comes; when
 * leaving the route and getting back on it; and on arriving. Nothing twice.
 */
class Prompter {
    private val soonSaid = HashSet<Double>()
    private val nowSaid = HashSet<Double>()
    private var wasOff = false
    private var arrived = false

    fun next(p: Progress, speed: Float): Prompt? {
        if (arrived) return null
        if (p.arrived) { arrived = true; return Prompt.Arrived }
        if (p.offRoute != wasOff) {
            wasOff = p.offRoute
            return if (p.offRoute) Prompt.OffRoute(p.rejoinBearing, p.rejoinM) else Prompt.BackOn
        }
        if (p.offRoute) return null
        val m = p.next ?: return null
        if (m.turn == Turn.ARRIVE) return null
        val near = maxOf(25.0, speed * 4.0)
        val far = when {
            speed > 16f -> 800.0
            speed > 9f -> 400.0
            else -> 200.0
        }
        if (p.toNext <= near && nowSaid.add(m.s)) { soonSaid += m.s; return Prompt.Now(m) }
        if (p.toNext <= far && p.toNext > near + 60 && soonSaid.add(m.s)) return Prompt.Soon(m, speakable(p.toNext))
        return null
    }

    companion object {
        /** A distance as people say it: 50 m steps under a kilometre, then tenths. */
        fun speakable(m: Double): Double = if (m < 1000) maxOf(50.0, Math.round(m / 50.0) * 50.0) else Math.round(m / 100.0) * 100.0
    }
}
