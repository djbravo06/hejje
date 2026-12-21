package com.canis.hejje.auto

/** What the car screen's engine feels, each from a real reading (first match wins, see [EngineMood.decide]). */
internal enum class Mood {
    NO_ADAPTER, OFF, STARTING, CHECK, HOT, WHOA, COLD, REV, LUG, STRUGGLE, ACCEL, COAST, CALM, CRUISE, BORED, IDLE,
}

internal enum class Eyes { OPEN, WIDE, HALF, CLOSED, HAPPY, CONTENT, SQUEEZE, WORRIED, DETERMINED }
internal enum class Mouth { FLAT, SMALL, SMILE, SOFT, BIG, GRIN, GRIT, O, ROUND, WAVY, CHATTER, TONGUE }

/** A small sign in the top-right corner. Only Off, Bored, Cold, Hot, Check engine and No adapter have one. */
internal enum class Mark { NONE, CHECK, HEAT, FROST, ZZ, DOTS, UNPLUGGED }
internal enum class Tint { NONE, HOT, COLD }

/** How the whole engine moves, with one loop's length in seconds ([LURCH] plays once). */
internal enum class Move(val period: Float) {
    NONE(1f), BOB(1.2f), SHAKE(.14f), BUZZ(.07f), CATCH(.08f), SQUASH(.5f), FLOAT(2.4f), BREATHE(3f), JITTER(.16f),
    LUG(.35f), STRAIN(.3f), SHIVER(.12f), LURCH(.9f),
}

/** The face and motion drawn for a mood (Starting has four steps of its own). */
internal enum class Look(
    val eyes: Eyes, val mouth: Mouth, val move: Move,
    val mark: Mark = Mark.NONE, val tint: Tint = Tint.NONE, val grey: Boolean = false,
) {
    CHECK(Eyes.WORRIED, Mouth.WAVY, Move.JITTER, Mark.CHECK),
    HOT(Eyes.HALF, Mouth.TONGUE, Move.BOB, Mark.HEAT, Tint.HOT),
    COLD(Eyes.HALF, Mouth.CHATTER, Move.SHIVER, Mark.FROST, Tint.COLD),
    WHOA(Eyes.WIDE, Mouth.ROUND, Move.LURCH),
    REV(Eyes.WIDE, Mouth.O, Move.BUZZ),
    LUG(Eyes.WORRIED, Mouth.GRIT, Move.LUG),
    STRUGGLE(Eyes.SQUEEZE, Mouth.GRIT, Move.STRAIN),
    ACCEL(Eyes.DETERMINED, Mouth.GRIN, Move.SQUASH),
    COAST(Eyes.HAPPY, Mouth.BIG, Move.FLOAT),
    CALM(Eyes.CONTENT, Mouth.SOFT, Move.BREATHE),
    CRUISE(Eyes.OPEN, Mouth.SMILE, Move.BOB),
    BORED(Eyes.HALF, Mouth.FLAT, Move.BREATHE, Mark.DOTS),
    IDLE(Eyes.OPEN, Mouth.FLAT, Move.BOB),
    OFF(Eyes.CLOSED, Mouth.FLAT, Move.BREATHE, Mark.ZZ),
    NO_ADAPTER(Eyes.CLOSED, Mouth.FLAT, Move.NONE, Mark.UNPLUGGED, grey = true),

    /** Starting: the starter turns (eyes closed, then squeezed), it catches (wide), it settles. */
    CRANK_START(Eyes.CLOSED, Mouth.SMALL, Move.SHAKE),
    CRANKING(Eyes.SQUEEZE, Mouth.SMALL, Move.SHAKE),
    CAUGHT(Eyes.WIDE, Mouth.SMALL, Move.CATCH),
    SETTLING(Eyes.OPEN, Mouth.SMALL, Move.BOB),
    ;

    /** The open and half-open eyes blink now and then. */
    val blinks: Boolean get() = !grey && (eyes == Eyes.OPEN || eyes == Eyes.HALF)

    /** No fuel burns while the starter turns the engine. */
    val cranking: Boolean get() = this == CRANK_START || this == CRANKING
}

/**
 * The readings a mood is chosen from: rpm, throttle 0–100 % from closed to open (NaN when the car
 * does not report it; never estimated from the load, which [EngineMood.decide] reads on its own),
 * load %, coolant °C, speed km/h (NaN unknown), the check-engine lamp, the engine's highest RPM
 * (0 not set), and how fast the speed changes in km/h per second (NaN unknown; negative braking).
 */
internal data class MoodReadings(
    val rpm: Float, val throttle: Float, val load: Float, val coolant: Float, val speed: Float,
    val mil: Boolean = false, val maxRpm: Int = 0, val speedRate: Float = Float.NaN,
    /** Battery volts (NaN unknown): with no RPM reading, charging means the engine runs. */
    val volts: Float = Float.NaN,
)

/** How long, in seconds, the conditions that need time have held without a break. */
internal data class Held(val lug: Float = 0f, val struggle: Float = 0f, val steady: Float = 0f, val stopped: Float = 0f)

/**
 * Chooses the engine's mood from the readings and keeps it at least [HOLD] seconds, so the face
 * does not flicker. No adapter, Engine off and Starting change at once, and so does Hard braking
 * (a hard stop is over before a hold would end). Starting follows the real RPM: while it is under
 * [CAUGHT_RPM] the starter is turning; once over, the engine has caught and settles for [SETTLE]
 * seconds before the readings choose again.
 */
internal class EngineMood {
    var mood = Mood.NO_ADAPTER
        private set
    var look = Look.NO_ADAPTER
        private set

    /** When [look] last changed (the motion and blinking start from there). */
    var lookSince = 0f
        private set

    private var since = 0f
    private var crankAt = 0f
    private var caughtAt = Float.NaN

    // When each timed condition began (NaN: not holding now), and the speed Calm measures from.
    private var lugSince = Float.NaN
    private var struggleSince = Float.NaN
    private var steadySince = Float.NaN
    private var steadyFrom = Float.NaN
    private var stoppedSince = Float.NaN

    /** Moves on to [now] seconds with the latest readings (null while the adapter does not answer). */
    fun update(now: Float, r: MoodReadings?) {
        if (r == null || !on(r)) clearTimers() else track(now, r)
        val next = when {
            r == null -> set(Mood.NO_ADAPTER, now).let { Look.NO_ADAPTER }
            !on(r) -> set(Mood.OFF, now).let { Look.OFF }
            mood == Mood.OFF || mood == Mood.STARTING -> starting(now, r)
            else -> {
                val m = decide(r, held(now))
                if (m != mood && (mood == Mood.NO_ADAPTER || m == Mood.WHOA || now - since >= HOLD)) set(m, now)
                lookOf(mood)
            }
        }
        if (next != look) {
            look = next
            lookSince = now
        }
    }

    /** How long each timed condition has held at [now]. */
    fun held(now: Float): Held = Held(
        lug = age(now, lugSince), struggle = age(now, struggleSince), steady = age(now, steadySince), stopped = age(now, stoppedSince),
    )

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
        lugSince = Float.NaN
        struggleSince = Float.NaN
        steadySince = Float.NaN
        steadyFrom = Float.NaN
        stoppedSince = Float.NaN
    }

    private fun starting(now: Float, r: MoodReadings): Look {
        if (mood == Mood.OFF) {
            set(Mood.STARTING, now)
            crankAt = now
            caughtAt = Float.NaN
        }
        // Without an RPM reading the engine is only known once it already runs: caught at once.
        if (caughtAt.isNaN() && (r.rpm.isNaN() || r.rpm >= CAUGHT_RPM)) caughtAt = now
        if (caughtAt.isNaN()) return if (now - crankAt < CLOSED_EYES) Look.CRANK_START else Look.CRANKING
        val t = now - caughtAt
        return when {
            t < WIDE_EYES -> Look.CAUGHT
            t < SETTLE -> Look.SETTLING
            else -> {
                set(decide(r, held(now)), now)
                lookOf(mood)
            }
        }
    }

    private fun set(m: Mood, now: Float) {
        if (m != mood) {
            mood = m
            since = now
        }
    }

    companion object {
        const val HOLD = 2f
        const val RUNNING_RPM = 50f
        /** Battery volts at which the alternator is charging: the engine runs. */
        const val CHARGING_V = 13.5f

        /**
         * The engine runs: by its RPM, or for an adapter that does not report RPM, while the vehicle
         * moves or the battery is charging.
         */
        fun on(r: MoodReadings): Boolean = on(r.rpm, r.speed, r.volts)

        fun on(rpm: Float, speed: Float, volts: Float): Boolean =
            if (rpm.isNaN()) speed > MOVING || volts >= CHARGING_V else rpm >= RUNNING_RPM
        const val CAUGHT_RPM = 500f
        const val CLOSED_EYES = .6f
        const val WIDE_EYES = .8f
        const val SETTLE = 2f

        const val HOT_C = 105f
        const val COLD_C = 50f
        /** Revving high: this share of the engine's highest RPM (3,850 of the Tiago's 5,500). */
        const val REV_SHARE = .7f
        /** Faster than this (km/h) counts as moving; at or under it, stopped. */
        const val MOVING = 5f
        const val IDLE_RPM = 1000f
        /** Lugging: moving faster than this, under [LUG_RPM], load over [LUG_LOAD], for [LUG_SECONDS]. */
        const val LUG_SPEED = 10f
        const val LUG_RPM = 1400f
        const val LUG_LOAD = 70f
        const val LUG_SECONDS = 1f
        /** Working hard: the pedal past half way, or the engine at over three quarters of its load. */
        const val PUSH_THROTTLE = 50f
        const val PUSH_LOAD = 75f
        /** Struggling: working hard while the speed rises slower than [RISING] km/h per second, for [STRUGGLE_SECONDS]. */
        const val RISING = 1f
        const val STRUGGLE_SECONDS = 2f
        /** Accelerating: the speed rising this fast (km/h per second) with the pedal pressed. */
        const val ACCEL_RATE = 3f
        /** Hard braking: the speed falling this fast (km/h per second), about 0.35 g. */
        const val WHOA_RATE = 12f
        /** Calm: the speed within [CALM_BAND] km/h for [CALM_SECONDS], load under [CALM_LOAD]. */
        const val CALM_BAND = 3f
        const val CALM_SECONDS = 15f
        const val CALM_LOAD = 50f
        /** Bored: stopped (the car reports the speed) and idling for this long. */
        const val BORED_SECONDS = 60f
        const val COAST_RPM = 1300f

        /** The running mood for one set of readings and how long the timed conditions have held, first match wins. */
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

        /** A gear too high: moving, low RPM, high load. */
        fun lugging(r: MoodReadings) = r.speed > LUG_SPEED && r.rpm < LUG_RPM && r.load > LUG_LOAD

        /** Working hard (pedal or load) while moving, and the speed not rising (unknown counts as not). */
        fun struggling(r: MoodReadings) =
            r.speed > LUG_SPEED && (r.throttle > PUSH_THROTTLE || r.load > PUSH_LOAD) && r.speedRate < RISING

        /** The speed rising quickly with the pedal pressed, or rising at all with the pedal past half way. */
        fun accelerating(r: MoodReadings) =
            r.speedRate >= ACCEL_RATE && pressed(r) || r.throttle > PUSH_THROTTLE && r.speedRate >= RISING

        /** The pedal is down: a throttle reading over 10 %, or, without one, a load over 30 %. */
        private fun pressed(r: MoodReadings) = if (r.throttle.isNaN()) r.load > 30f else r.throttle > 10f

        /** Fuel cut: the pedal up, faster than idle, almost no load (without a throttle reading, the load alone). */
        fun coasting(r: MoodReadings) =
            r.rpm > COAST_RPM && (r.throttle < 2f && !(r.load >= 20f) || r.throttle.isNaN() && r.load < 20f)

        fun lookOf(m: Mood): Look = when (m) {
            Mood.NO_ADAPTER -> Look.NO_ADAPTER
            Mood.OFF -> Look.OFF
            Mood.STARTING -> Look.SETTLING
            Mood.CHECK -> Look.CHECK
            Mood.HOT -> Look.HOT
            Mood.WHOA -> Look.WHOA
            Mood.COLD -> Look.COLD
            Mood.REV -> Look.REV
            Mood.LUG -> Look.LUG
            Mood.STRUGGLE -> Look.STRUGGLE
            Mood.ACCEL -> Look.ACCEL
            Mood.COAST -> Look.COAST
            Mood.CALM -> Look.CALM
            Mood.CRUISE -> Look.CRUISE
            Mood.BORED -> Look.BORED
            Mood.IDLE -> Look.IDLE
        }

        private fun age(now: Float, since: Float) = if (since.isNaN()) 0f else now - since
        private fun Float.ifNaN(v: Float) = if (isNaN()) v else this
    }
}
