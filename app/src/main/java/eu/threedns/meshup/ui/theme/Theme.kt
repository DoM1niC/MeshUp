package eu.threedns.meshup.ui.theme

import android.app.Activity
import androidx.annotation.StringRes
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.lerp
import androidx.compose.runtime.remember
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.ColorScheme
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import eu.threedns.meshup.R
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

/** Zehn Abstufungen einer Akzentfarbe (50 hell … 900 dunkel), wie beim 3DNS-Blau. */
@Immutable
data class AccentPalette(
    val a50: Color,
    val a100: Color,
    val a200: Color,
    val a300: Color,
    val a400: Color,
    val a500: Color,
    val a600: Color,
    val a700: Color,
    val a800: Color,
    val a900: Color,
) {
    /**
     * Akzent als Schrift und Symbol auf hellem Grund: [a500], bei hellen Farben (Gelb, Limette, Orange, Türkis) so weit
     * abgedunkelt, dass er lesbar bleibt – auch als Fläche mit weißer Schrift. Beim 3DNS-Blau ist es [a500] selbst.
     */
    val text: Color = a500.readableOn(Color.White)

    /** Schrift und Symbole auf einer kräftigen Fläche in [a500]: weiß, auf hellen Farben dunkel. */
    val onA500: Color = onAccent(a500)
}

/** Kontrast zweier deckender Farben nach WCAG (1 bis 21). */
internal fun contrast(a: Color, b: Color): Float {
    val x = a.luminance() + 0.05f
    val y = b.luminance() + 0.05f
    return maxOf(x, y) / minOf(x, y)
}

/** So weit abgedunkelt (gleicher Farbton), dass die Farbe auf dem hellen [background] gut lesbar ist. */
internal fun Color.readableOn(background: Color): Color {
    var k = 1f
    var c = this
    while (contrast(c, background) < READABLE && k > 0f) {
        k -= 0.01f
        c = Color(red * k, green * k, blue * k)
    }
    return c
}

/** Weiß oder dunkel – was auf [surface] lesbar ist. Reicht bei mittleren Tönen beides nicht, dann Schwarz (reicht immer). */
internal fun onAccent(surface: Color): Color =
    listOf(Color.White, Color(0xFF111B21)).firstOrNull { contrast(it, surface) >= READABLE } ?: Color.Black

/** Mindestkontrast für normale Schrift (WCAG AA). */
private const val READABLE = 4.5f

val AzurePalette = AccentPalette(Azure.A50, Azure.A100, Azure.A200, Azure.A300, Azure.A400, Azure.A500, Azure.A600, Azure.A700, Azure.A800, Azure.A900)

/** Abstufungen aus einer frei gewählten Farbe: Farbton bleibt, Helligkeit wie beim 3DNS-Blau. */
fun accentPalette(seed: Color): AccentPalette {
    val (hue, saturation, lightness) = seed.toHsl()
    val sat = saturation.coerceIn(0.25f, 1f)
    val base = lightness.coerceIn(0.32f, 0.5f)
    fun tone(l: Float, s: Float = sat) = Color.hsl(hue, s.coerceIn(0f, 1f), l)
    return AccentPalette(
        a50 = tone(0.95f, sat * 0.9f),
        a100 = tone(0.86f, sat * 0.9f),
        a200 = tone(0.76f),
        a300 = tone(0.65f),
        a400 = tone(0.55f),
        a500 = tone(base),
        a600 = tone(base - 0.07f),
        a700 = tone(base - 0.14f),
        a800 = tone(base - 0.21f),
        a900 = tone(maxOf(0.08f, base - 0.29f)),
    )
}

/** Farbton (0–360), Sättigung und Helligkeit (0–1). */
private fun Color.toHsl(): Triple<Float, Float, Float> {
    val max = maxOf(red, green, blue)
    val min = minOf(red, green, blue)
    val d = max - min
    val l = (max + min) / 2f
    if (d == 0f) return Triple(0f, 0f, l)
    val hue = when (max) {
        red -> ((green - blue) / d).mod(6f)
        green -> (blue - red) / d + 2f
        else -> (red - green) / d + 4f
    }
    return Triple((hue * 60f).mod(360f), (d / (1f - kotlin.math.abs(2f * l - 1f))).coerceIn(0f, 1f), l)
}

/** Voreinstellung für die Akzentfarbe: Name als Text-Ressource, Farbe als ARGB (0 = 3DNS-Blau). */
data class AccentPreset(@StringRes val label: Int, val argb: Int)

/** Voreinstellungen für die Akzentfarbe (0 = 3DNS-Blau). */
val ACCENT_PRESETS: List<AccentPreset> = listOf(
    AccentPreset(R.string.settings_accent_azure, 0),
    AccentPreset(R.string.settings_accent_teal, 0xFF00897B.toInt()),
    AccentPreset(R.string.settings_accent_green, 0xFF2E7D32.toInt()),
    AccentPreset(R.string.settings_accent_lime, 0xFF7CB342.toInt()),
    AccentPreset(R.string.settings_accent_yellow, 0xFFF9A825.toInt()),
    AccentPreset(R.string.settings_accent_orange, 0xFFEF6C00.toInt()),
    AccentPreset(R.string.settings_accent_red, 0xFFD32F2F.toInt()),
    AccentPreset(R.string.settings_accent_pink, 0xFFD81B60.toInt()),
    AccentPreset(R.string.settings_accent_purple, 0xFF7B1FA2.toInt()),
    AccentPreset(R.string.settings_accent_indigo, 0xFF3949AB.toInt()),
    AccentPreset(R.string.settings_accent_graphite, 0xFF546E7A.toInt()),
)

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

/**
 * Chat-Farben hell (M3 Expressive): fast weißer Grund mit einem Hauch der Akzentfarbe, eingehende Blasen tonal grau, eigene in
 * der Container-Farbe des Akzents; Zitate und Karten darin heller als die Blase.
 */
fun lightChatColors(p: AccentPalette): ChatColors {
    val wallpaper = lerp(Color.White, p.a50, 0.35f)
    val bubbleIn = lerp(Color(0xFFEDEFF2), p.a100, 0.10f)
    val bubbleOut = if (p == AzurePalette) Color(0xFFD3E4FF) else lerp(Color.White, p.a400, 0.26f)
    val systemChip = lerp(Color.White, p.a100, 0.4f)
    return ChatColors(
        wallpaper = wallpaper,
        doodle = p.a500.copy(alpha = 0.06f),
        bubbleOut = bubbleOut,
        bubbleIn = bubbleIn,
        onBubble = Color(0xFF111B21),
        metaOut = Color(0xFF54656F),
        metaIn = Color(0xFF54656F),
        tick = Color(0xFF8696A0),
        tickRead = p.text,
        quoteOut = lerp(bubbleOut, Color.White, 0.5f),
        quoteIn = lerp(bubbleIn, Color.White, 0.6f),
        dateChip = bubbleIn,
        onDateChip = Color(0xFF54656F),
        systemChip = systemChip,
        onSystemChip = p.a800.readableOn(systemChip),
        unreadBadge = p.text,
        onUnreadBadge = Color(0xFFFFFFFF),
        fab = p.a500,
        onFab = p.onA500,
        title = p.text,
        online = p.text,
        missed = Color(0xFFEA0038),
        selection = p.a500.copy(alpha = 0.16f),
        inputBar = bubbleIn,
        sendButton = p.a500,
        onSendButton = p.onA500,
        avatarPlaceholder = Color(0xFFDFE5E7),
        onAvatarPlaceholder = Color(0xFFFFFFFF),
        initials = InitialsLight,
        senderNames = SenderNamesLight,
    )
}

/** Chat-Farben dunkel: dunkler Grund mit Akzentton, eingehende Blasen tonal, eigene in einem satten Akzent-Container. */
fun darkChatColors(p: AccentPalette): ChatColors {
    val wallpaper = lerp(Color(0xFF0E1114), p.a900, 0.25f)
    val bubbleIn = lerp(Color(0xFF22272B), p.a800, 0.12f)
    val bubbleOut = lerp(Color(0xFF0B141A), p.a500, 0.42f)
    return ChatColors(
        wallpaper = wallpaper,
        doodle = p.a200.copy(alpha = 0.04f),
        bubbleOut = bubbleOut,
        bubbleIn = bubbleIn,
        onBubble = Color(0xFFE9EDEF),
        metaOut = Color(0xFFE9EDEF).copy(alpha = 0.65f),
        metaIn = Color(0xFF93A1AA),
        tick = Color(0xFFE9EDEF).copy(alpha = 0.6f),
        tickRead = p.a300,
        quoteOut = lerp(bubbleOut, Color.Black, 0.25f),
        quoteIn = lerp(bubbleIn, Color.Black, 0.25f),
        dateChip = bubbleIn,
        onDateChip = Color(0xFFA9B4BC),
        systemChip = lerp(wallpaper, p.a700, 0.35f),
        onSystemChip = p.a100,
        unreadBadge = p.a300,
        onUnreadBadge = Color(0xFF0B141A),
        fab = Color(0xFFF0F2F5),
        onFab = Color(0xFF0B141A),
        title = Color(0xFFE9EDEF),
        online = p.a300,
        missed = Color(0xFFF15C6D),
        selection = p.a300.copy(alpha = 0.18f),
        inputBar = bubbleIn,
        sendButton = p.a300,
        onSendButton = p.a900,
        avatarPlaceholder = Color(0xFF3B4A54),
        onAvatarPlaceholder = Color(0xFFAEBAC1),
        initials = InitialsDark,
        senderNames = SenderNamesDark,
    )
}

internal fun lightScheme(p: AccentPalette): ColorScheme {
    val selected = if (p == AzurePalette) Color(0xFFD6E9FC) else lerp(Color.White, p.a300, 0.22f)
    return lightColorScheme(
        primary = p.text,
        onPrimary = Color.White,
        primaryContainer = p.a50,
        onPrimaryContainer = p.a700.readableOn(p.a50),
        secondary = p.a600.readableOn(Color.White),
        onSecondary = Color.White,
        secondaryContainer = selected,
        onSecondaryContainer = p.a800.readableOn(selected),
        background = Color.White,
        onBackground = Color(0xFF111B21),
        surface = Color.White,
        onSurface = Color(0xFF111B21),
        surfaceVariant = Color(0xFFF0F2F5),
        onSurfaceVariant = Color(0xFF54656F),
        surfaceContainerLowest = Color.White,
        surfaceContainerLow = Color(0xFFF7F8FA),
        surfaceContainer = Color(0xFFF3F5F7),
        surfaceContainerHigh = Color(0xFFF0F2F5),
        surfaceContainerHighest = Color(0xFFE9EDEF),
        outline = Color(0xFFD1D7DB),
        outlineVariant = Color(0xFFE9EDEF),
        error = Color(0xFFEA0038),
        // Hinweise unten (Snackbar) wie am Computer – ohne eigene Werte nähme Material sein Violett.
        inverseSurface = Color(0xFF323739),
        inverseOnSurface = Color.White,
        inversePrimary = p.a200,
    )
}

internal fun darkScheme(p: AccentPalette) = darkColorScheme(
    primary = p.a300,
    onPrimary = p.a900,
    primaryContainer = p.a800,
    onPrimaryContainer = p.a100,
    secondary = p.a300,
    onSecondary = p.a900,
    secondaryContainer = if (p == AzurePalette) Color(0xFF1C3448) else lerp(Color(0xFF0B141A), p.a500, 0.22f),
    onSecondaryContainer = p.a50,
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
    inverseSurface = Color(0xFFE9EDEF),
    inverseOnSurface = Color(0xFF111B21),
    inversePrimary = p.a700.readableOn(Color(0xFFE9EDEF)),
)

val LightChatColors = lightChatColors(AzurePalette)
val DarkChatColors = darkChatColors(AzurePalette)

val LocalChatColors = staticCompositionLocalOf { LightChatColors }
val LocalAccent = staticCompositionLocalOf { AzurePalette }

object MeshTheme {
    val chat: ChatColors
        @Composable get() = LocalChatColors.current

    /** Akzentfarbe in Abstufungen – 3DNS-Blau, frei gewählt oder vom System (Material You). */
    val accent: AccentPalette
        @Composable get() = LocalAccent.current
}

/** Material You: Chat-Farben aus dem dynamischen Farbschema des Systems. */
private fun dynamicChatColors(scheme: ColorScheme, dark: Boolean, p: AccentPalette): ChatColors {
    val base = if (dark) darkChatColors(p) else lightChatColors(p)
    return base.copy(
        wallpaper = scheme.surface,
        doodle = scheme.primary.copy(alpha = if (dark) 0.04f else 0.06f),
        bubbleOut = scheme.primaryContainer,
        bubbleIn = scheme.surfaceContainerHigh,
        onBubble = scheme.onSurface,
        quoteOut = if (dark) lerp(scheme.primaryContainer, Color.Black, 0.25f) else lerp(scheme.primaryContainer, Color.White, 0.5f),
        quoteIn = if (dark) scheme.surfaceContainerLow else scheme.surfaceContainerLowest,
        dateChip = scheme.surfaceContainerHigh,
        systemChip = scheme.secondaryContainer,
        onSystemChip = scheme.onSecondaryContainer,
        inputBar = scheme.surfaceContainerHigh,
        tickRead = scheme.primary,
        unreadBadge = scheme.primary,
        onUnreadBadge = scheme.onPrimary,
        online = scheme.primary,
        title = if (dark) scheme.onSurface else scheme.primary,
        selection = scheme.primary.copy(alpha = 0.18f),
        fab = if (dark) scheme.primaryContainer else scheme.primary,
        onFab = if (dark) scheme.onPrimaryContainer else scheme.onPrimary,
        sendButton = scheme.primary,
        onSendButton = scheme.onPrimary,
    )
}

@Composable
fun isDarkTheme(mode: Int): Boolean = when (mode) {
    ThemeMode.LIGHT -> false
    ThemeMode.DARK -> true
    else -> isSystemInDarkTheme()
}

@Composable
fun MeshUpTheme(
    mode: Int = ThemeMode.SYSTEM,
    forceDark: Boolean = false,
    /** Akzentfarbe (ARGB), 0 = 3DNS-Blau. */
    accent: Int = 0,
    /** Farben vom System (Material You, ab Android 12). */
    dynamic: Boolean = false,
    content: @Composable () -> Unit,
) {
    val dark = forceDark || isDarkTheme(mode)
    val view = LocalView.current
    val context = LocalContext.current
    val barIcons = remember { SystemBarIcons() }
    // Dunkle Symbole im hellen Design, solange kein schwarzer Bildschirm helle braucht ([LightSystemBarIcons]) – und
    // immer, wenn ein heller Bildschirm dunkle verlangt ([DarkSystemBarIcons], auch im dunklen Design).
    val lightBars = barIcons.darkIconRequests > 0 || (!dark && barIcons.lightIconRequests == 0)
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            val controller = WindowCompat.getInsetsController(window, view)
            controller.isAppearanceLightStatusBars = lightBars
            controller.isAppearanceLightNavigationBars = lightBars
        }
    }
    val useDynamic = dynamic && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val dynamicScheme = if (useDynamic) {
        if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else {
        null
    }
    val palette = remember(accent, dynamicScheme?.primary) {
        when {
            dynamicScheme != null -> accentPalette(if (dark) dynamicScheme.primaryContainer else dynamicScheme.primary)
            accent != 0 -> accentPalette(Color(accent))
            else -> AzurePalette
        }
    }
    val scheme = dynamicScheme ?: if (dark) darkScheme(palette) else lightScheme(palette)
    val chat = when {
        dynamicScheme != null -> dynamicChatColors(dynamicScheme, dark, palette)
        dark -> darkChatColors(palette)
        else -> lightChatColors(palette)
    }
    CompositionLocalProvider(LocalChatColors provides chat, LocalAccent provides palette, LocalSystemBarIcons provides barIcons) {
        // M3 Expressive: federnde Bewegungen; Farben bleiben die eigenen.
        MaterialExpressiveTheme(colorScheme = scheme, motionScheme = MotionScheme.expressive(), content = content)
    }
}

/**
 * Wer im Fenster gerade helle Symbole in den Systemleisten braucht – je Theme (also je Fenster) gezählt. Das Theme
 * färbt die Symbole selbst und setzt sie bei jeder Zusammensetzung neu; ein Bildschirm, der sie nur selbst umstellte,
 * würde dabei wieder überschrieben.
 */
@Stable
class SystemBarIcons internal constructor() {
    internal var lightIconRequests by mutableIntStateOf(0)
    internal var darkIconRequests by mutableIntStateOf(0)
}

val LocalSystemBarIcons = staticCompositionLocalOf<SystemBarIcons?> { null }

/**
 * Helle Symbole in Status- und Navigationsleiste, solange der aufrufende Bildschirm zu sehen ist – für schwarze
 * Bildschirme wie Status-Editor, Textstatus und Status-Betrachter, auch im hellen Design. Danach wieder wie vom
 * Theme vorgesehen. Gezählt statt gemerkt: Beim Wechsel zwischen zwei solchen Bildschirmen sind beide kurz zugleich
 * da (Übergang), die Symbole bleiben dabei hell.
 */
@Composable
fun LightSystemBarIcons() {
    val icons = LocalSystemBarIcons.current ?: return
    DisposableEffect(icons) {
        icons.lightIconRequests++
        onDispose { icons.lightIconRequests-- }
    }
}

/**
 * Dunkle Symbole in Status- und Navigationsleiste, solange der aufrufende Teil zu sehen ist – für helle Flächen auf sonst
 * schwarzen Bildschirmen, etwa einen Textstatus auf Weiß im Status-Betrachter, auch im dunklen Design. Geht vor
 * [LightSystemBarIcons]; gezählt wie dort.
 */
@Composable
fun DarkSystemBarIcons() {
    val icons = LocalSystemBarIcons.current ?: return
    DisposableEffect(icons) {
        icons.darkIconRequests++
        onDispose { icons.darkIconRequests-- }
    }
}
