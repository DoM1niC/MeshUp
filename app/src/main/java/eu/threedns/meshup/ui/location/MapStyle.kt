package eu.threedns.meshup.ui.location

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb

/** Aussehen der Karten: Kacheln für Hell und Dunkel, Farben der Marker. */
internal object MapStyle {
    /**
     * Dunkle Karte aus den hellen OSM-Kacheln: Helligkeit umkehren, Farbton behalten (Umkehrung
     * plus Farbdrehung um 180°), dann abdunkeln und leicht blaugrau tönen – passend zu den dunklen
     * Flächen der App. Wasser bleibt blau, Parks grün, Beschriftungen werden hell.
     */
    val darkTiles: FloatArray = run {
        val k = 0.82f
        val tint = floatArrayOf(14f, 20f, 28f)
        val m = arrayOf(
            floatArrayOf(0.574f, -1.430f, -0.144f),
            floatArrayOf(-0.426f, -0.430f, -0.144f),
            floatArrayOf(-0.426f, -1.430f, 0.856f),
        )
        FloatArray(20).also { out ->
            for (row in 0..2) {
                for (col in 0..2) out[row * 5 + col] = m[row][col] * k
                out[row * 5 + 4] = 255f * k + tint[row]
            }
            out[18] = 1f
        }
    }

    /** Helle Karte etwas entsättigt, damit Profilbilder und Ringe hervorstechen. */
    const val LIGHT_SATURATION = 0.8f

    /** Hintergrund, solange Kacheln laden (ungefähr die Landfarbe der jeweiligen Karte). */
    const val LIGHT_LOADING = 0xFFF1EEE8.toInt()
    const val DARK_LOADING = 0xFF1C2124.toInt()

    /** Farbe des eigenen Standorts – das übliche Blau, im Dunkeln etwas heller. */
    private val SELF_LIGHT = Color(0xFF1A73E8)
    private val SELF_DARK = Color(0xFF5E9DF8)

    fun isDark(scheme: ColorScheme): Boolean = scheme.surface.luminance() < 0.5f

    /** Für Bilder in Compose (Kartenvorschau in der Blase). */
    fun tileMatrix(dark: Boolean): ColorMatrix =
        if (dark) ColorMatrix(darkTiles.copyOf()) else ColorMatrix().apply { setToSaturation(LIGHT_SATURATION) }

    fun palette(scheme: ColorScheme): MarkerPalette {
        val dark = isDark(scheme)
        return MarkerPalette(
            accent = scheme.primary.toArgb(),
            faded = (if (dark) Color(0xFF7D8A93) else Color(0xFF9AA4AB)).toArgb(),
            pinFill = (if (dark) Color(0xFF263238) else Color.White).toArgb(),
            label = scheme.surfaceContainerHighest.toArgb(),
            onLabel = scheme.onSurface.toArgb(),
            self = (if (dark) SELF_DARK else SELF_LIGHT).toArgb(),
            selfRing = Color.White.toArgb(),
            shadow = Color.Black.copy(alpha = if (dark) 0.6f else 0.35f).toArgb(),
            dark = dark,
        )
    }
}

/** Farben, mit denen das Marker-Overlay zeichnet (ARGB). */
internal data class MarkerPalette(
    /** Nadel und Puls laufender Live-Standorte, auch feste Standorte. */
    val accent: Int,
    /** Veraltete oder beendete Standorte. */
    val faded: Int,
    /** Schmaler Rand zwischen Nadel und Profilbild. */
    val pinFill: Int,
    /** Namensschild über der gewählten Nadel. */
    val label: Int,
    val onLabel: Int,
    /** Eigener Standort. */
    val self: Int,
    val selfRing: Int,
    val shadow: Int,
    val dark: Boolean,
)
