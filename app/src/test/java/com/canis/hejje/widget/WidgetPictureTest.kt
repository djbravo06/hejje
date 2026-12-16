package com.canis.hejje.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.widget.FrameLayout
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.GlanceId
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.compose
import androidx.glance.appwidget.provideContent
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** The home screen widget, parked and recording, light and dark, at the sizes launchers give it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WidgetPictureTest {
    private class Preview(val d: WidgetData) : GlanceAppWidget() {
        override val sizeMode = SizeMode.Exact
        override suspend fun provideGlance(context: Context, id: GlanceId) = provideContent { WidgetContent(d) }
    }

    private val parked = WidgetData("46.4", "km", "4 trips · 2 h 36 min on the road", "4 trips · 2 h 36 min", "Parked at Home HSR · 10 h ago", null)
    private val driving = parked.copy(live = WidgetLive("12.8", "km", "24 min · 07:42", "Recording", "GPS"))

    private fun draw(name: String, d: WidgetData, w: Int, h: Int, night: Boolean) {
        RuntimeEnvironment.setQualifiers(if (night) "+night" else "+notnight")
        val context: Context = ApplicationProvider.getApplicationContext()
        val views = runBlocking { Preview(d).compose(context, size = DpSize(w.dp, h.dp)) }
        val density = context.resources.displayMetrics.density
        val pw = (w * density).toInt()
        val ph = (h * density).toInt()
        val parent = FrameLayout(context)
        val view = views.apply(context, parent)
        parent.addView(view)
        parent.measure(View.MeasureSpec.makeMeasureSpec(pw, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(ph, View.MeasureSpec.EXACTLY))
        parent.layout(0, 0, pw, ph)
        val bmp = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(if (night) 0xFF0E0F10.toInt() else 0xFFDCE3EA.toInt())
        parent.draw(Canvas(bmp))
        assertTrue(view.width > 0)
        val dir = File("build/screens").apply { mkdirs() }
        File(dir, "widget-$name-${if (night) "dark" else "light"}.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun widget_parkedAndRecording_inBothThemes_atCommonSizes() {
        for (night in listOf(false, true)) {
            // A 4×2 widget as one phone's launcher really gave it (157 dp), and a tighter one.
            draw("full", parked, 340, 157, night)
            draw("full-150", parked, 340, 150, night)
            draw("tall", parked, 340, 200, night)
            draw("short", parked, 340, 110, night)
            draw("small", parked, 170, 170, night)
            draw("drive", driving, 340, 157, night)
            draw("drive-small", driving, 170, 170, night)
            draw("drive-short", driving, 340, 110, night)
        }
    }
}
