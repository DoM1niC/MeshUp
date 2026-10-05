package eu.threedns.meshup.ui.settings

import androidx.compose.foundation.verticalScroll
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Colorize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.threedns.meshup.R
import eu.threedns.meshup.data.AppSettings
import eu.threedns.meshup.ui.components.CropShape
import eu.threedns.meshup.ui.components.chatWallpaper
import eu.threedns.meshup.ui.components.rememberLocalImage
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.theme.ACCENT_PRESETS
import eu.threedns.meshup.ui.theme.Azure
import eu.threedns.meshup.ui.theme.MeshTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Akzentfarbe: 3DNS-Blau, Voreinstellungen, eigene Farbe oder Material You vom System. */
@Composable
fun ThemeColorSection(settings: AppSettings, scope: CoroutineScope) {
    val s = LocalContainer.current.settings
    val dynamicAvailable = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    var custom by remember { mutableStateOf(false) }
    SectionHeader(stringResource(R.string.settings_color))
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(enabled = dynamicAvailable) { scope.launch { s.setDynamicColor(!settings.dynamicColor) } }
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.settings_dynamic_color), style = MaterialTheme.typography.bodyLarge)
            Text(
                stringResource(if (dynamicAvailable) R.string.settings_dynamic_color_summary else R.string.settings_dynamic_color_unavailable),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = settings.dynamicColor && dynamicAvailable, onCheckedChange = { scope.launch { s.setDynamicColor(it) } }, enabled = dynamicAvailable)
    }
    val enabled = !(settings.dynamicColor && dynamicAvailable)
    Row(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        ACCENT_PRESETS.forEach { (label, argb) ->
            val color = if (argb == 0) Azure.A500 else Color(argb)
            Swatch(color, selected = enabled && settings.accentColor == argb, enabled = enabled, label = stringResource(label)) {
                scope.launch { s.setAccentColor(argb) }
            }
        }
        val isCustom = settings.accentColor != 0 && ACCENT_PRESETS.none { it.argb == settings.accentColor }
        Box(
            Modifier
                .size(44.dp)
                .clip(CircleShape)
                .background(Brush.sweepGradient(listOf(Color.Red, Color.Yellow, Color.Green, Color.Cyan, Color.Blue, Color.Magenta, Color.Red)))
                .then(if (isCustom && enabled) Modifier.border(3.dp, MaterialTheme.colorScheme.onSurface, CircleShape) else Modifier)
                .clickable(enabled = enabled) { custom = true },
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Outlined.Colorize, stringResource(R.string.settings_custom_color), tint = Color.White) }
    }
    Text(
        stringResource(if (enabled) R.string.settings_accent_info else R.string.settings_accent_dynamic_info),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
    )
    if (custom) {
        CustomColorDialog(initial = if (settings.accentColor != 0) Color(settings.accentColor) else Azure.A500, onDismiss = { custom = false }) { color ->
            custom = false
            scope.launch { s.setAccentColor(color.toArgb()) }
        }
    }
}

@Composable
private fun Swatch(color: Color, selected: Boolean, enabled: Boolean, label: String, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.widthIn(min = 52.dp)) {
        Box(
            Modifier
                .size(44.dp)
                .clip(CircleShape)
                .background(if (enabled) color else color.copy(alpha = 0.35f))
                .then(if (selected) Modifier.border(3.dp, MaterialTheme.colorScheme.onSurface, CircleShape) else Modifier)
                .clickable(enabled = enabled, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) Icon(Icons.Filled.Check, null, tint = if (color.luminance() > 0.5f) Color.Black else Color.White)
        }
        Text(label, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp), maxLines = 1)
    }
}

/** Eigene Farbe über Farbton, Sättigung und Helligkeit. */
@Composable
private fun CustomColorDialog(initial: Color, onDismiss: () -> Unit, onPick: (Color) -> Unit) {
    val hsv = remember {
        FloatArray(3).also { android.graphics.Color.colorToHSV(initial.toArgb(), it) }
    }
    val hue = remember { SliderState(hsv[0], trackRange = 0f..359f) }
    val sat = remember { SliderState(hsv[1].coerceIn(0.3f, 1f), trackRange = 0.3f..1f) }
    val brightness = remember { SliderState(hsv[2].coerceIn(0.35f, 0.95f), trackRange = 0.35f..0.95f) }
    val color = Color(android.graphics.Color.HSVToColor(floatArrayOf(hue.value, sat.value, brightness.value)))
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_custom_color)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(56.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(color),
                    contentAlignment = Alignment.Center,
                ) { Text(stringResource(R.string.settings_color_preview), color = if (color.luminance() > 0.5f) Color.Black else Color.White, fontWeight = FontWeight.SemiBold) }
                Spacer(Modifier.height(16.dp))
                Text(stringResource(R.string.settings_color_hue), style = MaterialTheme.typography.labelLarge)
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(8.dp)
                        .clip(RoundedCornerShape(50))
                        .background(Brush.horizontalGradient((0..6).map { Color(android.graphics.Color.HSVToColor(floatArrayOf(it * 60f, 1f, 1f))) })),
                )
                Slider(state = hue, onValueChange = { hue.value = it })
                Text(stringResource(R.string.settings_color_saturation), style = MaterialTheme.typography.labelLarge)
                Slider(state = sat, onValueChange = { sat.value = it })
                Text(stringResource(R.string.settings_color_brightness), style = MaterialTheme.typography.labelLarge)
                Slider(state = brightness, onValueChange = { brightness.value = it })
            }
        },
        confirmButton = { TextButton(onClick = { onPick(color) }) { Text(stringResource(R.string.settings_apply)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.settings_cancel)) } },
    )
}

/** Chat-Hintergrund: Muster, eigenes Bild (zugeschnitten) und Abdunkeln im dunklen Design. */
@Composable
fun WallpaperSection(settings: AppSettings, scope: CoroutineScope) {
    val container = LocalContainer.current
    val s = container.settings
    val picker = rememberImagePicker { _, bitmap ->
        scope.launch {
            val path = withContext(Dispatchers.IO) { container.media.saveWallpaper(bitmap) }
            s.setWallpaper(path)
        }
    }
    SectionHeader(stringResource(R.string.settings_wallpaper))
    val image = rememberLocalImage(settings.wallpaperPath, 900)
    val colors = MeshTheme.chat
    // Vorschau mit zwei Sprechblasen auf dem gewählten Hintergrund.
    Box(
        Modifier
            .padding(horizontal = 20.dp, vertical = 8.dp)
            .fillMaxWidth()
            .height(180.dp)
            .clip(RoundedCornerShape(20.dp))
            .chatWallpaper(image = image, pattern = settings.wallpaperPattern, dim = settings.wallpaperDim / 100f),
    ) {
        Column(Modifier.padding(14.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                stringResource(R.string.settings_wallpaper_preview_incoming),
                color = colors.onBubble,
                modifier = Modifier.background(colors.bubbleIn, RoundedCornerShape(10.dp)).padding(horizontal = 12.dp, vertical = 8.dp),
            )
            Text(
                stringResource(R.string.settings_wallpaper_preview_outgoing),
                color = colors.onBubble,
                modifier = Modifier
                    .align(Alignment.End)
                    .background(colors.bubbleOut, RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedButton(onClick = { picker.pick(CropShape.WALLPAPER) }, shape = RoundedCornerShape(50), modifier = Modifier.weight(1f)) { Text(stringResource(R.string.settings_wallpaper_choose)) }
        if (settings.wallpaperPath != null) {
            OutlinedButton(
                onClick = {
                    scope.launch {
                        withContext(Dispatchers.IO) { container.media.deleteWallpaper() }
                        s.setWallpaper(null)
                    }
                },
                shape = RoundedCornerShape(50),
                modifier = Modifier.weight(1f),
            ) { Text(stringResource(R.string.settings_default)) }
        }
    }
    if (settings.wallpaperPath == null) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable { scope.launch { s.setWallpaperPattern(!settings.wallpaperPattern) } }
                .padding(horizontal = 20.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.settings_wallpaper_pattern), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Switch(checked = settings.wallpaperPattern, onCheckedChange = { scope.launch { s.setWallpaperPattern(it) } })
        }
    } else {
        Text(stringResource(R.string.settings_wallpaper_dim, settings.wallpaperDim), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(start = 20.dp, top = 8.dp))
        val dim = remember(settings.wallpaperDim) { SliderState(settings.wallpaperDim.toFloat(), trackRange = 0f..80f) }
        Slider(
            state = dim,
            onValueChange = { dim.value = it },
            onValueChangeFinished = { scope.launch { s.setWallpaperDim(dim.value.toInt()) } },
            modifier = Modifier.padding(horizontal = 20.dp),
        )
    }
}

@Composable
private fun SectionHeader(text: String) {
    Spacer(Modifier.width(1.dp))
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 4.dp),
    )
}
