package com.canis.hejje.widget

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.runtime.Composable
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

/**
 * The widget: the Trips tab's week card while parked (light or dark with the phone), and the dark
 * drive card while recording. Small sizes keep the figure and a round Start or Stop button.
 */
@Composable
fun WidgetContent(d: WidgetData) {
    val size = LocalSize.current
    val compact = size.width < 220.dp
    // Launchers may report more height than they give (a 4×2 widget can be about 150 dp tall),
    // so the full card is built to fit that; below it, the figures sit beside a round button.
    val roomy = size.height >= 140.dp
    val low = !compact && size.height < 125.dp
    val open = actionStartActivity(Intent(LocalContext.current, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    val live = d.live
    when {
        low -> Low(d, open)
        live == null -> Parked(d, compact, roomy, open)
        else -> Recording(live, compact, open)
    }
}

// The same values as the widget colours in res (day, night).
private fun both(day: Long, night: Long = day): ColorProvider = DayNight(day = Color(day), night = Color(night))
private val text = both(0xFF1E1C1A, 0xFFECE9E6)
private val muted = both(0xFF77706A, 0xFF8E8984)
private val label = both(0xFFB8430A, 0xFFFF9257)
private val onAccent = both(0xFF1E1C1A)
private val white = both(0xFFFFFFFF)
private val driveText = both(0xFFECE9E6)
private val driveMuted = both(0xFFA8A39E)

@Composable
private fun Parked(d: WidgetData, compact: Boolean, roomy: Boolean, open: Action) {
    val context = LocalContext.current
    val start = actionStartActivity(Intent(context, WidgetStartActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    Column(
        GlanceModifier.fillMaxSize().background(ImageProvider(R.drawable.widget_card)).cornerRadius(28.dp).clickable(open)
            .padding(horizontal = if (compact) 14.dp else 20.dp, vertical = 10.dp),
    ) {
        Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                context.getString(R.string.this_week).uppercase(), GlanceModifier.defaultWeight(),
                style = TextStyle(color = label, fontSize = 11.sp, fontWeight = FontWeight.Bold), maxLines = 1,
            )
            if (!compact) Wordmark(context.getColor(R.color.widget_text))
        }
        if (compact) {
            Figure(d.value, d.unit, text, 30)
        } else {
            // The week's trips and time beside the figure, so the card fits a 4×2 widget.
            Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
                Figure(d.value, d.unit, text, 28)
                Spacer(GlanceModifier.defaultWeight())
                Text(d.short, GlanceModifier.padding(start = 12.dp, bottom = 6.dp), style = TextStyle(color = muted, fontSize = 13.sp), maxLines = 1)
            }
        }
        if (roomy && !compact && d.parked != null) {
            val parked = actionStartActivity(
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    .putExtra(MainActivity.EXTRA_OPEN_PARKED, true),
            )
            Row(GlanceModifier.fillMaxWidth().padding(bottom = 6.dp).clickable(parked), verticalAlignment = Alignment.CenterVertically) {
                Box(GlanceModifier.size(20.dp).background(ImageProvider(R.drawable.widget_badge)), contentAlignment = Alignment.Center) {
                    Text("P", style = TextStyle(color = white, fontSize = 12.sp, fontWeight = FontWeight.Bold))
                }
                Text(d.parked, GlanceModifier.defaultWeight().padding(start = 10.dp, end = 6.dp), style = TextStyle(color = text, fontSize = 14.sp, fontWeight = FontWeight.Medium), maxLines = 1)
                Image(ImageProvider(R.drawable.ic_widget_chevron), null, GlanceModifier.size(18.dp), colorFilter = ColorFilter.tint(muted))
            }
        }
        Spacer(GlanceModifier.defaultWeight())
        if (compact) {
            Row(GlanceModifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
                RoundButton(R.drawable.widget_button_round, R.drawable.ic_widget_record, onAccent, context.getString(R.string.start_drive), start)
            }
        } else {
            WideButton(R.drawable.widget_button, R.drawable.ic_widget_record, context.getString(R.string.start_drive), onAccent, start)
        }
    }
}

@Composable
private fun Recording(live: WidgetLive, compact: Boolean, open: Action) {
    val context = LocalContext.current
    val stop = actionRunCallback<StopDriveAction>()
    Column(
        GlanceModifier.fillMaxSize().background(ImageProvider(R.drawable.widget_drive)).cornerRadius(28.dp).clickable(open)
            .padding(horizontal = if (compact) 14.dp else 20.dp, vertical = 10.dp),
    ) {
        Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Image(ImageProvider(R.drawable.widget_dot), null, GlanceModifier.size(8.dp))
            Text(live.status, GlanceModifier.defaultWeight().padding(start = 8.dp), style = TextStyle(color = driveText, fontSize = 13.sp, fontWeight = FontWeight.Medium), maxLines = 1)
            if (!compact && live.signal != null) Text(live.signal, style = TextStyle(color = driveMuted, fontSize = 12.sp, fontWeight = FontWeight.Medium), maxLines = 1)
        }
        Figure(live.value, live.unit, driveText, 30)
        Text(live.line, style = TextStyle(color = driveMuted, fontSize = 13.sp), maxLines = 1)
        Spacer(GlanceModifier.defaultWeight())
        if (compact) {
            Row(GlanceModifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
                RoundButton(R.drawable.widget_stop_round, R.drawable.ic_widget_stop, driveText, context.getString(R.string.stop_drive), stop)
            }
        } else {
            WideButton(R.drawable.widget_stop, R.drawable.ic_widget_stop, context.getString(R.string.stop_drive), driveText, stop)
        }
    }
}

@Composable
private fun Low(d: WidgetData, open: Action) {
    val context = LocalContext.current
    val live = d.live
    Row(
        GlanceModifier.fillMaxSize().background(ImageProvider(if (live == null) R.drawable.widget_card else R.drawable.widget_drive)).cornerRadius(28.dp)
            .clickable(open).padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(GlanceModifier.defaultWeight()) {
            if (live == null) {
                Text(context.getString(R.string.this_week).uppercase(), style = TextStyle(color = label, fontSize = 11.sp, fontWeight = FontWeight.Bold), maxLines = 1)
                Figure(d.value, d.unit, text, 30)
                Text(d.line, style = TextStyle(color = muted, fontSize = 13.sp), maxLines = 1)
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Image(ImageProvider(R.drawable.widget_dot), null, GlanceModifier.size(8.dp))
                    Text(live.status, GlanceModifier.padding(start = 8.dp), style = TextStyle(color = driveText, fontSize = 13.sp, fontWeight = FontWeight.Medium), maxLines = 1)
                }
                Figure(live.value, live.unit, driveText, 30)
                Text(live.line, style = TextStyle(color = driveMuted, fontSize = 13.sp), maxLines = 1)
            }
        }
        if (live == null) {
            val start = actionStartActivity(Intent(context, WidgetStartActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            RoundButton(R.drawable.widget_button_round, R.drawable.ic_widget_record, onAccent, context.getString(R.string.start_drive), start)
        } else {
            RoundButton(R.drawable.widget_stop_round, R.drawable.ic_widget_stop, driveText, context.getString(R.string.stop_drive), actionRunCallback<StopDriveAction>())
        }
    }
}

/** "46.4 km": the number large, the unit smaller on the same baseline. */
@Composable
private fun Figure(value: String, unit: String, color: ColorProvider, size: Int) {
    Row(verticalAlignment = Alignment.Bottom) {
        Text(value, style = TextStyle(color = color, fontSize = size.sp, fontWeight = FontWeight.Bold), maxLines = 1)
        Text(" $unit", GlanceModifier.padding(bottom = (size / 8).dp), style = TextStyle(color = color, fontSize = 16.sp, fontWeight = FontWeight.Medium), maxLines = 1)
    }
}

@Composable
private fun WideButton(back: Int, icon: Int, label: String, color: ColorProvider, action: Action) {
    Row(
        GlanceModifier.fillMaxWidth().height(40.dp).background(ImageProvider(back)).cornerRadius(26.dp).clickable(action),
        verticalAlignment = Alignment.CenterVertically, horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Image(ImageProvider(icon), null, GlanceModifier.size(18.dp), colorFilter = ColorFilter.tint(color))
        Spacer(GlanceModifier.width(8.dp))
        Text(label, style = TextStyle(color = color, fontSize = 15.sp, fontWeight = FontWeight.Bold), maxLines = 1)
    }
}

@Composable
private fun RoundButton(back: Int, icon: Int, color: ColorProvider, label: String, action: Action) {
    Box(
        GlanceModifier.size(52.dp).background(ImageProvider(back)).cornerRadius(26.dp).clickable(action).semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Image(ImageProvider(icon), label, GlanceModifier.size(22.dp), colorFilter = ColorFilter.tint(color))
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
        textSize = 20f * density
        this.color = color
    }
    val name = context.getString(R.string.brand_name)
    val fm = p.fontMetrics
    val w = wordmarkWidth(p, name).toInt() + 2
    val h = (fm.descent - fm.ascent).toInt() + 2
    return createBitmap(w, h).also {
        Canvas(it).drawWordmark(context, name, 0f, -fm.ascent, p, context.getColor(R.color.accent))
    }
}
