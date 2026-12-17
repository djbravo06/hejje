package com.canis.hejje.ui.trips

import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.canis.hejje.R
import com.canis.hejje.data.SettingsData
import com.canis.hejje.domain.Formatter
import com.canis.hejje.domain.Totals
import com.canis.hejje.food.NextStop
import com.canis.hejje.recording.LiveState
import com.canis.hejje.recording.TraceState
import com.canis.hejje.ui.components.HejjeIcons
import com.canis.hejje.ui.theme.Wordmark
import com.canis.hejje.ui.theme.LocalPalette
import com.canis.hejje.ui.theme.LocalReduceMotion
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.roundToInt

/** Colours of the cluster: a dark dashboard in the dark theme, a light one in the light theme. */
internal class DashColors(
    val panelTop: Color,
    val panelBottom: Color,
    val edge: Color,
    val highlight: Color,
    val text: Color,
    val muted: Color,
    val accent: Color,
    val window: Color,
    val drumLight: Color,
    val drumDark: Color,
    /** Shadow inside the top edge of recessed parts (chips, odometer window). */
    val recess: Color,
    val glare: Color,
    val lip: Color,
    /** Drum shading towards its top and bottom edges, and the shine across its middle. */
    val drumShade: Color,
    val drumShine: Color,
    val wordShadow: Shadow?,
    val panelAmbient: Color,
    val panelSpot: Color,
    /** Face of the compass, and the unlit part of the speedometer's scale. */
    val dial: Color,
    val track: Color,
)

internal val DarkDash = DashColors(
    panelTop = Color(0xFF24282C), panelBottom = Color(0xFF15181A),
    edge = Color.White.copy(alpha = 0.06f), highlight = Color.White.copy(alpha = 0.08f),
    text = Color(0xFFECE9E6), muted = Color(0xFF8E8984), accent = Color(0xFFFF7A33),
    window = Color(0xFF0B0C0D), drumLight = Color(0xFF3A3F45), drumDark = Color(0xFF1A1D20),
    recess = Color.Black.copy(alpha = 0.55f), glare = Color.White.copy(alpha = 0.13f), lip = Color.White.copy(alpha = 0.06f),
    drumShade = Color.Black.copy(alpha = 0.65f), drumShine = Color.White.copy(alpha = 0.07f),
    wordShadow = Shadow(Color.Black.copy(alpha = 0.6f), Offset(0f, 3f), 6f),
    panelAmbient = Color.Black.copy(alpha = 0.2f), panelSpot = Color.Black.copy(alpha = 0.35f),
    dial = Color(0xFF1B1E21), track = Color(0xFF2C3034),
)

internal val LightDash = DashColors(
    panelTop = Color(0xFFFFFFFF), panelBottom = Color(0xFFF3F0EC),
    edge = Color.Black.copy(alpha = 0.07f), highlight = Color.White,
    text = Color(0xFF1E1C1A), muted = Color(0xFF77706A), accent = Color(0xFFE8590C),
    window = Color(0xFFE9E5E0), drumLight = Color(0xFFFFFFFF), drumDark = Color(0xFFE0DBD5),
    recess = Color.Black.copy(alpha = 0.10f), glare = Color.White.copy(alpha = 0.45f), lip = Color.White,
    drumShade = Color.Black.copy(alpha = 0.16f), drumShine = Color.White.copy(alpha = 0.5f),
    wordShadow = null,
    panelAmbient = Color.Black.copy(alpha = 0.10f), panelSpot = Color.Black.copy(alpha = 0.18f),
    dial = Color(0xFFEEEAE5), track = Color(0xFFDDD7D0),
)

internal val Dash: DashColors
    @Composable @ReadOnlyComposable get() = if (LocalPalette.current.isDark) DarkDash else LightDash

/**
 * Top of the Trips tab. Parked: this week's distance, where the car is and a labelled Start.
 * While a drive is recorded it becomes the dark drive card: one big speed figure and little else.
 */
@Composable
fun InstrumentCluster(
    week: Totals,
    settings: SettingsData,
    live: LiveState?,
    f: Formatter,
    onParked: () -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
    parkedPlace: String? = null,
    next: NextStop? = null,
    obd: com.canis.hejje.obd.ObdLive? = null,
    onVehicle: () -> Unit = {},
) {
    val radius = 24.dp
    val shape = RoundedCornerShape(radius)
    val dash = Dash
    // Kept while the drive card fades out after the drive ends.
    var lastLive by remember { mutableStateOf(live) }
    if (live != null) lastLive = live
    val driving = live != null
    Box(
        modifier.fillMaxWidth()
            // A soft, short shadow that fades out within the spacing around the panel.
            .shadow(6.dp, shape, ambientColor = dash.panelAmbient, spotColor = dash.panelSpot)
            .clip(shape)
            .background(if (driving) SolidColor(Drive.panel) else Brush.verticalGradient(listOf(Dash.panelTop, Dash.panelBottom)))
            .border(1.dp, if (driving) Drive.edge else Dash.edge, shape)
            .drawBehind {
                // A thin light edge along the top, as on a raised panel.
                if (!driving) {
                    val inset = radius.toPx()
                    drawLine(dash.highlight, Offset(inset, 1f), Offset(size.width - inset, 1f), 1.dp.toPx())
                }
            }
            .animateContentSize(tween(if (LocalReduceMotion.current) 0 else 450, easing = FastOutSlowInEasing)),
    ) {
        Crossfade(driving, label = "cluster") { recording ->
            val shown = lastLive
            if (recording && shown != null) DriveCard(shown, next, f, onStop, obd, settings.car(shown.vehicleId).maxRpm, settings.vehicle(shown.vehicleId), onVehicle)
            else IdleCard(week, settings, parkedPlace, f, onParked, onStart)
        }
    }
}

internal val chipText = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium, lineHeight = 16.sp, fontFeatureSettings = "tnum")

@Composable
internal fun Chip(onClick: (() -> Unit)? = null, description: String? = null, content: @Composable RowScope.() -> Unit) {
    val clickable = if (onClick != null) {
        Modifier.clickable(onClick = onClick).semantics(mergeDescendants = true) {
            role = Role.Button
            if (description != null) contentDescription = description
        }
    } else Modifier.semantics(mergeDescendants = true) {}
    val dash = Dash
    Row(
        Modifier.clip(CircleShape).background(Dash.window).then(clickable)
            .drawWithContent {
                drawContent()
                // Recessed look: a soft shadow along the inside top edge.
                drawRect(Brush.verticalGradient(listOf(dash.recess, Color.Transparent), endY = 6.dp.toPx()))
            }
            .heightIn(min = 34.dp).padding(start = 7.dp, end = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
        content = content,
    )
}

/** A warning-light style indicator, e.g. the lit "P" for the parked car. */
@Composable
internal fun Indicator(letter: String, lit: Boolean) {
    val shape = RoundedCornerShape(6.dp)
    Box(
        Modifier.size(20.dp)
            .then(if (lit) Modifier.shadow(8.dp, shape, ambientColor = Dash.accent, spotColor = Dash.accent) else Modifier)
            .background(if (lit) Dash.accent else Color.Transparent, shape),
        contentAlignment = Alignment.Center,
    ) { Text(letter, style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium), color = Color.White) }
}

/**
 * Rolling odometer. Three whole-number drums (four from 1000 up) and an orange tenths drum. It
 * rolls up when first shown and, after a drive, only the drums that change turn, like a real one.
 */
@Composable
internal fun Odometer(distanceM: Double, f: Formatter, rolling: Boolean, label: String? = null) {
    // Completed tenths, as a real odometer reads: every drum rests on a whole digit. While driving
    // the tenths drum rolls on one step every 100 m, and a drum above turns only as the one below
    // goes from 9 to 0.
    val value = (floor((distanceM / if (f.miles) 1609.344 else 1000.0) * 10).coerceIn(0.0, 99_999.0) / 10).toFloat()
    val reduceMotion = LocalReduceMotion.current
    var settled by rememberSaveable { mutableFloatStateOf(0f) }
    val anim = remember { Animatable(if (reduceMotion) value else settled) }
    LaunchedEffect(value) {
        when {
            reduceMotion -> anim.snapTo(value)
            // While driving: a short roll each time another 100 m is done.
            value >= anim.value -> anim.animateTo(value, tween(if (rolling) STEP_ROLL_MS else 900, easing = FastOutSlowInEasing))
            // An odometer never turns back. A lower total (a trip deleted, or a drive that is still being
            // saved) is shown after a pause, without rolling backwards.
            else -> {
                delay(HOLD_LOWER_MS)
                anim.snapTo(value)
            }
        }
        settled = value
    }
    val wholeDrums = if (value >= 999f) 4 else 3
    val small = wholeDrums == 4
    val positions = odometerPositions(anim.value, wholeDrums)
    val unit = (if (f.miles) f.labels.mi else f.labels.km).uppercase(LocalConfiguration.current.locales[0])
    val description = label ?: stringResource(R.string.cluster_odometer_description, f.distance(distanceM))
    val dash = Dash
    Row(
        Modifier.clip(RoundedCornerShape(12.dp)).background(Dash.window)
            .drawWithContent {
                drawContent()
                // Recessed window: shadow inside the top edge, glass glare, light lower lip.
                drawRect(Brush.verticalGradient(listOf(dash.recess, Color.Transparent), endY = 8.dp.toPx()))
                val glare = Size(size.width - 12.dp.toPx(), size.height * 0.42f)
                drawRoundRect(
                    Brush.verticalGradient(listOf(dash.glare, Color.Transparent), startY = 4.dp.toPx(), endY = 4.dp.toPx() + glare.height),
                    topLeft = Offset(6.dp.toPx(), 4.dp.toPx()), size = glare, cornerRadius = CornerRadius(8.dp.toPx()),
                )
                drawLine(dash.lip, Offset(12.dp.toPx(), size.height - 1f), Offset(size.width - 12.dp.toPx(), size.height - 1f))
            }
            .padding(horizontal = 8.dp, vertical = 6.dp)
            .clearAndSetSemantics { contentDescription = description },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        for (i in wholeDrums downTo 1) Drum(positions[i], small, tenths = false)
        Box(Modifier.align(Alignment.Bottom).padding(bottom = 6.dp).size(4.dp).background(Dash.text.copy(alpha = 0.7f), CircleShape))
        Drum(positions[0], small, tenths = true)
        Text(
            unit, style = TextStyle(fontSize = 10.sp, fontWeight = FontWeight.Medium, letterSpacing = 1.sp), color = Dash.muted,
            maxLines = 1, softWrap = false,
            modifier = Modifier.align(Alignment.Bottom).padding(start = 3.dp, bottom = 3.dp),
        )
    }
}

/**
 * Drum positions for [value], index 0 = tenths, 1 = ones, 2 = tens and so on. Like a mechanical
 * odometer, a drum only turns while the drum below it goes from 9 to 0.
 */
/** How long the roll to the next tenth takes while driving, and how long a lower total waits. */
private const val STEP_ROLL_MS = 450
private const val HOLD_LOWER_MS = 10_000L

internal fun odometerPositions(value: Float, wholeDrums: Int): FloatArray {
    val out = FloatArray(wholeDrums + 1)
    // 376.4 is stored as 376.39999…: treat a hair's breadth from a digit as that digit, so drums rest square.
    out[0] = ((value * 10f) % 10f).let { val r = round(it); if (abs(it - r) < 0.003f) r % 10f else it }
    for (i in 1..wholeDrums) {
        val base = floor(value / 10f.pow(i - 1)) % 10f
        val below = out[i - 1]
        out[i] = base + if (below > 9f) below - 9f else 0f
    }
    return out
}

@Composable
private fun Drum(position: Float, small: Boolean, tenths: Boolean) {
    val width: Dp = if (small) 22.dp else 26.dp
    val height: Dp = if (small) 36.dp else 40.dp
    val density = LocalDensity.current
    // A fixed graphic: the digits do not grow with the font-size setting (the whole odometer is read aloud instead).
    val digitSize = with(density) { (if (small) 22.dp else 25.dp).toSp() }
    val digit = floor(position).toInt().mod(10)
    val fraction = position - floor(position)
    val dash = Dash
    val style = TextStyle(
        fontSize = digitSize, fontWeight = FontWeight.Medium, fontFeatureSettings = "tnum",
        color = if (tenths) Color.White else Dash.text,
        shadow = if (tenths) Shadow(Color(0x99FFB478), Offset.Zero, 10f) else null,
    )
    Box(
        Modifier.size(width, height).clip(RoundedCornerShape(5.dp))
            .background(
                if (tenths) Brush.horizontalGradient(listOf(Dash.accent, Dash.accent))
                else Brush.horizontalGradient(listOf(Dash.drumDark, Dash.drumLight, Dash.drumDark)),
            ),
    ) {
        Column(
            Modifier.wrapContentHeight(Alignment.Top, unbounded = true)
                .offset { IntOffset(0, -(fraction * height.toPx()).roundToInt()) },
        ) {
            for (d in listOf(digit, (digit + 1) % 10)) {
                Box(Modifier.size(width, height), contentAlignment = Alignment.Center) { Text(d.toString(), style = style) }
            }
        }
        // Curved-drum shading: darker towards the top and bottom edges, a soft shine across the middle.
        Box(
            Modifier.size(width, height).drawBehind {
                val dark = if (tenths) Color.Black.copy(alpha = 0.45f) else dash.drumShade
                drawRect(
                    Brush.verticalGradient(
                        0f to dark, 0.3f to Color.Transparent, 0.5f to (if (tenths) Color.White.copy(alpha = 0.16f) else dash.drumShine),
                        0.7f to Color.Transparent, 1f to dark,
                    ),
                )
            },
        )
    }
}
