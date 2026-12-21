package com.canis.hejje.domain.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class GuideTest {
    private val lat0 = 12.92
    private val lon0 = 77.62
    private fun lat(y: Double) = lat0 + y / 110_540.0
    private fun lon(x: Double) = lon0 + x / (111_320.0 * cos(Math.toRadians(lat0)))

    /** A route through metre points, a vertex every 10 m, driven at 10 m/s. */
    private fun route(vararg pts: Pair<Double, Double>): GuideRoute {
        val la = ArrayList<Double>(); val lo = ArrayList<Double>(); val t = ArrayList<Double>()
        var time = 0.0
        for (k in 0 until pts.size - 1) {
            val (ax, ay) = pts[k]; val (bx, by) = pts[k + 1]
            val len = Math.hypot(bx - ax, by - ay)
            val steps = (len / 10).toInt().coerceAtLeast(1)
            for (i in 0 until steps) {
                val f = i.toDouble() / steps
                la += lat(ay + f * (by - ay)); lo += lon(ax + f * (bx - ax)); t += time; time += len / steps / 10
            }
        }
        la += lat(pts.last().second); lo += lon(pts.last().first); t += time
        return GuideRoute(la.toDoubleArray(), lo.toDoubleArray(), t.toDoubleArray())
    }

    @Test
    fun rightAngleTurns_areFound_leftAndRight() {
        // North 500 m, right (east) 400 m, left (north) 300 m.
        val r = route(0.0 to 0.0, 0.0 to 500.0, 400.0 to 500.0, 400.0 to 800.0)
        val m = Maneuvers.find(r)
        assertEquals(listOf(Turn.RIGHT, Turn.LEFT, Turn.ARRIVE), m.map { it.turn })
        assertEquals(500.0, m[0].s, 15.0)
        assertEquals(900.0, m[1].s, 15.0)
    }

    @Test
    fun gentleCurve_isNotATurn_butAUTurnIs() {
        // A long gentle bend of 60 degrees over 600 m: the road's own curve.
        val pts = ArrayList<Pair<Double, Double>>()
        for (k in 0..60) { val a = Math.toRadians(k.toDouble()); pts += 600 * (1 - cos(a)) to 600 * sin(a) }
        val curve = Maneuvers.find(route(*pts.toTypedArray()))
        assertEquals(listOf(Turn.ARRIVE), curve.map { it.turn })
        // There and back on the same road (8 m apart, as two carriageways).
        val uturn = Maneuvers.find(route(0.0 to 0.0, 0.0 to 400.0, 8.0 to 400.0, 8.0 to 0.0))
        assertTrue(uturn.first().turn == Turn.U_TURN_RIGHT || uturn.first().turn == Turn.U_TURN_LEFT)
    }

    @Test
    fun sameRoadBend_withNames_isSkipped() {
        val r = route(0.0 to 0.0, 0.0 to 500.0, 300.0 to 900.0) // 37° bend
        assertEquals(Turn.SLIGHT_RIGHT, Maneuvers.find(r).first().turn)
        assertEquals(listOf(Turn.ARRIVE), Maneuvers.find(r) { _, _ -> "Hosur Road" }.map { it.turn })
    }

    @Test
    fun progress_nextTurn_offRoute_andBackOn() {
        val r = route(0.0 to 0.0, 0.0 to 500.0, 400.0 to 500.0)
        val g = Guide(r, Maneuvers.find(r))
        var p = g.update(lat(200.0), lon(3.0))
        assertEquals(200.0, p.along, 5.0)
        assertEquals(Turn.RIGHT, p.next!!.turn)
        assertEquals(300.0, p.toNext, 10.0)
        assertFalse(p.offRoute)
        // 120 m off to the west, twice: off the route, pointing back east.
        g.update(lat(300.0), lon(-120.0))
        p = g.update(lat(320.0), lon(-120.0))
        assertTrue(p.offRoute)
        assertEquals(90.0, p.rejoinBearing, 25.0)
        assertEquals(200.0, p.along, 5.0) // progress holds while off the route
        p = g.update(lat(330.0), lon(-5.0))
        assertFalse(p.offRoute)
        assertEquals(330.0, p.along, 5.0)
        p = g.update(lat(500.0), lon(380.0))
        assertTrue(p.arrived)
    }

    @Test
    fun timeLeft_leavesOutStops() {
        val la = doubleArrayOf(lat(0.0), lat(100.0), lat(100.0), lat(200.0))
        val lo = doubleArrayOf(lon(0.0), lon(0.0), lon(0.0), lon(0.0))
        // 10 s, then a 10-minute stop, then 10 s.
        val r = GuideRoute(la, lo, doubleArrayOf(0.0, 10.0, 610.0, 620.0))
        assertTrue(r.timeAt(r.length) < 40)
    }

    @Test
    fun prompts_speakEachTurnOnce_soonThenNow() {
        val r = route(0.0 to 0.0, 0.0 to 1000.0, 400.0 to 1000.0)
        val g = Guide(r, Maneuvers.find(r))
        val pr = Prompter()
        val said = ArrayList<Prompt>()
        var y = 0.0
        while (y <= 1000.0) { pr.next(g.update(lat(y), lon(2.0)), 12f)?.let { said += it }; y += 12.0 }
        var x = 0.0
        while (x <= 400.0) { pr.next(g.update(lat(1000.0), lon(x)), 12f)?.let { said += it }; x += 12.0 }
        assertEquals(3, said.size)
        assertTrue(said[0] is Prompt.Soon)
        assertEquals(400.0, (said[0] as Prompt.Soon).metres, 0.1)
        assertTrue(said[1] is Prompt.Now)
        assertTrue(said[2] is Prompt.Arrived)
        assertNull(pr.next(g.update(lat(1000.0), lon(400.0)), 0f))
    }

    @Test
    fun reversed_turnsTheOtherWay() {
        val r = route(0.0 to 0.0, 0.0 to 500.0, 400.0 to 500.0)
        assertEquals(Turn.RIGHT, Maneuvers.find(r).first().turn)
        assertEquals(Turn.LEFT, Maneuvers.find(r.reversed()).first().turn)
    }
}
