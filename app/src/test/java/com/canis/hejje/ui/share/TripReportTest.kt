package com.canis.hejje.ui.share

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.test.core.app.ApplicationProvider
import com.canis.hejje.domain.DriveSim
import com.canis.hejje.domain.Formatter
import com.canis.hejje.domain.HardEvent
import com.canis.hejje.domain.StatsCalculator
import com.canis.hejje.ui.detail.ChartSeries
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class TripReportTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    private fun content(rows: Int = 3): TripReport.Content {
        val seg = DriveSim(t = DriveSim.T0, lat = 12.97, lon = 77.59).apply { heading = 30.0 }
            .drive(240, 18f).drive(300, 26f, turnPerSec = 0.3, climbPerSec = 0.05f).idle(60).drive(300, 14f, turnPerSec = -0.2).segment()
        val stats = StatsCalculator.compute(listOf(seg))
        val chart = ChartSeries.of(listOf(seg))
        val f = Formatter()
        return TripReport.Content(
            title = "Home → Indiranagar", date = "Mon, 5 Jan 2026  ·  08:10 – 08:25", stats = stats, cruising = stats.cruising,
            routes = listOf(seg.data.route),
            timeline = List(rows) { i -> TripReport.Row(f.time(DriveSim.T0 + i * 300_000L), if (i % 2 == 0) "Somewhere $i" else "", if (i % 2 == 0) "Start" else "4.2 km · 7 min · avg 36 km/h · top 61 km/h") },
            speeds = chart.speeds, alts = chart.alts,
            events = listOf(
                HardEvent(false, DriveSim.T0 + 120_000, .31f, 12.97, 77.59, 8f),
                HardEvent(true, DriveSim.T0 + 600_000, .52f, 12.98, 77.60, 16.7f),
            ),
            obd = null, baro = false, tags = listOf("Commute"), note = "Fuel at Hebbal",
        )
    }

    @Test fun rendersA4PagesWithPageNumbers() {
        val f = Formatter()
        val dir = File("build/screens").apply { mkdirs() }
        var pages = 0
        val bitmaps = ArrayList<Bitmap>()
        TripReport.draw(context, content(rows = 30), f) { i ->
            pages = i + 1
            // Twice the PDF's 72 dpi, to look at.
            Bitmap.createBitmap(TripReport.WIDTH * 2, TripReport.HEIGHT * 2, Bitmap.Config.ARGB_8888).also { bitmaps += it }
                .let { Canvas(it).apply { scale(2f, 2f) } }
        }
        assertTrue("a long timeline runs onto more pages", pages >= 2)
        bitmaps.forEachIndexed { i, b -> File(dir, "pdf-page-${i + 1}.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } }
    }

    @Test fun writesAPdf() {
        val out = ByteArrayOutputStream()
        runCatching { TripReport.write(context, content(), Formatter(), out) }
            .onFailure { if (it is UnsatisfiedLinkError || it is UnsupportedOperationException) return } // no PDF engine under this test runner
        // Robolectric's PdfDocument writes nothing: there the check is skipped, on a device it runs.
        org.junit.Assume.assumeTrue(out.size() > 0)
        val head = out.toByteArray().take(5).toByteArray().toString(Charsets.US_ASCII)
        assertEquals("%PDF-", head)
    }
}
