package com.canis.hejje.auto

import com.canis.hejje.obd.ObdSample
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The car screen engine's moods: which reading picks which face, how long a face holds, and starting. */
class EngineMoodTest {
    private fun r(
        rpm: Float = 800f, throttle: Float = 0f, load: Float = 20f, coolant: Float = 90f, speed: Float = 0f,
        mil: Boolean = false, maxRpm: Int = 5500, rate: Float = Float.NaN,
    ) = MoodReadings(rpm, throttle, load, coolant, speed, mil, maxRpm, rate)

    private val held = Held(lug = 5f, struggle = 5f, steady = 30f, stopped = 90f)

    @Test fun eachReading_picksItsMood_firstMatchWins() {
        assertEquals(Mood.IDLE, EngineMood.decide(r()))
        assertEquals(Mood.CRUISE, EngineMood.decide(r(rpm = 2000f, throttle = 20f, load = 40f, speed = 60f)))
        assertEquals(Mood.COAST, EngineMood.decide(r(rpm = 1800f, throttle = 0f, load = 0f, speed = 60f)))
        // Pedal up but the engine still working: not a fuel cut.
        assertEquals(Mood.CRUISE, EngineMood.decide(r(rpm = 1800f, throttle = 0f, load = 35f, speed = 60f)))
        assertEquals(Mood.COLD, EngineMood.decide(r(rpm = 1100f, coolant = 30f)))
        assertEquals(Mood.HOT, EngineMood.decide(r(coolant = 108f)))
        // Stopped at 1,500 rpm (no Running any more): Idle.
        assertEquals(Mood.IDLE, EngineMood.decide(r(rpm = 1500f, throttle = 10f, speed = 0f)))
        // The check-engine lamp comes first, even when hot and revving.
        assertEquals(Mood.CHECK, EngineMood.decide(r(rpm = 5000f, coolant = 110f, mil = true)))
        assertEquals(Mood.HOT, EngineMood.decide(r(rpm = 5000f, coolant = 110f)))
    }

    @Test fun revvingHigh_isSeventyPercentOfHighestRpm_onlyWhenSet() {
        // 70 % of 5,500 is 3,850.
        assertEquals(Mood.REV, EngineMood.decide(r(rpm = 3850f, throttle = 30f, speed = 40f)))
        assertEquals(Mood.CRUISE, EngineMood.decide(r(rpm = 3840f, throttle = 30f, speed = 40f)))
        assertEquals(Mood.CRUISE, EngineMood.decide(r(rpm = 6000f, throttle = 30f, speed = 40f, maxRpm = 0)))
    }

    @Test fun hardBraking_twelveKmhPerSecond_beatsCold() {
        assertEquals(Mood.WHOA, EngineMood.decide(r(rpm = 1800f, speed = 40f, rate = -12f)))
        assertEquals(Mood.CRUISE, EngineMood.decide(r(rpm = 1800f, load = 30f, speed = 40f, rate = -11.9f)))
        assertEquals(Mood.WHOA, EngineMood.decide(r(rpm = 1800f, speed = 40f, coolant = 30f, rate = -15f)))
        assertEquals(Mood.HOT, EngineMood.decide(r(rpm = 1800f, speed = 40f, coolant = 110f, rate = -15f)))
    }

    @Test fun lugging_lowRpmHighLoad_forOneSecond() {
        val lug = r(rpm = 1300f, throttle = 40f, load = 80f, speed = 30f)
        assertEquals(Mood.LUG, EngineMood.decide(lug, Held(lug = 1f)))
        assertTrue(EngineMood.decide(lug, Held(lug = .9f)) != Mood.LUG)
        assertTrue(EngineMood.decide(lug.copy(rpm = 1400f), held) != Mood.LUG)
        assertTrue(EngineMood.decide(lug.copy(load = 70f), held) != Mood.LUG)
        assertTrue(EngineMood.decide(lug.copy(speed = 10f), held) != Mood.LUG)
    }

    @Test fun struggling_workingHard_speedNotRising_forTwoSeconds() {
        val climb = r(rpm = 2500f, throttle = 60f, load = 85f, speed = 40f, rate = .5f)
        assertEquals(Mood.STRUGGLE, EngineMood.decide(climb, Held(struggle = 2f)))
        assertTrue(EngineMood.decide(climb, Held(struggle = 1.9f)) != Mood.STRUGGLE)
        // Lugging is the cause when the rpm is low: it comes first.
        assertEquals(Mood.LUG, EngineMood.decide(climb.copy(rpm = 1300f), held))
        // The speed rising: accelerating, not struggling.
        assertEquals(Mood.ACCEL, EngineMood.decide(climb.copy(speedRate = 1f), held))
        // Without a speed rate nothing is known about rising: neither.
        assertEquals(Mood.CRUISE, EngineMood.decide(climb.copy(speedRate = Float.NaN, load = 40f), Held(struggle = 5f)))
    }

    @Test fun accelerating_speedRising_withThePedalDown() {
        assertEquals(Mood.ACCEL, EngineMood.decide(r(rpm = 2500f, throttle = 20f, load = 60f, speed = 30f, rate = 3f)))
        assertEquals(Mood.CRUISE, EngineMood.decide(r(rpm = 2500f, throttle = 20f, load = 40f, speed = 30f, rate = 2.9f)))
        // Rolling faster downhill with the pedal up is not accelerating.
        assertTrue(EngineMood.decide(r(rpm = 2500f, throttle = 5f, load = 10f, speed = 30f, rate = 4f)) != Mood.ACCEL)
        // Pedal past half way: rising at all counts.
        assertEquals(Mood.ACCEL, EngineMood.decide(r(rpm = 2500f, throttle = 60f, load = 60f, speed = 80f, rate = 1f)))
    }

    @Test fun calm_steadySpeedForFifteenSeconds_lightLoad() {
        val steady = r(rpm = 2000f, throttle = 15f, load = 40f, speed = 60f, rate = 0f)
        assertEquals(Mood.CALM, EngineMood.decide(steady, Held(steady = 15f)))
        assertEquals(Mood.CRUISE, EngineMood.decide(steady, Held(steady = 14.9f)))
        assertEquals(Mood.CRUISE, EngineMood.decide(steady.copy(load = 50f), held))
    }

    @Test fun bored_stoppedForAMinute_onlyWithASpeedReading() {
        val stopped = r(rpm = 800f, speed = 0f)
        assertEquals(Mood.BORED, EngineMood.decide(stopped, Held(stopped = 60f)))
        assertEquals(Mood.IDLE, EngineMood.decide(stopped, Held(stopped = 59.9f)))
        assertEquals(Mood.IDLE, EngineMood.decide(stopped.copy(speed = Float.NaN), held))
        assertEquals(Mood.IDLE, EngineMood.decide(stopped.copy(rpm = 1000f), held))
    }

    /** The timers follow the readings: Calm after 15 s steady, back to Cruising when the speed moves more than 3 km/h. */
    @Test fun timers_followTheReadings() {
        val m = EngineMood()
        var t = 0f
        fun run(seconds: Float, reading: MoodReadings) = repeat((seconds * 10).toInt()) { t += .1f; m.update(t, reading) }
        run(3f, r(rpm = 2000f, throttle = 15f, load = 40f, speed = 60f, rate = 0f))
        assertEquals(Mood.CRUISE, m.mood)
        run(13f, r(rpm = 2000f, throttle = 15f, load = 40f, speed = 62f, rate = 0f))
        assertEquals(Mood.CALM, m.mood)
        run(3f, r(rpm = 2000f, throttle = 15f, load = 40f, speed = 66f, rate = 0f))
        assertEquals(Mood.CRUISE, m.mood)
        // Stopped: Idle, then Bored after a minute.
        run(30f, r(rpm = 800f, speed = 0f))
        assertEquals(Mood.IDLE, m.mood)
        run(31f, r(rpm = 800f, speed = 0f))
        assertEquals(Mood.BORED, m.mood)
        assertEquals(Mark.DOTS, m.look.mark)
    }

    @Test fun unknownReadings_neverPickAMood() {
        val n = Float.NaN
        assertEquals(Mood.IDLE, EngineMood.decide(r(throttle = n, load = n, coolant = n, speed = n), held))
        assertEquals(Mood.CRUISE, EngineMood.decide(r(rpm = 2000f, throttle = 20f, load = n, speed = 50f)))
        // No throttle reading: the load alone decides the fuel cut, as before.
        assertEquals(Mood.COAST, EngineMood.decide(r(rpm = 1800f, throttle = n, load = 10f, speed = 60f)))
        assertEquals(Mood.CRUISE, EngineMood.decide(r(rpm = 1800f, throttle = n, load = 20f, speed = 60f)))
        assertEquals(Mood.CRUISE, EngineMood.decide(r(rpm = 1800f, throttle = n, load = n, speed = 60f)))
    }

    @Test fun aMood_holdsTwoSeconds_exceptHardBraking() {
        val m = EngineMood()
        var t = 0f
        fun run(seconds: Float, reading: MoodReadings) = repeat((seconds * 10).toInt()) { t += .1f; m.update(t, reading) }
        run(3f, r())
        assertEquals(Mood.IDLE, m.mood)
        run(1f, r(rpm = 2000f, throttle = 20f, load = 40f, speed = 60f))
        assertEquals(Mood.CRUISE, m.mood) // idle had held long enough: changes at once
        run(1f, r(rpm = 1800f, throttle = 0f, load = 0f, speed = 60f))
        assertEquals(Mood.CRUISE, m.mood) // cruising only 1 s so far
        run(1.1f, r(rpm = 1800f, throttle = 0f, load = 0f, speed = 60f))
        assertEquals(Mood.COAST, m.mood)
        // Hard braking does not wait for the hold.
        run(.2f, r(rpm = 1800f, throttle = 0f, load = 0f, speed = 50f, rate = -14f))
        assertEquals(Mood.WHOA, m.mood)
    }

    @Test fun adapterLostAndEngineOff_changeAtOnce() {
        val m = EngineMood()
        m.update(.1f, r())
        assertEquals(Look.IDLE, m.look)
        m.update(.2f, null)
        assertEquals(Look.NO_ADAPTER, m.look)
        assertTrue(m.look.grey)
        m.update(.3f, r(rpm = 0f))
        assertEquals(Look.OFF, m.look)
        assertEquals(Mark.ZZ, m.look.mark)
    }

    @Test fun starting_cranksCatchesAndSettles_byTheRealRpm() {
        val m = EngineMood()
        var t = 0f
        fun run(seconds: Float, rpm: Float) = repeat((seconds * 20).toInt()) { t += .05f; m.update(t, r(rpm = rpm)) }
        run(1f, 0f)
        assertEquals(Mood.OFF, m.mood)
        run(.3f, 250f)
        assertEquals(Look.CRANK_START, m.look) // eyes still closed
        run(.6f, 250f)
        assertEquals(Look.CRANKING, m.look)
        assertTrue(m.look.cranking)
        run(.5f, 1300f)
        assertEquals(Look.CAUGHT, m.look)
        run(.8f, 900f)
        assertEquals(Look.SETTLING, m.look)
        run(1f, 800f)
        assertEquals(Mood.IDLE, m.mood)
        // A start that does not catch falls back to off.
        run(3f, 0f)
        run(.5f, 250f)
        run(.2f, 0f)
        assertEquals(Mood.OFF, m.mood)
    }

    @Test fun engine_firesTwentyTimesSlower_andNotWhileCrankingOrCoasting() {
        val e = EngineMotion()
        fun s(rpm: Float, throttle: Float = 15f) = ObdSample(0, 0, speed = 0f, rpm = rpm, coolant = 90f, load = 25f, throttle = throttle)
        e.step(1 / 60f, s(1200f, 15f), 4)
        repeat(120) { e.step(1 / 60f, s(1200f, 20f), 4) }
        // 1,200 rpm is 20 turns a second: drawn as one.
        assertEquals(1f, e.turnsPerSecond, .02f)
        var lit = 0
        repeat(120) { e.step(1 / 60f, s(1200f, 20f), 4); if ((0 until 4).any { i -> e.lit(i, 4) }) lit++ }
        assertTrue("lit frames $lit", lit > 20)

        val off = EngineMotion()
        repeat(30) { off.step(1 / 60f, s(0f), 4) }
        repeat(40) {
            off.step(1 / 60f, s(250f), 4)
            assertFalse((0 until 4).any { i -> off.lit(i, 4) })
        }
        assertTrue(off.mood.look.cranking)
    }

    @Test fun withoutRpm_theEngineRunsWhileMovingOrCharging() {
        // An adapter that gives no RPM: moving, or the battery charging, means the engine runs.
        assertTrue(EngineMood.on(Float.NaN, 40f, Float.NaN))
        assertTrue(EngineMood.on(Float.NaN, 0f, 14.1f))
        assertFalse(EngineMood.on(Float.NaN, 0f, 12.4f))
        assertFalse(EngineMood.on(Float.NaN, Float.NaN, Float.NaN))
        // With RPM, only the RPM counts.
        assertFalse(EngineMood.on(0f, 40f, 14.1f))
        val m = EngineMood()
        var t = 0f
        repeat(60) { t += .2f; m.update(t, MoodReadings(Float.NaN, Float.NaN, Float.NaN, Float.NaN, 40f, volts = 14.1f)) }
        assertFalse(m.look == Look.OFF)
        assertFalse(m.look == Look.CRANKING || m.look == Look.CRANK_START)
    }
}
