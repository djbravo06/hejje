package com.canis.hejje.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.canis.hejje.R
import com.canis.hejje.ui.theme.LocalPalette

/**
 * A section title with an ⓘ that shows how the section's figures are measured. The explanation
 * stays out of the way until asked for, so sections read as figures first.
 */
@Composable
fun InfoTitle(text: String, note: String?, modifier: Modifier = Modifier) {
    var open by rememberSaveable(text) { mutableStateOf(false) }
    Column(modifier.fillMaxWidth().padding(top = 14.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text, style = MaterialTheme.typography.labelMedium, color = LocalPalette.current.accentText,
                modifier = Modifier.weight(1f).padding(vertical = 14.dp).semantics { heading() },
            )
            if (note != null) {
                IconButton(onClick = { open = !open }) {
                    Icon(HejjeIcons.Info, stringResource(R.string.info_about, text), Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (note != null) {
            AnimatedVisibility(open) {
                Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 8.dp))
            }
        }
    }
}
