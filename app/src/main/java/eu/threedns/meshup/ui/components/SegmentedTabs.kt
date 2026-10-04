package eu.threedns.meshup.ui.components

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * Reiter als Segmente wie in Element X (Material-3-Segmented-Buttons) statt der klassischen Reiterleiste mit
 * Unterstrich: eine Pille über die volle Breite mit Rand zum Bildschirm, das gewählte Segment gefüllt und mit Häkchen,
 * die anderen nur umrandet.
 *
 * Gewählt ist im dunklen Design hell gefüllt mit dunkler Schrift (wie in Element X und wie der runde Knopf unten
 * rechts), im hellen in der Akzentfarbe mit weißer Schrift – auch mit Farben vom System (Material You).
 *
 * Für zwei bis vier kurze Beschriftungen gedacht; bei mehr Optionen werden die Segmente zu schmal – dort bleiben
 * Chips (Filter der Chatliste) bzw. Symbolleisten (Emoji-Gruppen).
 *
 * TalkBack liest die Segmente als Reiter („ausgewählt, Reiter“) wie zuvor die Reiterleiste, nicht als Optionsfelder
 * (so setzt sie [SegmentedButton] von sich aus).
 */
@Composable
fun MeshSegmentedTabs(
    options: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.surface.luminance() < 0.5f
    val fill = if (dark) scheme.onSurface else scheme.primary
    val onFill = if (dark) scheme.surface else scheme.onPrimary
    val colors = SegmentedButtonDefaults.colors(
        activeContainerColor = fill,
        activeContentColor = onFill,
        // Rand in der Füllfarbe: Das gewählte Segment wirkt als eine Fläche, ohne dunklen Strich drumherum.
        activeBorderColor = fill,
        inactiveContainerColor = Color.Transparent,
        inactiveContentColor = scheme.onSurface,
        inactiveBorderColor = scheme.outline,
    )
    SingleChoiceSegmentedButtonRow(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        options.forEachIndexed { index, label ->
            SegmentedButton(
                selected = index == selected,
                onClick = { if (index != selected) onSelect(index) },
                shape = SegmentedButtonDefaults.itemShape(index = index, count = options.size),
                colors = colors,
                // Außen gesetzt, damit es die Rolle „Optionsfeld“ aus SegmentedButton überschreibt.
                modifier = Modifier.semantics { role = Role.Tab },
                label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            )
        }
    }
}
