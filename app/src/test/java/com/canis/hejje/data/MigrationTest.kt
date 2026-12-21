package com.canis.hejje.data

import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.canis.hejje.HejjeApp
import com.canis.hejje.data.db.HejjeDb
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Upgrading a real version-1 database (what 1.0.x phones have) must keep every trip and place. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MigrationTest {
    private val name = "migration-test.db"

    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), HejjeDb::class.java)

    @Test fun version1To6_keepsTripsZonesAndUnsavedPoints() {
        helper.createDatabase(name, 1).apply {
            execSQL(
                "INSERT INTO trips (id, uuid, startTime, endTime, distanceM, movingMs, idleMs, stoppedMs, maxSpeed, stopCount, stopMs, " +
                    "elevGain, elevLoss, altMin, altMax, hardBrakes, hardAccels, smoothness, bands, nightShare, startLat, startLon, endLat, " +
                    "endLon, startPlace, endPlace, note, thumb, segmentCount, baro) VALUES (7, 'u-7', 1000, 2000, 12400.0, 900000, 0, 0, " +
                    "20.0, 0, 0, 0, 0, NULL, NULL, 0, 0, 90, '0,0,0,0,0', 0, 12.9, 77.6, 12.95, 77.65, 'Haralur', NULL, 'kept', X'', 1, 0)",
            )
            execSQL("INSERT INTO zones (id, name, lat, lon, radiusM) VALUES (3, 'Home', 12.9, 77.6, 300.0)")
            execSQL("INSERT INTO raw_points (session, t, lat, lon, alt, speed, acc, pressure, speedAcc) VALUES ('s1', 5, 12.9, 77.6, NULL, 3.0, 5.0, NULL, NULL)")
            close()
        }
        // Room checks that the upgraded tables exactly match what version 2 expects.
        helper.runMigrationsAndValidate(name, 2, true, HejjeDb.MIGRATION_1_2).close()

        val app = ApplicationProvider.getApplicationContext<HejjeApp>()
        helper.runMigrationsAndValidate(name, 3, true, HejjeDb.MIGRATION_2_3).close()
        helper.runMigrationsAndValidate(name, 4, true, HejjeDb.MIGRATION_3_4).close()
        helper.runMigrationsAndValidate(name, 5, true, HejjeDb.MIGRATION_4_5).close()
        helper.runMigrationsAndValidate(name, 6, true, HejjeDb.MIGRATION_5_6).close()
        helper.runMigrationsAndValidate(name, 7, true, HejjeDb.MIGRATION_6_7).close()
        helper.runMigrationsAndValidate(name, 8, true, HejjeDb.MIGRATION_7_8).close()
        helper.runMigrationsAndValidate(name, 9, true, HejjeDb.MIGRATION_8_9).close()
        helper.runMigrationsAndValidate(name, 10, true, HejjeDb.MIGRATION_9_10).close()
        val db = Room.databaseBuilder(app, HejjeDb::class.java, name)
            .addMigrations(HejjeDb.MIGRATION_1_2, HejjeDb.MIGRATION_2_3, HejjeDb.MIGRATION_3_4, HejjeDb.MIGRATION_4_5, HejjeDb.MIGRATION_5_6, HejjeDb.MIGRATION_6_7, HejjeDb.MIGRATION_7_8, HejjeDb.MIGRATION_8_9, HejjeDb.MIGRATION_9_10).allowMainThreadQueries().build()
        runBlocking {
            val trip = db.trips().trip(7)!!
            assertEquals("kept", trip.note)
            assertEquals(12400.0, trip.distanceM, 0.0)
            assertNull("route shape is filled in later by the stats upgrade", trip.circuity)
            assertNull("trips recorded before OBD have no fuel", trip.fuel)
            assertNull(trip.obdShare)
            assertNull("trips from before the garage belong to the first vehicle", trip.vehicleId)
            assertFalse(trip.passenger)
            assertNull("legacy trips have no driver set", trip.driverName)
            assertNull("legacy trips have no phone name set", trip.driverDevice)
            assertTrue("no OBD readings carried over", db.obd().sessions().isEmpty())
            val zone = db.zones().all().single()
            assertEquals("Home", zone.name)
            assertEquals("pin", zone.icon)
            assertTrue("old privacy zones stay hidden on shared maps", zone.hide)
            assertNull(zone.tag)
            assertEquals(0, zone.rating)
            assertTrue(db.stopAsks().since(0).isEmpty())
            assertNull("old fixes have no fused values", db.raw().points("s1").single().fSpeed)
            val point = db.raw().points("s1").single()
            assertNull(point.sLon)
            assertEquals(3.0f, point.speed!!, 0f)
            assertTrue(db.log().recent(0).isEmpty())
        }
        db.close()
    }
}
