package eu.threedns.meshup.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import eu.threedns.meshup.data.ThemeMode

/** Farben, die Material 3 nicht abdeckt: Chat-Hintergrund, Sprechblasen, Häkchen … */
@Immutable
data class ChatColors(
    val wallpaper: Color,
    val doodle: Color,
    val bubbleOut: Color,
    val bubbleIn: Color,
    val onBubble: Color,
    val metaOut: Color,
    val metaIn: Color,
    val tick: Color,
    val tickRead: Color,
    val quoteOut: Color,
    val quoteIn: Color,
    val dateChip: Color,
    val onDateChip: Color,
    val systemChip: Color,
    val onSystemChip: Color,
    val unreadBadge: Color,
    val onUnreadBadge: Color,
    val fab: Color,
    val onFab: Color,
    val title: Color,
    val online: Color,
    val missed: Color,
    val selection: Color,
    val inputBar: Color,
    val avatarPlaceholder: Color,
    val onAvatarPlaceholder: Color,
    val senderNames: List<Color>,
)

private val SenderNamesLight = listOf(
    Color(0xFF1F7AEC), Color(0xFFD62976), Color(0xFF00A884), Color(0xFFE26A00),
    Color(0xFF8E44AD), Color(0xFF009DE2), Color(0xFFC0392B), Color(0xFF2E8B57),
)

private val SenderNamesDark = listOf(
    Color(0xFF53BDEB), Color(0xFFFF72A1), Color(0xFF25D366), Color(0xFFFFA86F),
    Color(0xFFC58AF9), Color(0xFF6BCBEF), Color(0xFFFF6B6B), Color(0xFF7FD99B),
)

val LightChatColors = ChatColors(
    wallpaper = Color(0xFFEFEAE2),
    doodle = Color(0xFF9C8E7A).copy(alpha = 0.10f),
    bubbleOut = Color(0xFFD9FDD3),
    bubbleIn = Color(0xFFFFFFFF),
    onBubble = Color(0xFF111B21),
    metaOut = Color(0xFF667781),
    metaIn = Color(0xFF667781),
    tick = Color(0xFF8696A0),
    tickRead = Color(0xFF53BDEB),
    quoteOut = Color(0xFFCFF2C8),
    quoteIn = Color(0xFFF5F6F6),
    dateChip = Color(0xFFFFFFFF),
    onDateChip = Color(0xFF54656F),
    systemChip = Color(0xFFFFEECD),
    onSystemChip = Color(0xFF54656F),
    unreadBadge = Color(0xFF25D366),
    onUnreadBadge = Color(0xFFFFFFFF),
    fab = Color(0xFF1DAA61),
    onFab = Color(0xFFFFFFFF),
    title = Color(0xFF1DAA61),
    online = Color(0xFF25D366),
    missed = Color(0xFFEA0038),
    selection = Color(0x3325D366),
    inputBar = Color(0xFFFFFFFF),
    avatarPlaceholder = Color(0xFFDFE5E7),
    onAvatarPlaceholder = Color(0xFFFFFFFF),
    senderNames = SenderNamesLight,
)

val DarkChatColors = ChatColors(
    wallpaper = Color(0xFF0B141A),
    doodle = Color(0xFFFFFFFF).copy(alpha = 0.035f),
    bubbleOut = Color(0xFF144D37),
    bubbleIn = Color(0xFF202C33),
    onBubble = Color(0xFFE9EDEF),
    metaOut = Color(0xFFE9EDEF).copy(alpha = 0.6f),
    metaIn = Color(0xFF8696A0),
    tick = Color(0xFFE9EDEF).copy(alpha = 0.6f),
    tickRead = Color(0xFF53BDEB),
    quoteOut = Color(0xFF0E3B29),
    quoteIn = Color(0xFF1A242A),
    dateChip = Color(0xFF182229),
    onDateChip = Color(0xFF8696A0),
    systemChip = Color(0xFF182229),
    onSystemChip = Color(0xFFFFD279),
    unreadBadge = Color(0xFF21C063),
    onUnreadBadge = Color(0xFF0B141A),
    fab = Color(0xFF21C063),
    onFab = Color(0xFF0B141A),
    title = Color(0xFFE9EDEF),
    online = Color(0xFF21C063),
    missed = Color(0xFFF15C6D),
    selection = Color(0x3321C063),
    inputBar = Color(0xFF202C33),
    avatarPlaceholder = Color(0xFF3B4A54),
    onAvatarPlaceholder = Color(0xFFAEBAC1),
    senderNames = SenderNamesDark,
)

private val LightScheme = lightColorScheme(
    primary = Color(0xFF1DAA61),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD8FDD2),
    onPrimaryContainer = Color(0xFF0A3D24),
    secondary = Color(0xFF008069),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFD8FDD2),
    onSecondaryContainer = Color(0xFF15603E),
    background = Color.White,
    onBackground = Color(0xFF111B21),
    surface = Color.White,
    onSurface = Color(0xFF111B21),
    surfaceVariant = Color(0xFFF6F5F4),
    onSurfaceVariant = Color(0xFF667781),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF7F8FA),
    surfaceContainer = Color(0xFFF6F5F4),
    surfaceContainerHigh = Color(0xFFF0F2F5),
    surfaceContainerHighest = Color(0xFFE9EDEF),
    outline = Color(0xFFD1D7DB),
    outlineVariant = Color(0xFFE9EDEF),
    error = Color(0xFFEA0038),
)

private val DarkScheme = darkColorScheme(
    primary = Color(0xFF21C063),
    onPrimary = Color(0xFF0B141A),
    primaryContainer = Color(0xFF103629),
    onPrimaryContainer = Color(0xFFD8FDD2),
    secondary = Color(0xFF00A884),
    onSecondary = Color(0xFF0B141A),
    secondaryContainer = Color(0xFF103629),
    onSecondaryContainer = Color(0xFFD8FDD2),
    background = Color(0xFF0B141A),
    onBackground = Color(0xFFE9EDEF),
    surface = Color(0xFF0B141A),
    onSurface = Color(0xFFE9EDEF),
    surfaceVariant = Color(0xFF202C33),
    onSurfaceVariant = Color(0xFF8696A0),
    surfaceContainerLowest = Color(0xFF0B141A),
    surfaceContainerLow = Color(0xFF111B21),
    surfaceContainer = Color(0xFF1F2C34),
    surfaceContainerHigh = Color(0xFF202C33),
    surfaceContainerHighest = Color(0xFF2A3942),
    outline = Color(0xFF3B4A54),
    outlineVariant = Color(0xFF222D34),
    error = Color(0xFFF15C6D),
)

val LocalChatColors = staticCompositionLocalOf { LightChatColors }

object MeshTheme {
    val chat: ChatColors
        @Composable get() = LocalChatColors.current
}

@Composable
fun isDarkTheme(mode: Int): Boolean = when (mode) {
    ThemeMode.LIGHT -> false
    ThemeMode.DARK -> true
    else -> isSystemInDarkTheme()
}

@Composable
fun MeshUpTheme(mode: Int = ThemeMode.SYSTEM, forceDark: Boolean = false, content: @Composable () -> Unit) {
    val dark = forceDark || isDarkTheme(mode)
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            val controller = WindowCompat.getInsetsController(window, view)
            controller.isAppearanceLightStatusBars = !dark
            controller.isAppearanceLightNavigationBars = !dark
        }
    }
    CompositionLocalProvider(LocalChatColors provides if (dark) DarkChatColors else LightChatColors) {
        MaterialTheme(colorScheme = if (dark) DarkScheme else LightScheme, content = content)
    }
}
