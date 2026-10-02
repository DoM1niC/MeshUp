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
    /** Mikrofon-/Senden-Knopf neben dem Eingabefeld. */
    val sendButton: Color,
    val onSendButton: Color,
    val avatarPlaceholder: Color,
    val onAvatarPlaceholder: Color,
    /** Initialen-Avatare: Hintergrund und Schrift, je Kontakt fest gewählt. */
    val initials: List<Pair<Color, Color>>,
    val senderNames: List<Color>,
)

/** 3DNS-Blau (azure-500) und seine Abstufungen. */
object Azure {
    val A50 = Color(0xFFE6F2FF)
    val A100 = Color(0xFFB3D9FF)
    val A200 = Color(0xFF80BFFF)
    val A300 = Color(0xFF4DA6FF)
    val A400 = Color(0xFF1A8CFF)
    val A500 = Color(0xFF0078D4)
    val A600 = Color(0xFF0063B1)
    val A700 = Color(0xFF004E8C)
    val A800 = Color(0xFF003966)
    val A900 = Color(0xFF002640)
}

private val SenderNamesLight = listOf(
    Color(0xFF1F7AEC), Color(0xFFD62976), Color(0xFF00A884), Color(0xFFE26A00),
    Color(0xFF8E44AD), Color(0xFF009DE2), Color(0xFFC0392B), Color(0xFF2E8B57),
)

private val SenderNamesDark = listOf(
    Color(0xFF53BDEB), Color(0xFFFF72A1), Color(0xFF25D366), Color(0xFFFFA86F),
    Color(0xFFC58AF9), Color(0xFF6BCBEF), Color(0xFFFF6B6B), Color(0xFF7FD99B),
)

/** Auch für Benachrichtigungen (Initialen-Bilder). */
internal val InitialsLight = listOf(
    Color(0xFFFFE8D5) to Color(0xFFA35A1D),
    Color(0xFFD7EEFB) to Color(0xFF1A6CA0),
    Color(0xFFDDF5E3) to Color(0xFF2E7D4F),
    Color(0xFFEEE2FB) to Color(0xFF7B47B8),
    Color(0xFFD5F3F1) to Color(0xFF1F7A72),
    Color(0xFFFCE1EC) to Color(0xFFB23A6B),
    Color(0xFFFDE2E0) to Color(0xFFB33A33),
    Color(0xFFFBF2CF) to Color(0xFF8A6D00),
)

private val InitialsDark = listOf(
    Color(0xFF3E2D23) to Color(0xFFF2A65A),
    Color(0xFF0F3349) to Color(0xFF53BDEB),
    Color(0xFF1C3A2B) to Color(0xFF7FD99B),
    Color(0xFF34254A) to Color(0xFFC58AF9),
    Color(0xFF123A3A) to Color(0xFF4FD1C5),
    Color(0xFF3E1F2E) to Color(0xFFFF72A1),
    Color(0xFF3F2020) to Color(0xFFFF8A80),
    Color(0xFF3A3418) to Color(0xFFFFD54F),
)

val LightChatColors = ChatColors(
    wallpaper = Color(0xFFEFEAE2),
    doodle = Color(0xFF9C8E7A).copy(alpha = 0.10f),
    bubbleOut = Color(0xFFD9EBFF),
    bubbleIn = Color(0xFFFFFFFF),
    onBubble = Color(0xFF111B21),
    metaOut = Color(0xFF667781),
    metaIn = Color(0xFF667781),
    tick = Color(0xFF8696A0),
    tickRead = Azure.A500,
    quoteOut = Color(0xFFC6DEF8),
    quoteIn = Color(0xFFF5F6F6),
    dateChip = Color(0xFFFFFFFF),
    onDateChip = Color(0xFF54656F),
    systemChip = Color(0xFFFFEECD),
    onSystemChip = Color(0xFF54656F),
    unreadBadge = Azure.A500,
    onUnreadBadge = Color(0xFFFFFFFF),
    fab = Azure.A500,
    onFab = Color(0xFFFFFFFF),
    title = Azure.A500,
    online = Azure.A500,
    missed = Color(0xFFEA0038),
    selection = Azure.A500.copy(alpha = 0.2f),
    inputBar = Color(0xFFFFFFFF),
    sendButton = Azure.A500,
    onSendButton = Color(0xFFFFFFFF),
    avatarPlaceholder = Color(0xFFDFE5E7),
    onAvatarPlaceholder = Color(0xFFFFFFFF),
    initials = InitialsLight,
    senderNames = SenderNamesLight,
)

val DarkChatColors = ChatColors(
    wallpaper = Color(0xFF0B141A),
    doodle = Color(0xFFFFFFFF).copy(alpha = 0.035f),
    bubbleOut = Color(0xFF0E3A60),
    bubbleIn = Color(0xFF23282B),
    onBubble = Color(0xFFE9EDEF),
    metaOut = Color(0xFFE9EDEF).copy(alpha = 0.6f),
    metaIn = Color(0xFF8696A0),
    tick = Color(0xFFE9EDEF).copy(alpha = 0.6f),
    tickRead = Azure.A300,
    quoteOut = Color(0xFF0A2C4A),
    quoteIn = Color(0xFF1B2023),
    dateChip = Color(0xFF1C2226),
    onDateChip = Color(0xFF8696A0),
    systemChip = Color(0xFF1C2226),
    onSystemChip = Color(0xFFFFD279),
    unreadBadge = Azure.A300,
    onUnreadBadge = Color(0xFF0B141A),
    fab = Color(0xFFF0F2F5),
    onFab = Color(0xFF0B141A),
    title = Color(0xFFE9EDEF),
    online = Azure.A300,
    missed = Color(0xFFF15C6D),
    selection = Azure.A300.copy(alpha = 0.2f),
    inputBar = Color(0xFF1F2629),
    sendButton = Color(0xFFF0F2F5),
    onSendButton = Color(0xFF0B141A),
    avatarPlaceholder = Color(0xFF3B4A54),
    onAvatarPlaceholder = Color(0xFFAEBAC1),
    initials = InitialsDark,
    senderNames = SenderNamesDark,
)

private val LightScheme = lightColorScheme(
    primary = Azure.A500,
    onPrimary = Color.White,
    primaryContainer = Azure.A50,
    onPrimaryContainer = Azure.A700,
    secondary = Azure.A600,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFD6E9FC),
    onSecondaryContainer = Azure.A800,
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
    primary = Azure.A300,
    onPrimary = Azure.A900,
    primaryContainer = Azure.A800,
    onPrimaryContainer = Azure.A100,
    secondary = Azure.A300,
    onSecondary = Azure.A900,
    secondaryContainer = Color(0xFF1C3448),
    onSecondaryContainer = Azure.A50,
    background = Color(0xFF0B141A),
    onBackground = Color(0xFFE9EDEF),
    surface = Color(0xFF0B141A),
    onSurface = Color(0xFFE9EDEF),
    surfaceVariant = Color(0xFF1F2629),
    onSurfaceVariant = Color(0xFF8696A0),
    surfaceContainerLowest = Color(0xFF0B141A),
    surfaceContainerLow = Color(0xFF111B21),
    surfaceContainer = Color(0xFF1A2125),
    surfaceContainerHigh = Color(0xFF1F2629),
    surfaceContainerHighest = Color(0xFF2A3135),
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
