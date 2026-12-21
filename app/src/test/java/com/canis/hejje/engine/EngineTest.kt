package com.canis.hejje.engine

import androidx.test.core.app.ApplicationProvider
import com.canis.hejje.domain.DriveSim
import com.canis.hejje.ui.formatter
import com.canis.hejje.domain.Segment
import com.canis.hejje.domain.SegmentData
import com.canis.hejje.obd.FuelType
import com.canis.hejje.obd.ObdHealth
import com.canis.hejje.obd.ObdSample
import com.canis.hejje.obd.ObdStats
import com.canis.hejje.obd.ObdTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EngineTest {
    private val context: android.content.Context = ApplicationProvider.getApplicationContext()
    private val f = context.formatter(false)

    /** A 10-minute drive: cold at first, then a steady cruise, two climbs in too high a gear, and a wait. */
    private fun drive(withLoad: Boolean = true): Segment {
        val sim = DriveSim(t = 1_700_000_000_000L)
        sim.drive(600, 14f)
        val s = sim.segment()
        val p = s.data.profile
        val samples = ArrayList<ObdSample>()
        var t = s.start
        while (t < s.end) {
            val sec = (t - s.start) / 1000
            val lug = sec in 200..215 || sec in 320..330
            val idle = sec >= 540
            samples += ObdSample(
                t, 0,
                speed = if (idle) 0f else 50f, rpm = if (idle) 800f else if (lug) 1200f else 2100f,
                coolant = minOf(90f, 40f + sec / 3f), load = if (!withLoad) Float.NaN else if (lug) 85f else 35f,
                throttle = if (!withLoad) Float.NaN else if (lug) 60f else 18f, maf = 6f, volts = 14.1f,
            )
            t += 1_000
        }
        val track = ObdTrack.build(samples, s.start, p.stepMs, p.size, FuelType.PETROL, 1200, ObdHealth(false, emptyList()), maxRpm = 6000)!!
        return Segment(s.start, s.end, SegmentData(s.data.route, p, s.data.events, s.data.baro, if (withLoad) track else oldStyle(track)))
    }

    /** The same track as an older version saved it: no moods. */
    private fun oldStyle(t: ObdTrack) = ObdTrack(
        t.covered, t.rpm, t.rpmMax, t.rpmMoving, t.movingMs, t.idleMs, t.fuel, t.idleFuel, t.coolant, t.volts, t.speed,
        t.coolantStart, t.voltStart, t.fuelUnit, t.hasFuel, t.mil, t.codes,
    )

    private fun trip(s: Segment) = EngineTrip.of(listOf(s), ObdStats.compute(listOf(s)), 6000)!!

    @Test fun moodsAreKeptPerWindow_andLabouringIsCountedAsItHappened() {
        val s = drive()
        val t = s.data.obd!!
        assertTrue(t.hasMoods)
        val e = trip(s)
        assertTrue(e.detailed)
        assertEquals(2, e.lugCount)
        assertTrue(e.lugMs in 15_000L..30_000L)
        assertTrue(e.ms(Lane.CALM) + e.ms(Lane.CRUISING) > e.ms(Lane.IDLING))
        assertTrue(e.ms(Lane.COLD) > 0)
        assertTrue(e.ms(Lane.IDLING) > 0)
        assertTrue(e.runs.any { it.lane == Lane.LABOURING })
        assertEquals(40f, e.coldStart!!, 1f)
    }

    @Test fun sliceKeepsTheMoods() {
        val t = drive().data.obd!!
        val half = t.slice(10, 40)
        assertTrue(half.hasMoods)
        assertEquals(30, half.lane.size)
    }

    @Test fun olderTrips_neverClaimCalmOrLabouring_andSaySoHonestly() {
        val e = trip(drive(withLoad = false))
        assertFalse(e.detailed)
        assertEquals(0L, e.ms(Lane.CALM))
        assertEquals(0L, e.ms(Lane.LABOURING))
        assertEquals(0, e.lugCount)
        val lines = EngineVoice.trip(context, e, f)
        assertTrue(lines.none { it.contains("laboured", ignoreCase = true) && !it.contains("can't") })
        assertTrue(lines.last().contains("rough diary"))
    }

    @Test fun withoutLoadReadings_itNeverClaimsToKnowAboutLabouring() {
        val s = drive()
        val t = s.data.obd!!
        val noLoad = ObdTrack(
            t.covered, t.rpm, t.rpmMax, t.rpmMoving, t.movingMs, t.idleMs, t.fuel, t.idleFuel, t.coolant, t.volts, t.speed,
            t.coolantStart, t.voltStart, t.fuelUnit, t.hasFuel, t.mil, t.codes, t.lane, t.lugMs, hasLoad = false,
        )
        val seg = Segment(s.start, s.end, SegmentData(s.data.route, s.data.profile, s.data.events, s.data.baro, noLoad))
        val e = trip(seg)
        assertFalse(e.sawLabour)
        val lines = EngineVoice.trip(context, e, f)
        assertTrue(lines.none { it.contains("Never laboured") || it.contains("Laboured 2") })
        assertTrue(lines.last().contains("labouring can't be told"))
    }

    @Test fun withoutTheAdapter_theEngineSaysNothing() {
        val s = drive()
        val bare = Segment(s.start, s.end, SegmentData(s.data.route, s.data.profile, s.data.events, s.data.baro, null))
        assertNull(EngineTrip.of(listOf(bare), ObdStats.compute(listOf(bare)), 0))
    }

    @Test fun itUsesNoPronouns_andSpeaksOnlyFromTheReadings() {
        val e = trip(drive())
        val lines = EngineVoice.trip(context, e, f)
        val period = EngineVoice.period(context, EnginePeriod.of(listOf(e))!!, EnginePeriod.of(listOf(trip(drive(false)))), f)
        for (l in lines + period) {
            val words = l.lowercase().split(Regex("[^a-z']+"))
            for (w in listOf("i", "me", "my", "you", "your", "he", "she", "her", "him", "his", "hers", "they", "it", "its")) assertFalse("$w in: $l", w in words)
        }
        assertTrue(lines.any { it.contains("Laboured 2 times") })
        assertTrue(lines.any { it.startsWith("A cold start at 40 °C") })
        // RPM is said in whole hundreds, rounded so "under" stays true.
        assertTrue(lines.none { Regex("[0-9],[0-9]{2}[1-9][\\s\\u00A0]rpm").containsMatchIn(it) })
        // No warning, no heat: it says neither.
        assertTrue(lines.none { it.contains("warning", ignoreCase = true) || it.contains("hot", ignoreCase = true) })
    }

    @Test fun moodRules_matchTheOnesItLivedBy() {
        val m = EngineMood()
        // Steady and light for 15 s: calm. Then a gear too high: labouring after a second.
        for (i in 0..20) m.update(i.toFloat(), MoodReadings(2000f, 15f, 30f, 88f, 50f))
        assertEquals(Mood.CALM, m.mood)
        for (i in 21..25) m.update(i.toFloat(), MoodReadings(1200f, 60f, 85f, 88f, 50f))
        assertEquals(Mood.LUG, m.mood)
        m.update(26f, MoodReadings(0f, 0f, 0f, 88f, 0f))
        assertEquals(Mood.OFF, m.mood)
    }
}
