package com.canis.hejje.engine

/**
 * What the engine felt, each from a real reading (first match wins, see [EngineMood.decide]). The
 * same rules the engine lived by on the car screen until 1.35.0 (its art and motion rest in the
 * repository's graveyard); now it only remembers, on the trip page and in Insights.
 */
enum class Mood { OFF, CHECK, HOT, WHOA, COLD, REV, LUG, STRUGGLE, ACCEL, COAST, CALM, CRUISE, BORED, IDLE }

/**
 * The readings a mood is chosen from: rpm, throttle 0–100 % (NaN when the car does not report it),
 * load %, coolant °C, speed km/h (NaN unknown), the check-engine lamp, the engine's highest RPM (0
 * not set), how fast the speed changes in km/h per second (NaN unknown; negative braking) and the
 * battery volts (NaN unknown).
 */
data class MoodReadings(
    val rpm: Float, val throttle: Float, val load: Float, val coolant: Float, val speed: Float,
    val mil: Boolean = false, val maxRpm: Int = 0, val speedRate: Float = Float.NaN, val volts: Float = Float.NaN,
)

/** How long, in seconds, the conditions that need time have held without a break. */
data class Held(val lug: Float = 0f, val struggle: Float = 0f, val steady: Float = 0f, val stopped: Float = 0f)

/** Chooses the mood from the readings and keeps it at least [HOLD] seconds, as the face on the car screen did. */
class EngineMood {
    var mood = Mood.OFF
        private set

    private var since = 0f
    private var lugSince = Float.NaN
    private var struggleSince = Float.NaN
    private var steadySince = Float.NaN
    private var steadyFrom = Float.NaN
    private var stoppedSince = Float.NaN

    /** Moves on to [now] seconds with the latest readings. */
    fun update(now: Float, r: MoodReadings) {
        if (!on(r)) {
            clearTimers()
            set(Mood.OFF, now)
            return
        }
        track(now, r)
        val m = decide(r, held(now))
        if (m != mood && (mood == Mood.OFF || m == Mood.WHOA || now - since >= HOLD)) set(m, now)
    }

    fun held(now: Float): Held = Held(age(now, lugSince), age(now, struggleSince), age(now, steadySince), age(now, stoppedSince))

    private fun track(now: Float, r: MoodReadings) {
        lugSince = if (lugging(r)) lugSince.ifNaN(now) else Float.NaN
        struggleSince = if (struggling(r)) struggleSince.ifNaN(now) else Float.NaN
        stoppedSince = if (r.speed <= MOVING) stoppedSince.ifNaN(now) else Float.NaN
        if (r.speed > MOVING) {
            if (steadyFrom.isNaN() || kotlin.math.abs(r.speed - steadyFrom) > CALM_BAND) {
                steadyFrom = r.speed
                steadySince = now
            }
        } else {
            steadyFrom = Float.NaN
            steadySince = Float.NaN
        }
    }

    private fun clearTimers() {
        lugSince = Float.NaN; struggleSince = Float.NaN; steadySince = Float.NaN; steadyFrom = Float.NaN; stoppedSince = Float.NaN
    }

    private fun set(m: Mood, now: Float) {
        if (m != mood) { mood = m; since = now }
    }

    companion object {
        const val HOLD = 2f
        const val RUNNING_RPM = 50f
        const val CHARGING_V = 13.5f
        const val HOT_C = 105f
        const val COLD_C = 50f
        const val REV_SHARE = .7f
        const val MOVING = 5f
        const val IDLE_RPM = 1000f
        const val LUG_SPEED = 10f
        const val LUG_RPM = 1400f
        const val LUG_LOAD = 70f
        const val LUG_SECONDS = 1f
        const val PUSH_THROTTLE = 50f
        const val PUSH_LOAD = 75f
        const val RISING = 1f
        const val STRUGGLE_SECONDS = 2f
        const val ACCEL_RATE = 3f
        const val WHOA_RATE = 12f
        const val CALM_BAND = 3f
        const val CALM_SECONDS = 15f
        const val CALM_LOAD = 50f
        const val BORED_SECONDS = 60f
        const val COAST_RPM = 1300f

        /** The engine runs: by its RPM, or without an RPM reading, while moving or the battery charges. */
        fun on(r: MoodReadings): Boolean = if (r.rpm.isNaN()) r.speed > MOVING || r.volts >= CHARGING_V else r.rpm >= RUNNING_RPM

        fun decide(r: MoodReadings, h: Held = Held()): Mood = when {
            r.mil -> Mood.CHECK
            r.coolant > HOT_C -> Mood.HOT
            r.speedRate <= -WHOA_RATE -> Mood.WHOA
            r.coolant < COLD_C -> Mood.COLD
            r.maxRpm > 0 && r.rpm >= REV_SHARE * r.maxRpm -> Mood.REV
            lugging(r) && h.lug >= LUG_SECONDS -> Mood.LUG
            struggling(r) && h.struggle >= STRUGGLE_SECONDS -> Mood.STRUGGLE
            accelerating(r) -> Mood.ACCEL
            coasting(r) -> Mood.COAST
            r.speed > MOVING && !(r.load >= CALM_LOAD) && h.steady >= CALM_SECONDS -> Mood.CALM
            r.speed > MOVING -> Mood.CRUISE
            r.speed <= MOVING && r.rpm < IDLE_RPM && h.stopped >= BORED_SECONDS -> Mood.BORED
            else -> Mood.IDLE
        }

        fun lugging(r: MoodReadings) = r.speed > LUG_SPEED && r.rpm < LUG_RPM && r.load > LUG_LOAD

        fun struggling(r: MoodReadings) =
            r.speed > LUG_SPEED && (r.throttle > PUSH_THROTTLE || r.load > PUSH_LOAD) && r.speedRate < RISING

        fun accelerating(r: MoodReadings) =
            r.speedRate >= ACCEL_RATE && pressed(r) || r.throttle > PUSH_THROTTLE && r.speedRate >= RISING

        private fun pressed(r: MoodReadings) = if (r.throttle.isNaN()) r.load > 30f else r.throttle > 10f

        fun coasting(r: MoodReadings) =
            r.rpm > COAST_RPM && (r.throttle < 2f && !(r.load >= 20f) || r.throttle.isNaN() && r.load < 20f)

        private fun age(now: Float, since: Float) = if (since.isNaN()) 0f else now - since
        private fun Float.ifNaN(v: Float) = if (isNaN()) v else this
    }
}

/**
 * How the engine's moods are grouped on its graph. Hard braking is over in a moment and counts as
 * cruising; revving high, accelerating and struggling count as pushing.
 */
enum class Lane {
    CRUISING, CALM, PUSHING, LABOURING, IDLING, COLD, HOT, WARNING;

    companion object {
        fun of(m: Mood): Lane? = when (m) {
            Mood.OFF -> null
            Mood.CHECK -> WARNING
            Mood.HOT -> HOT
            Mood.COLD -> COLD
            Mood.REV, Mood.STRUGGLE, Mood.ACCEL -> PUSHING
            Mood.LUG -> LABOURING
            Mood.COAST, Mood.CRUISE, Mood.WHOA -> CRUISING
            Mood.CALM -> CALM
            Mood.BORED, Mood.IDLE -> IDLING
        }
    }
}
