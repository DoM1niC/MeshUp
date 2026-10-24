package eu.threedns.meshup.ui.components

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size

/**
 * Zoom mit zwei Fingern für ein Bild, das per graphicsLayer um die Mitte seiner Fläche skaliert ([scale]) und verschoben
 * ([offset]) wird – im Bildbetrachter des Chats und bei Foto-Status. Ohne Compose-Laufzeit prüfbar.
 */
data class PinchZoom(val scale: Float = 1f, val offset: Offset = Offset.Zero) {
    val zoomed: Boolean get() = scale > 1f

    /**
     * Ein Schritt der Geste auf der Fläche [area]: um den Punkt zwischen den Fingern ([centroid]) um [zoom] zoomen – was
     * dort liegt, bleibt unter ihnen – und um [pan] verschieben. Höchstens so weit, dass das Bild den Rand der Fläche noch
     * erreicht; beim Herauszoomen gleitet es so in die Mitte zurück. Kleiner als die ganze Ansicht wird es nicht.
     */
    fun step(centroid: Offset, zoom: Float, pan: Offset, area: Size, max: Float = MAX): PinchZoom {
        val next = (scale * zoom).coerceIn(1f, max)
        if (next == 1f) return NONE
        val change = next / scale
        val center = Offset(area.width / 2f, area.height / 2f)
        val moved = (centroid - center) * (1 - change) + offset * change + pan
        val maxX = (next - 1) * area.width / 2
        val maxY = (next - 1) * area.height / 2
        return PinchZoom(next, Offset(moved.x.coerceIn(-maxX, maxX), moved.y.coerceIn(-maxY, maxY)))
    }

    /** Auf dem Weg zurück zur ganzen Ansicht: [fraction] 0 = dieser Zoom, 1 = ungezoomt. */
    fun toward(fraction: Float): PinchZoom =
        if (fraction >= 1f) NONE else PinchZoom(scale + (1f - scale) * fraction, offset * (1f - fraction))

    companion object {
        /** Stärkster Zoom: Bilder sind auf 2048 px geladen, darüber würde es nur noch unscharf. */
        const val MAX = 6f
        val NONE = PinchZoom()
    }
}
