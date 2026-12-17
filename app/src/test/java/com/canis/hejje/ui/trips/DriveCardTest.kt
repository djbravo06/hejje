package com.canis.hejje.ui.trips

import com.canis.hejje.data.SettingsData
import com.canis.hejje.data.db.TripEntity
import com.canis.hejje.obd.ObdLive
import com.canis.hejje.obd.ObdSample
import com.canis.hejje.obd.ObdStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DriveCardTest {
    private fun live(coolant: Float = 88f, volts: Float = 14.1f, rpm: Float = 2140f, mil: Boolean = false) =
        ObdLive(ObdStatus.LIVE, ObdSample(0, 0, speed = 86f, rpm = rpm, coolant = coolant, volts = volts), mil = mil)

    @Test fun normalReadings_stayQuiet() = assertNull(engineAlert(live()))

    @Test fun problems_speakUp_mostSeriousFirst() {
        assertEquals(EngineAlert.HOT, engineAlert(live(coolant = 106f)))
        assertEquals(EngineAlert.BATTERY, engineAlert(live(volts = 12.1f)))
        assertEquals(EngineAlert.CHECK_ENGINE, engineAlert(live(coolant = 110f, mil = true)))
    }

    @Test fun lowVolts_withTheEngineOff_isNotAnAlert() = assertNull(engineAlert(live(volts = 12.1f, rpm = 0f)))

    @Test fun rpmBar_usesTheCarsHighestRpm_orSevenThousand() {
        assertEquals(0.5f, rpmShare(2750f, 5500), 1e-4f)
        assertEquals(0.3057f, rpmShare(2140f, 0), 1e-3f)
        // A bike without its highest RPM set: a typical 11,000.
        assertEquals(0.5f, rpmShare(5500f, 0, twoWheeler = true), 1e-4f)
        assertEquals(1f, rpmShare(9000f, 5500), 0f)
        assertEquals(0f, rpmShare(Float.NaN, 0), 0f)
    }

    private fun trip(lat: Double, lon: Double, place: String?) = TripEntity(
        uuid = "u", startTime = 0, endTime = 1, distanceM = 0.0, movingMs = 0, idleMs = 0, stoppedMs = 0, maxSpeed = 0f,
        stopCount = 0, stopMs = 0, elevGain = 0f, elevLoss = 0f, altMin = null, altMax = null, hardBrakes = 0, hardAccels = 0,
        smoothness = 0, bands = "", nightShare = 0f, startLat = 0.0, startLon = 0.0, endLat = lat,
        endLon = lon, startPlace = null, endPlace = place, thumb = ByteArray(0), segmentCount = 1, baro = false,
    )

    @Test fun parkedPlace_isTheNewestDrivesEnd_whenTheCarIsStillThere() {
        val parked = SettingsData(parkedLat = 12.9750, parkedLon = 77.6050, parkedAt = 1)
        assertEquals("Indiranagar", parkedPlace(trip(12.9752, 77.6051, "Indiranagar, Bengaluru"), parked))
        // Parked somewhere else since (about 1.1 km away): no name rather than a wrong one.
        assertNull(parkedPlace(trip(12.9850, 77.6050, "Indiranagar, Bengaluru"), parked))
        assertNull(parkedPlace(trip(12.9752, 77.6051, null), parked))
        assertNull(parkedPlace(null, parked))
        assertNull(parkedPlace(trip(12.9752, 77.6051, "Indiranagar, Bengaluru"), SettingsData()))
    }
}
