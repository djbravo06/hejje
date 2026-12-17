package com.canis.hejje.obd

import com.canis.hejje.domain.Profile
import com.canis.hejje.domain.Route
import com.canis.hejje.domain.Segment
import com.canis.hejje.domain.SegmentData
import com.canis.hejje.domain.TripEditor
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ObdTest {
    // ---- Parsing and safety -----------------------------------------------------------------

    @Test fun onlyReadingCommandsCanBeSent() {
        for (ok in listOf("ATZ", "ATE0", "ATSP0", "ATSP6", "ATDPN", "ATRV", "0100", "010C", "010C0D", "01 0D", "03", "0902", "0101")) assertTrue(ok, Elm.isAllowed(ok))
        // Clearing codes, raw CAN sends, monitoring and anything else: never.
        for (bad in listOf("04", "0400", "ATMA", "ATSH7E0", "ATCRA7E8", "08", "2E1234", "3E00", "0A", "01", "010C0D0F1011121314")) assertFalse(bad, Elm.isAllowed(bad))
        val elm = ElmSession(FakeElm())
        try {
            kotlinx.coroutines.runBlocking { elm.send("04") }
            fail("clearing codes must be refused")
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test fun repliesAreCleanedAndErrorsRecognised() {
        assertEquals(listOf("410C1AF8"), Elm.lines("010C\r41 0C 1A F8 \r\r>", "010C"))
        assertEquals(listOf("4100BE1FA813"), Elm.lines("SEARCHING...\r41 00 BE 1F A8 13\r"))
        assertEquals(ElmError.NO_DATA, Elm.error(Elm.lines("NO DATA\r")))
        assertEquals(ElmError.UNABLE_TO_CONNECT, Elm.error(Elm.lines("SEARCHING...\rUNABLE TO CONNECT\r")))
        assertEquals(ElmError.UNKNOWN_COMMAND, Elm.error(Elm.lines("?\r")))
        assertEquals(ElmError.ADAPTER_RESET, Elm.error(Elm.lines("LV RESET\r")))
    }

    @Test fun severalPidsAndEcusAreDecoded() {
        val m = Elm.mode01(listOf("410C1AF80D32"))
        assertEquals(1726f, Pid.value(Pid.RPM, m[Pid.RPM]!!), 0.01f)
        assertEquals(50f, Pid.value(Pid.SPEED, m[Pid.SPEED]!!), 0.01f)
        // Two ECUs answer the bitmap: combined.
        val b = Elm.mode01(listOf("4100BE1FA813", "410080000001"))
        val s = Pid.supported(b)
        assertTrue(Pid.RPM in s && Pid.SPEED in s && 0x01 in s && 0x20 in s)
        assertEquals(-40f + 0x7B, Pid.value(Pid.COOLANT, intArrayOf(0x7B)), 0f)
    }

    @Test fun faultCodesAndVin() {
        assertEquals(listOf("P0133", "C0123", "U0100"), Elm.dtcs(listOf("43030133" + "4123" + "C100"), can = true))
        assertEquals(listOf("P0133", "P0420"), Elm.dtcs(listOf("43020133" + "0420"), can = true))
        assertEquals(listOf("P0133"), Elm.dtcs(listOf("430133000000"), can = false))
        assertEquals("P0133", Elm.dtc(0x01, 0x33))
        assertEquals("C0123", Elm.dtc(0x41, 0x23))
        assertEquals("U0100", Elm.dtc(0xC1, 0x00))
        assertEquals("1D4GP00R55B123456", Elm.vin(Elm.lines("014\r0: 49 02 01 31 44 34\r1: 47 50 30 30 52 35 35\r2: 42 31 32 33 34 35 36\r")))
    }

    // ---- Handshake and polling ----------------------------------------------------------------

    @Test fun fullCheck_findsProtocolPidsVin_andMeasuresTheRate() = runTest {
        val car = FakeElm()
        val events = ArrayList<HandshakeEvent>()
        val profile = ObdHandshake(ElmSession(car)) { testScheduler.currentTime }.check { events += it }
        assertNotNull(profile)
        profile!!
        assertEquals("ELM327 v1.5", profile.elm)
        assertEquals("6", profile.protocol)
        assertEquals("CAN 11-bit, 500 kbit/s", profile.protocolName)
        assertTrue(profile.multi)
        assertTrue(profile.has(Pid.SPEED) && profile.has(Pid.MAF) && !profile.has(Pid.FUEL_RATE))
        assertEquals("1D4GP00R55B123456", profile.vin)
        assertTrue("rate ${profile.rate}", profile.rate > 10f)
        assertEquals(4, events.count { it is HandshakeEvent.Passed })
        assertTrue(events.last() is HandshakeEvent.Done)
        assertTrue("never sends anything but reads", car.sent.all { Elm.isAllowed(it) })
    }

    @Test fun ignitionOff_failsAtTheProtocolStep() = runTest {
        val events = ArrayList<HandshakeEvent>()
        val profile = ObdHandshake(ElmSession(FakeElm().apply { carOff = true })) { testScheduler.currentTime }.check { events += it }
        assertNull(profile)
        val failed = events.last() as HandshakeEvent.Failed
        assertEquals(HandshakeStep.PROTOCOL, failed.step)
        assertEquals(HandshakeFailure.NO_CAR, failed.why)
    }

    @Test fun silentAdapter_failsAtTheAdapterStep() = runTest {
        val events = ArrayList<HandshakeEvent>()
        assertNull(ObdHandshake(ElmSession(FakeElm().apply { dropAfter = 0 })) { testScheduler.currentTime }.check { events += it })
        assertEquals(HandshakeStep.ADAPTER, (events.last() as HandshakeEvent.Failed).step)
    }

    @Test fun cloneWithoutMultiPid_isPolledOneByOne() = runTest {
        val car = FakeElm().apply { multi = false }
        val profile = ObdHandshake(ElmSession(car)) { testScheduler.currentTime }.check {}!!
        assertFalse(profile.multi)
        car.speed = 42
        car.rpm = 1900
        val s = ObdPoller(ElmSession(car), profile, { testScheduler.currentTime }, { testScheduler.currentTime * 1_000_000 }).cycle()
        assertEquals(42f, s.speed, 0f)
        assertEquals(1900f, s.rpm, 0f)
    }

    @Test fun poller_readsSlowPidsInTurn_dropsUnanswered_andGivesUpOnADeadLink() = runTest {
        val car = FakeElm()
        val profile = ObdProfile("ELM327 v1.5", "6", listOf(Pid.SPEED, Pid.RPM, Pid.COOLANT, Pid.MAF, Pid.FUEL_LEVEL, Pid.VOLTS), multi = true)
        car.supported = car.supported - Pid.FUEL_LEVEL
        val poller = ObdPoller(ElmSession(car), profile, { testScheduler.currentTime }, { 0L })
        var last = ObdSample(0, 0)
        repeat(20) { last = poller.cycle() }
        assertEquals(85f, last.coolant, 0f)
        assertEquals(5f, last.maf, 0.01f)
        assertEquals(12.6f, last.volts, 0.01f)
        assertEquals("fuel level asked three times, then no more", 3, car.sent.count { it == "012F" })
        val health = ObdPoller(ElmSession(car.apply { mil = true; codes = listOf(0x0133) }), profile, { 0L }, { 0L }).health()
        assertEquals(ObdHealth(true, listOf("P0133")), health)
        car.dropAfter = car.sent.size
        try {
            repeat(ObdPoller.MAX_FAILURES + 1) { poller.cycle() }
            fail("a dead link must end polling")
        } catch (_: ObdLinkLost) {
        }
    }

    @Test fun reconnect_usesTheSavedProtocol() = runTest {
        val car = FakeElm()
        val profile = ObdProfile("ELM327 v1.5", "6", listOf(Pid.SPEED, Pid.RPM))
        assertTrue(ObdHandshake(ElmSession(car)).resume(profile))
        assertTrue("ATSP6" in car.sent)
        assertFalse("ATSP0" in car.sent)
    }

    // ---- Trip figures -------------------------------------------------------------------------

    private fun samples(): List<ObdSample> {
        val out = ArrayList<ObdSample>()
        var t = 0L
        // 60 s idling warm-up from 40 °C, then 120 s at 50 km/h.
        while (t < 180_000) {
            val driving = t >= 60_000
            out += ObdSample(
                t = t, elapsedNs = 0, speed = if (driving) 50f else 0f, rpm = if (driving) 2000f else 800f,
                coolant = 40f + t / 3000f, maf = if (driving) 10f else 2.5f, volts = if (t == 0L) 12.4f else 14.2f,
            )
            t += 500
        }
        return out
    }

    private fun segment(track: ObdTrack?): Segment {
        val n = 18
        val step = 10_000
        val dist = FloatArray(n) { if (it >= 6) 50f / 3.6f * 10f else 0f }
        val p = Profile(step, dist, IntArray(n) { if (it >= 6) step else 0 }, FloatArray(n), FloatArray(n) { Float.NaN }, FloatArray(n))
        return Segment(0, 180_000, SegmentData(Route.EMPTY, p, obd = track))
    }

    @Test fun trackAndStats_fuelIdleWarmUpEconomy() {
        val track = ObdTrack.build(samples(), 0, 10_000, 18, FuelType.PETROL, 1200, ObdHealth(false, emptyList()))!!
        val stats = ObdStats.compute(listOf(segment(track)))!!
        val litres = (2.5 * 60 + 10.0 * 120) / 14.7 / 745
        assertEquals(litres, stats.fuel!!.toDouble(), 0.002)
        assertEquals(60_000.0, stats.idleMs!!.toDouble(), 600.0)
        assertEquals(2.5 * 60 / 14.7 / 745, stats.idleFuel!!.toDouble(), 0.001)
        assertEquals(2000f, stats.rpmAvg!!, 1f)
        assertEquals(2000f, stats.rpmMax!!, 0f)
        // 40 °C + t/3 s reaches 70 °C at 90 s: the window that starts at 90 s.
        assertEquals(90_000L, stats.warmUpMs)
        assertEquals(12.4f, stats.voltStart!!, 0f)
        assertEquals(14.2f, stats.voltEnd!!, 0f)
        val km = 50.0 / 3.6 * 120 / 1000
        // Over the whole trip, idling included: what the tank sees.
        assertEquals(km / litres, stats.economy!!.toDouble(), 0.2)
        assertTrue(stats.share > 0.99f)
    }

    @Test fun splitting_keepsTheFuelOfBothHalves() {
        val track = ObdTrack.build(samples(), 0, 10_000, 18, FuelType.PETROL, 1200, null)!!
        val whole = ObdStats.compute(listOf(segment(track)))!!
        val (a, b) = TripEditor.splitSegment(segment(track), 90_000)
        val sa = ObdStats.compute(listOf(a!!))!!
        val sb = ObdStats.compute(listOf(b!!))!!
        assertEquals(whole.fuel!!, sa.fuel!! + sb.fuel!!, 0.0005f)
        assertEquals(9, a.data.obd!!.size)
        assertNull("a trip without OBD has no car figures", ObdStats.compute(listOf(segment(null))))
    }

    @Test fun carWithoutAirFlowSensor_usesManifoldPressure() {
        val s = ObdSample(0, 0, speed = 50f, rpm = 2000f, map = 50f, iat = 30f)
        val lph = ObdFuel.perHour(s, FuelType.PETROL, 1200)
        // About 1.2 L/h of petrol per 1000 rpm on a light load for a 1.2 litre engine: a sane range.
        assertTrue("$lph L/h", lph in 1.5f..4f)
        assertTrue(ObdFuel.perHour(s.copy(map = Float.NaN), FuelType.PETROL, 1200).isNaN())
        assertEquals(0f, ObdFuel.perHour(s.copy(rpm = 0f), FuelType.PETROL, 1200), 0f)
    }

    @Test fun calibration_learnsAWheelThatReadsHigh() {
        val c = ObdCalibration()
        repeat(400) { c.add(gps = 20f, gpsSigma = 0.3f, obdKmh = 20f * 3.6f * 1.04f, accel = 0f) }
        assertEquals(1f / 1.04f, c.scale, 0.003f)
        // Imprecise GPS, slow driving or hard acceleration teach nothing.
        val n = c.count
        assertFalse(c.add(20f, 1.5f, 72f, 0f))
        assertFalse(c.add(4f, 0.3f, 14f, 0f))
        assertFalse(c.add(20f, 0.3f, 72f, 1.2f))
        assertEquals(n, c.count)
    }

    @Test fun rpmBands_areFifthsOfTheVehiclesHighestRpm() {
        // Not set: a typical car (7,000) or bike (11,000); set: the vehicle's own.
        assertEquals(listOf(1400, 2800, 4200, 5600), ObdStats.rpmEdges(RpmLimit.top(0)).toList())
        assertEquals(listOf(2200, 4400, 6600, 8800), ObdStats.rpmEdges(RpmLimit.top(0, twoWheeler = true)).toList())
        assertEquals(listOf(1300, 2600, 3900, 5200), ObdStats.rpmEdges(RpmLimit.top(6_500)).toList())
        assertEquals("0–1,300 rpm", com.canis.hejje.ui.ObdFormat.rpmBand(0, ObdStats.rpmEdges(6_500f)))
        assertEquals("5,200+ rpm", com.canis.hejje.ui.ObdFormat.rpmBand(4, ObdStats.rpmEdges(6_500f)))
        // Several vehicles together: shares of each one's highest RPM.
        assertEquals(listOf("0–20%", "20–40%", "40–60%", "60–80%", "80%+"), (0..4).map { com.canis.hejje.ui.ObdFormat.rpmShareBand(it) })
    }

    @Test fun readingsTheCarNeverGives_areUnknown_notZero() {
        // An air-cooled bike: speed and RPM, no coolant, no air flow (no fuel figures).
        val bike = samples().map { it.copy(coolant = Float.NaN, maf = Float.NaN) }
        val b = ObdStats.compute(listOf(segment(ObdTrack.build(bike, 0, 10_000, 18, FuelType.PETROL, 150, null)!!)))!!
        assertNull(b.coolantMax)
        assertNull(b.warmUpMs)
        assertNull(b.fuel)
        assertNotNull(b.idleMs)
        // No RPM, or no speed: idling with the engine on can't be told, so it is unknown rather than 0.
        val noRpm = samples().map { it.copy(rpm = Float.NaN) }
        assertNull(ObdStats.compute(listOf(segment(ObdTrack.build(noRpm, 0, 10_000, 18, FuelType.PETROL, 1200, null)!!)))!!.idleMs)
        val noSpeed = samples().map { it.copy(speed = Float.NaN) }
        assertNull(ObdStats.compute(listOf(segment(ObdTrack.build(noSpeed, 0, 10_000, 18, FuelType.PETROL, 1200, null)!!)))!!.idleMs)
    }

    @Test fun whatAnAdapterReports_comesFromItsCheckedReadings() {
        fun of(vararg pids: Int) = ObdProfile("ELM327", "6", pids.toList()).reports
        assertEquals(ObdReports(speed = true, rpm = true, coolant = true, fuel = true), of(Pid.SPEED, Pid.RPM, Pid.COOLANT, Pid.MAF))
        // Fuel from manifold pressure needs intake temperature and RPM too.
        assertFalse(of(Pid.SPEED, Pid.RPM, Pid.MAP).fuel)
        assertTrue(of(Pid.SPEED, Pid.RPM, Pid.MAP, Pid.IAT).fuel)
        assertTrue(of(Pid.RPM, Pid.FUEL_RATE).fuel)
        val bike = of(Pid.SPEED, Pid.RPM, Pid.THROTTLE)
        assertFalse(bike.coolant)
        assertFalse(bike.fuel)
        assertTrue(bike.idle)
        assertFalse(of(Pid.SPEED).idle)
    }
}
