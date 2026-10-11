package eu.threedns.meshup.ui.components

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.Immutable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Form des Fensters, als reine Logik (testbar). Die App dreht frei mit (wie WhatsApp); einzelne Bildschirme
 * ordnen sich im Querformat anders an – etwa Profile zweigeteilt oder das Emoji-Fach niedriger.
 */
@Immutable
data class WindowShape(val widthDp: Float, val heightDp: Float) {
    /** Breiter als hoch: Handy quer (oder ein breites Fenster). */
    val landscape: Boolean get() = widthDp > heightDp

    /** Niedrig wie ein Handy im Querformat – die Höhenklasse „compact“ von Material (unter 480 dp). */
    val compactHeight: Boolean get() = heightDp < COMPACT_HEIGHT_DP

    /**
     * Zweigeteilt (Bild links, Liste rechts) wie die Profile bei WhatsApp im Querformat: nur quer, niedrig und breit
     * genug für zwei Spalten. Tablets und große Faltgeräte bleiben einspaltig – dort ist genug Höhe.
     */
    val twoPane: Boolean get() = landscape && compactHeight && widthDp >= TWO_PANE_MIN_WIDTH_DP

    /**
     * Höhe eines Fachs anstelle der Tastatur (Emoji-Fach): wie gewünscht, im Querformat aber höchstens ein Anteil der
     * Fensterhöhe – sonst bliebe über Leiste und Eingabefeld kein Platz für den Verlauf. Nie unter [minDp].
     */
    fun panelHeight(preferred: Dp, fraction: Float = PANEL_FRACTION, minDp: Float = PANEL_MIN_DP): Dp {
        if (!compactHeight) return preferred
        val cap = (heightDp * fraction).coerceAtLeast(minDp)
        return preferred.value.coerceAtMost(cap).dp
    }

    companion object {
        const val COMPACT_HEIGHT_DP = 480f
        const val TWO_PANE_MIN_WIDTH_DP = 600f
        const val PANEL_FRACTION = 0.45f
        const val PANEL_MIN_DP = 150f
    }
}

/** Die aktuelle [WindowShape]; ändert sich beim Drehen (die Activity bleibt dabei bestehen, siehe Manifest). */
@Composable
fun rememberWindowShape(): WindowShape {
    val size = LocalWindowInfo.current.containerSize
    val density = LocalDensity.current
    return WindowShape(size.width / density.density, size.height / density.density)
}

/**
 * Zustand für ein ModalBottomSheet: im Querformat (niedrig) gleich ganz offen statt halb – halb offen sähe man dort
 * kaum mehr als den Griff. Einmal beim Öffnen festgelegt, damit Drehen das offene Blatt nicht neu aufbaut.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun rememberSheetState(): SheetState {
    val compact = rememberWindowShape().compactHeight
    val skipHalf = remember { compact }
    return rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = if (skipHalf) {
            setOf(SheetValue.Hidden, SheetValue.Expanded)
        } else {
            setOf(SheetValue.Hidden, SheetValue.PartiallyExpanded, SheetValue.Expanded)
        },
    )
}

/** Kurz für `rememberWindowShape().landscape`. */
@Composable
fun isLandscape(): Boolean = rememberWindowShape().landscape

/**
 * Systemleisten und Kamera-Aussparung, ohne Tastatur – das, was Material für Scaffold und seine Leisten nimmt.
 * Im Querformat liegen die 3-Tasten-Navigation und die Aussparung seitlich: Eigene Leisten über randlosen
 * Hintergründen (Bildbetrachter, Status, Editor) brauchen deshalb auch links/rechts Abstand, nicht nur oben/unten.
 */
val WindowInsets.Companion.safeBars: WindowInsets
    @Composable get() = systemBars.union(displayCutout)

/** Oben samt Seiten – für eigene obere Leisten (statt `statusBarsPadding()`). */
val WindowInsets.Companion.safeTop: WindowInsets
    @Composable get() = safeBars.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)

/** Unten samt Seiten – für eigene untere Leisten (statt `navigationBarsPadding()`); die Tastatur kommt extra. */
val WindowInsets.Companion.safeBottom: WindowInsets
    @Composable get() = safeBars.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)

/**
 * Nur unten: Navigationsleiste – für Inhalte in Blättern (ModalBottomSheet). Die stehen im Querformat mittig
 * (höchstens 640 dp breit); `navigationBarsPadding()` rückte sie sonst neben der 3-Tasten-Leiste auch seitlich ein.
 */
val WindowInsets.Companion.navigationBottom: WindowInsets
    @Composable get() = navigationBars.only(WindowInsetsSides.Bottom)

/** Nur links/rechts: Navigationsleiste (3 Tasten im Querformat) und Kamera-Aussparung. */
val WindowInsets.Companion.safeSides: WindowInsets
    @Composable get() = safeBars.only(WindowInsetsSides.Horizontal)
