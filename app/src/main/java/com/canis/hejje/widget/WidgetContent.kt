package com.canis.hejje.widget

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.createBitmap
import androidx.glance.ColorFilter
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.Action
import androidx.glance.action.clickable
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import androidx.glance.color.ColorProvider as DayNight
import androidx.compose.ui.graphics.Color
import com.canis.hejje.MainActivity
import com.canis.hejje.R
import com.canis.hejje.ui.theme.drawWordmark
import com.canis.hejje.ui.theme.wordmarkWidth

/** What the widget shows, already in words (worked out outside the widget's composition). */
data class WidgetData(
    val value: String,
    val unit: String,
    val line: String,
    /** The same, short enough to sit beside the figure: "4 trips · 2 h 36 min". */
    val short: String,
    /** "Parked at Home HSR · 10 h ago", or null when the car's place isn't known. */
    val parked: String?,
    val live: WidgetLive?,
)

/** A drive being recorded: its distance, how long, and where the speed comes from. */
data class WidgetLive(val value: String, val unit: String, val line: String, val status: String, val signal: String?)

/** The layouts' sizes. Android picks the largest that fits the space the launcher really gives. */
internal object WidgetSizes {
    val SMALL = DpSize(110.dp, 110.dp)
    val LOW = DpSize(250.dp, 100.dp)
    val WIDE = DpSize(250.dp, 140.dp)
    val CARD = DpSize(250.dp, 210.dp)
    val all = setOf(SMALL, LOW, WIDE, CARD)
}

/**
 * The widget: the Trips tab's week card while parked (light or dark with the phone), and the dark
 * drive card while recording. One type scale and spacing throughout; each size gets its own
 * arrangement rather than a squeezed card.
 */
@Composable
fun WidgetContent(d: WidgetData) {
    val size = LocalSize.current
    val context = LocalContext.current
    val open = actionStartActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    val action = if (d.live == null) actionStartActivity(Intent(context, WidgetStartActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    else actionRunCallback<StopDriveAction>()
    when {
        size.width < WidgetSizes.LOW.width -> Small(d, open, action)
        size.height >= WidgetSizes.CARD.height -> Card(d, open, action)
        size.height >= WidgetSizes.WIDE.height -> Wide(d, open, action)
        else -> Low(d, open, action)
    }
}

// Type scale, the same as the app's card: label 11, figure 34 (unit 16), lines 13, parked 14, button 15.
private val LABEL = 11.sp
private val FIGURE = 34
private val LINE = 13.sp
private val PARKED = 14.sp
private val BUTTON = 15.sp

// The same values as the widget colours in res (day, night).
private fun both(day: Long, night: Long = day): ColorProvider = DayNight(day = Color(day), night = Color(night))
private val text = both(0xFF1E1C1A, 0xFFECE9E6)
private val muted = both(0xFF77706A, 0xFF8E8984)
private val label = both(0xFFB8430A, 0xFFFF9257)
private val onAccent = both(0xFF1E1C1A)
private val white = both(0xFFFFFFFF)
private val driveText = both(0xFFECE9E6)
private val driveMuted = both(0xFFA8A39E)

/** The card's surface: light/dark with the phone while parked, always dark while recording. */
@Composable
private fun Surface(d: WidgetData, open: Action, vertical: Dp = 16.dp, content: @Composable () -> Unit) {
    Box(
        GlanceModifier.fillMaxSize().background(ImageProvider(if (d.live == null) R.drawable.widget_card else R.drawable.widget_drive))
            .cornerRadius(28.dp).clickable(open).padding(horizontal = 20.dp, vertical = vertical),
    ) { content() }
}

/** "THIS WEEK" or "● Recording", and on the right the wordmark or where the speed comes from. */
@Composable
private fun Header(d: WidgetData, brand: Boolean) {
    val context = LocalContext.current
    val live = d.live
    Row(GlanceModifier.fillMaxWidth().height(26.dp), verticalAlignment = Alignment.CenterVertically) {
        if (live == null) {
            Text(context.getString(R.string.this_week).uppercase(), GlanceModifier.defaultWeight(), style = TextStyle(color = label, fontSize = LABEL, fontWeight = FontWeight.Bold), maxLines = 1)
            if (brand) Wordmark(context.getColor(R.color.widget_text))
        } else {
            Image(ImageProvider(R.drawable.widget_dot), null, GlanceModifier.size(8.dp))
            Text(live.status, GlanceModifier.defaultWeight().padding(start = 8.dp), style = TextStyle(color = driveText, fontSize = LINE, fontWeight = FontWeight.Medium), maxLines = 1)
            if (brand && live.signal != null) Text(live.signal, style = TextStyle(color = driveMuted, fontSize = 12.sp, fontWeight = FontWeight.Medium), maxLines = 1)
        }
    }
}

/** The figure and the line under it: this week, or this drive. */
@Composable
private fun Figures(d: WidgetData, short: Boolean, figure: Int = FIGURE) {
    val live = d.live
    Column {
        Figure(live?.value ?: d.value, live?.unit ?: d.unit, if (live == null) text else driveText, figure)
        Text(
            live?.line ?: if (short) d.short.ifEmpty { d.line } else d.line,
            style = TextStyle(color = if (live == null) muted else driveMuted, fontSize = LINE), maxLines = 1,
        )
    }
}

@Composable
private fun ParkedRow(parked: String) {
    val context = LocalContext.current
    val action = actionStartActivity(
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(MainActivity.EXTRA_OPEN_PARKED, true),
    )
    Row(GlanceModifier.fillMaxWidth().height(28.dp).clickable(action), verticalAlignment = Alignment.CenterVertically) {
        Box(GlanceModifier.size(22.dp).background(ImageProvider(R.drawable.widget_badge)), contentAlignment = Alignment.Center) {
            Text("P", style = TextStyle(color = white, fontSize = 12.sp, fontWeight = FontWeight.Bold))
        }
        Text(parked, GlanceModifier.defaultWeight().padding(start = 10.dp, end = 6.dp), style = TextStyle(color = text, fontSize = PARKED, fontWeight = FontWeight.Medium), maxLines = 1)
        Image(ImageProvider(R.drawable.ic_widget_chevron), null, GlanceModifier.size(18.dp), colorFilter = ColorFilter.tint(muted))
    }
}

/** 4×3 and taller: the app's card as it is — figures, parked line, and a full-width button. */
@Composable
private fun Card(d: WidgetData, open: Action, action: Action) = Surface(d, open) {
    Column(GlanceModifier.fillMaxSize()) {
        Header(d, brand = true)
        Spacer(GlanceModifier.height(6.dp))
        Figures(d, short = false)
        if (d.live == null && d.parked != null) {
            Spacer(GlanceModifier.height(10.dp))
            ParkedRow(d.parked)
        }
        Spacer(GlanceModifier.defaultWeight())
        WideButton(d, action)
    }
}

/** 4×2: figures on the left, a Start or Stop button beside them, and the parked line under. */
@Composable
private fun Wide(d: WidgetData, open: Action, action: Action) = Surface(d, open) {
    Column(GlanceModifier.fillMaxSize()) {
        Header(d, brand = true)
        Spacer(GlanceModifier.defaultWeight())
        Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(GlanceModifier.defaultWeight()) { Figures(d, short = true) }
            Spacer(GlanceModifier.width(12.dp))
            PillButton(d, action)
        }
        Spacer(GlanceModifier.defaultWeight())
        if (d.live == null && d.parked != null) ParkedRow(d.parked)
    }
}

/** 4×1: the figures and the button, nothing else. */
@Composable
private fun Low(d: WidgetData, open: Action, action: Action) = Surface(d, open, vertical = 10.dp) {
    Row(GlanceModifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
        Column(GlanceModifier.defaultWeight()) {
            Header(d, brand = false)
            Figures(d, short = true, figure = 30)
        }
        Spacer(GlanceModifier.width(12.dp))
        PillButton(d, action)
    }
}

/** 2×2: the figure and a round button. */
@Composable
private fun Small(d: WidgetData, open: Action, action: Action) = Surface(d, open) {
    Column(GlanceModifier.fillMaxSize()) {
        Header(d, brand = false)
        Figure(d.live?.value ?: d.value, d.live?.unit ?: d.unit, if (d.live == null) text else driveText, 30)
        Spacer(GlanceModifier.defaultWeight())
        Row(GlanceModifier.fillMaxWidth(), horizontalAlignment = Alignment.End) { RoundButton(d, action) }
    }
}

private fun buttonLabel(context: Context, d: WidgetData) = context.getString(if (d.live == null) R.string.start_drive else R.string.stop_drive)

/** Filled orange to start; outlined light on the dark card to stop. */
private fun buttonLook(d: WidgetData): Triple<Int, Int, ColorProvider> =
    if (d.live == null) Triple(R.drawable.widget_button, R.drawable.ic_widget_record, onAccent) else Triple(R.drawable.widget_stop, R.drawable.ic_widget_stop, driveText)

@Composable
private fun WideButton(d: WidgetData, action: Action) {
    val (back, icon, color) = buttonLook(d)
    Row(
        GlanceModifier.fillMaxWidth().height(48.dp).background(ImageProvider(back)).cornerRadius(24.dp).clickable(action),
        verticalAlignment = Alignment.CenterVertically, horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Image(ImageProvider(icon), null, GlanceModifier.size(18.dp), colorFilter = ColorFilter.tint(color))
        Spacer(GlanceModifier.width(8.dp))
        Text(buttonLabel(LocalContext.current, d), style = TextStyle(color = color, fontSize = BUTTON, fontWeight = FontWeight.Bold), maxLines = 1)
    }
}

/** The same button, as wide as its words, for beside the figures. */
@Composable
private fun PillButton(d: WidgetData, action: Action) {
    val (back, icon, color) = buttonLook(d)
    Row(
        GlanceModifier.height(48.dp).background(ImageProvider(back)).cornerRadius(24.dp).clickable(action).padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Image(ImageProvider(icon), null, GlanceModifier.size(18.dp), colorFilter = ColorFilter.tint(color))
        Spacer(GlanceModifier.width(8.dp))
        Text(buttonLabel(LocalContext.current, d), style = TextStyle(color = color, fontSize = BUTTON, fontWeight = FontWeight.Bold), maxLines = 1)
    }
}

@Composable
private fun RoundButton(d: WidgetData, action: Action) {
    val (_, icon, color) = buttonLook(d)
    val label = buttonLabel(LocalContext.current, d)
    Box(
        GlanceModifier.size(52.dp).background(ImageProvider(if (d.live == null) R.drawable.widget_button_round else R.drawable.widget_stop_round))
            .cornerRadius(26.dp).clickable(action).semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Image(ImageProvider(icon), label, GlanceModifier.size(22.dp), colorFilter = ColorFilter.tint(color))
    }
}

/** "46.4 km": the number large, the unit smaller on the same baseline. */
@Composable
private fun Figure(value: String, unit: String, color: ColorProvider, size: Int) {
    Row(verticalAlignment = Alignment.Bottom) {
        Text(value, style = TextStyle(color = color, fontSize = size.sp, fontWeight = FontWeight.Bold), maxLines = 1)
        Text(" $unit", GlanceModifier.padding(bottom = (size / 7).dp), style = TextStyle(color = color, fontSize = 16.sp, fontWeight = FontWeight.Medium), maxLines = 1)
    }
}
/** ಹೆಜ್ಜೆ and the footsteps, drawn as a picture because widgets can't use the app's font. */
@Composable
private fun Wordmark(color: Int) {
    val context = LocalContext.current
    Image(ImageProvider(wordmark(context, color)), context.getString(R.string.brand_name), GlanceModifier.height(26.dp))
}

internal fun wordmark(context: Context, color: Int): Bitmap {
    val density = context.resources.displayMetrics.density
    val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = runCatching { ResourcesCompat.getFont(context, R.font.mallige_bold) }.getOrNull() ?: Typeface.DEFAULT_BOLD
        textSize = 30f * density
        this.color = color
    }
    val name = context.getString(R.string.brand_name)
    // Cropped to the letters, so the mark fills its height like the app's.
    val bounds = android.graphics.Rect().also { p.getTextBounds(name, 0, name.length, it) }
    val w = wordmarkWidth(p, name).toInt() + 2
    val h = bounds.height() + 2
    return createBitmap(w, h).also {
        Canvas(it).drawWordmark(context, name, 0f, -bounds.top.toFloat() + 1, p, context.getColor(R.color.accent))
    }
}
