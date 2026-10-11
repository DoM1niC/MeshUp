package eu.threedns.meshup.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.FormatColorReset
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.data.AppSettings
import eu.threedns.meshup.data.ChatWallpaperRules
import eu.threedns.meshup.ui.components.CropShape
import eu.threedns.meshup.ui.components.SettingsGroup
import eu.threedns.meshup.ui.components.SettingsItem
import eu.threedns.meshup.ui.components.SettingsNote
import eu.threedns.meshup.ui.components.SettingsSwitch
import eu.threedns.meshup.ui.components.chatWallpaper
import eu.threedns.meshup.ui.components.rememberWallpaperImage
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.settings.rememberImagePicker
import eu.threedns.meshup.ui.theme.MeshTheme
import kotlinx.coroutines.launch

/** Was der Hintergrund von [conversationId] gerade zeigt: der eigene des Chats (data.ChatWallpapers) oder der aus den Einstellungen. */
@Composable
fun rememberChatBackdrop(conversationId: String, settings: AppSettings): ChatWallpaperRules.Shown {
    val wallpapers = LocalContainer.current.chatWallpapers
    val all by wallpapers.byChat.collectAsStateWithLifecycle()
    val own = all[conversationId]
    return remember(own, settings.wallpaperPath, settings.wallpaperPattern, settings.wallpaperDim) {
        ChatWallpaperRules.shown(own, wallpapers.pathOf(own), settings.wallpaperPath, settings.wallpaperPattern, settings.wallpaperDim)
    }
}

/** Hintergrund eines Chats ([rememberChatBackdrop]) – Bild, Farbe oder Design, mit Muster und Abdunkeln. */
@Composable
fun Modifier.chatBackdrop(shown: ChatWallpaperRules.Shown): Modifier {
    val image = rememberWallpaperImage(shown.imagePath)
    return chatWallpaper(image = image, pattern = shown.pattern, dim = shown.dim, color = shown.color?.let { Color(it) })
}

/**
 * „Hintergrund“ eines Chats (Chat- bzw. Gruppeninfo, wie „Chat-Design“ bei WhatsApp): Vorschau mit zwei Blasen, eigenes Bild
 * (Zuschneide-Editor wie in den Einstellungen), Farbe, Muster und Abdunkeln – oder „Standard verwenden“. Wie der Hintergrund
 * in den Einstellungen nur auf diesem Gerät und für helles und dunkles Design zugleich.
 */
@Composable
fun ChatWallpaperScreen(conversationId: String, title: String) {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val scope = rememberCoroutineScope()
    val wallpapers = container.chatWallpapers
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    val all by wallpapers.byChat.collectAsStateWithLifecycle()
    val own = all[conversationId]
    val base = ChatWallpaperRules.base(conversationId, own, settings.wallpaperPattern, settings.wallpaperDim)
    val shown = rememberChatBackdrop(conversationId, settings)
    val picker = rememberImagePicker { _, bitmap -> scope.launch { wallpapers.setImage(conversationId, bitmap, base) } }
    fun save(change: (eu.threedns.meshup.data.db.ChatWallpaperEntity) -> eu.threedns.meshup.data.db.ChatWallpaperEntity) {
        scope.launch { wallpapers.save(change(base)) }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.settings_back)) } },
                title = {
                    Column {
                        Text(stringResource(R.string.chatwp_title))
                        Text(title, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                    }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
        ) {
            SettingsGroup(padTop = false) {
                SettingsItem(padded = false) {
                    WallpaperPreview(shown)
                    Row(
                        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 14.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        OutlinedButton(onClick = { picker.pick(CropShape.WALLPAPER) }, shape = RoundedCornerShape(50), modifier = Modifier.weight(1f)) {
                            Text(stringResource(R.string.settings_wallpaper_choose))
                        }
                        if (own != null) {
                            OutlinedButton(
                                onClick = { scope.launch { wallpapers.remove(conversationId) } },
                                shape = RoundedCornerShape(50),
                                modifier = Modifier.weight(1f),
                            ) { Text(stringResource(R.string.chatwp_use_default)) }
                        }
                    }
                }
            }
            SettingsGroup(stringResource(R.string.chatwp_color)) {
                SettingsItem(padded = false) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        // Ohne eigene Farbe: die des Designs (hell bzw. dunkel).
                        ColorSwatch(
                            color = MeshTheme.chat.wallpaper,
                            selected = own != null && own.image == null && own.color == null,
                            label = stringResource(R.string.chatwp_color_theme),
                            reset = true,
                        ) { save { it.copy(image = null, color = null) } }
                        ChatWallpaperRules.COLORS.forEach { argb ->
                            ColorSwatch(
                                color = Color(argb),
                                selected = own?.image == null && own?.color == argb,
                                label = null,
                            ) { save { it.copy(image = null, color = argb) } }
                        }
                    }
                }
            }
            SettingsGroup {
                if (shown.imagePath == null) {
                    SettingsSwitch(stringResource(R.string.settings_wallpaper_pattern), null, shown.pattern) { on -> save { it.copy(pattern = on) } }
                }
                if (shown.imagePath != null || shown.color != null) {
                    SettingsItem {
                        val dim = (shown.dim * 100).toInt()
                        Text(stringResource(R.string.settings_wallpaper_dim, dim), style = MaterialTheme.typography.bodyLarge)
                        val slider = remember(dim) { SliderState(dim.toFloat(), trackRange = 0f..ChatWallpaperRules.MAX_DIM.toFloat()) }
                        Slider(
                            state = slider,
                            onValueChange = { slider.value = it },
                            onValueChangeFinished = { save { w -> w.copy(dim = slider.value.toInt()) } },
                        )
                    }
                }
                SettingsNote(stringResource(R.string.chatwp_note), indent = false)
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

/** Vorschau wie in den Einstellungen: zwei Sprechblasen auf dem Hintergrund. */
@Composable
private fun WallpaperPreview(shown: ChatWallpaperRules.Shown) {
    val colors = MeshTheme.chat
    Box(
        Modifier
            .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp)
            .fillMaxWidth()
            .height(220.dp)
            .clip(RoundedCornerShape(20.dp))
            .chatBackdrop(shown),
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
}

@Composable
private fun ColorSwatch(color: Color, selected: Boolean, label: String?, reset: Boolean = false, onClick: () -> Unit) {
    val onColor = if (color.luminance() > 0.5f) Color.Black else Color.White
    Box(
        Modifier
            .size(44.dp)
            .clip(CircleShape)
            .background(color)
            .border(if (selected) 3.dp else 1.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        when {
            selected -> Icon(Icons.Filled.Check, label, tint = onColor)
            reset -> Icon(Icons.Outlined.FormatColorReset, label, tint = onColor.copy(alpha = 0.7f))
        }
    }
}
