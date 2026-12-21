package com.canis.hejje.ui.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.toColorInt
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.canis.hejje.R
import com.canis.hejje.auto.CarSkin
import com.canis.hejje.auto.SkinColors
import com.canis.hejje.data.SettingsData
import com.canis.hejje.ui.components.HejjeTopBar
import com.canis.hejje.ui.components.LocalContainer
import com.canis.hejje.ui.components.ScreenPadding
import com.canis.hejje.ui.theme.LocalPalette
import kotlinx.coroutines.launch

/** Settings › Display › Android Auto map: the style, how the map turns, 3D, and which places show on it. */
@Composable
fun CarMapSettingsScreen(onBack: () -> Unit) {
    val container = LocalContainer.current
    val s by container.settings.data.collectAsStateWithLifecycle()
    val zones by container.db.zones().observe().collectAsStateWithLifecycle(emptyList())
    val scope = rememberCoroutineScope()
    fun set(change: (SettingsData) -> SettingsData) { scope.launch { container.settings.update(change) } }
    val dark = LocalPalette.current.isDark
    val selected = CarSkin.of(s.carSkin)

    Column(Modifier.fillMaxSize()) {
        HejjeTopBar(stringResource(R.string.car_map_title), onBack = onBack)
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
            item {
                SectionLabel(R.string.car_style)
                Text(
                    stringResource(R.string.car_map_style_summary), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = ScreenPadding, vertical = 2.dp),
                )
            }
            // Two swatches a row: each a small drawing in the skin's own colours.
            items(CarSkin.entries.chunked(2)) { row ->
                Row(Modifier.fillMaxWidth().padding(horizontal = ScreenPadding, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    row.forEach { skin ->
                        SkinSwatch(skin, skin.colors(dark), skin == selected, Modifier.weight(1f)) { set { it.copy(carSkin = skin.key) } }
                    }
                    if (row.size == 1) Column(Modifier.weight(1f)) {}
                }
            }
            item {
                SectionLabel(R.string.car_map_view)
                SwitchRow(stringResource(R.string.car_map_turns), stringResource(R.string.car_map_turns_summary), !s.carNorthUp) { v -> set { it.copy(carNorthUp = !v) } }
                SwitchRow(stringResource(R.string.car_map_3d), stringResource(R.string.car_map_3d_summary), s.car3d) { v -> set { it.copy(car3d = v) } }
                SectionLabel(R.string.car_map_places)
                if (zones.isEmpty()) {
                    Text(
                        stringResource(R.string.car_map_places_none), style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = ScreenPadding, vertical = 8.dp),
                    )
                }
            }
            items(zones, key = { it.id }) { z ->
                SwitchRow(z.name, null, z.id !in s.carHiddenPlaces) { show ->
                    set { it.copy(carHiddenPlaces = if (show) it.carHiddenPlaces - z.id else it.carHiddenPlaces + z.id) }
                }
            }
        }
    }
}

@Composable
private fun SectionLabel(text: Int) {
    Text(
        stringResource(text).uppercase(), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = ScreenPadding).padding(top = 20.dp, bottom = 6.dp),
    )
}

/** A skin as a tiny map: water, a park, streets, a main road, a motorway, the drive so far and a place. */
@Composable
private fun SkinSwatch(skin: CarSkin, c: SkinColors, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val accent = LocalPalette.current.accent
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier.semantics { this.selected = selected }.clip(shape)
            .border(if (selected) 2.5.dp else 1.dp, if (selected) accent else MaterialTheme.colorScheme.outlineVariant, shape)
            .clickable(role = Role.RadioButton, onClick = onClick),
    ) {
        Canvas(Modifier.fillMaxWidth().aspectRatio(1.6f)) {
            fun col(hex: String) = Color(hex.toColorInt())
            val w = size.width; val h = size.height
            drawRect(col(c.background))
            drawCircle(col(c.water), radius = h * .45f, center = Offset(w * .92f, h * .05f))
            drawRoundRect(col(c.green), topLeft = Offset(w * .06f, h * .58f), size = androidx.compose.ui.geometry.Size(w * .26f, h * .3f),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(8f, 8f))
            val minor = col(c.roadMinor)
            for (x in listOf(.22f, .5f, .76f)) drawLine(minor, Offset(w * x, 0f), Offset(w * x - w * .08f, h), strokeWidth = h * .045f)
            drawLine(minor, Offset(0f, h * .3f), Offset(w, h * .22f), strokeWidth = h * .045f)
            c.casing?.let { drawLine(col(it), Offset(0f, h * .64f), Offset(w, h * .46f), strokeWidth = h * .12f) }
            if (c.glow) drawLine(col(c.roadMajor).copy(alpha = .35f), Offset(0f, h * .64f), Offset(w, h * .46f), strokeWidth = h * .2f)
            drawLine(col(c.roadMajor), Offset(0f, h * .64f), Offset(w, h * .46f), strokeWidth = h * .08f)
            c.casing?.let { drawLine(col(it), Offset(w * .62f, 0f), Offset(w * .9f, h), strokeWidth = h * .14f) }
            if (c.glow) drawLine(col(c.motorway).copy(alpha = .35f), Offset(w * .62f, 0f), Offset(w * .9f, h), strokeWidth = h * .22f)
            drawLine(col(c.motorway), Offset(w * .62f, 0f), Offset(w * .9f, h), strokeWidth = h * .1f)
            val route = Path().apply { moveTo(w * .1f, h * .95f); lineTo(w * .28f, h * .6f); lineTo(w * .46f, h * .57f) }
            drawPath(route, col(c.routeCasing), style = Stroke(h * .1f, cap = StrokeCap.Round))
            drawPath(route, col(c.route), style = Stroke(h * .06f, cap = StrokeCap.Round))
            drawCircle(col(c.halo), radius = h * .065f, center = Offset(w * .4f, h * .25f))
            drawCircle(col(c.place), radius = h * .045f, center = Offset(w * .4f, h * .25f))
        }
        Text(
            stringResource(skin.label), style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp).width(200.dp),
        )
    }
}
