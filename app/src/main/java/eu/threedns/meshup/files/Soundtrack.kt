package eu.threedns.meshup.files

import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Ton für ein Status-Video: der Ausschnitt [clip] (ms) aus der Tondatei [file]. */
data class Soundtrack(val file: File, val clip: ClipRange) {
    /** Höchstens [maxMs] lang (Länge des Videos bzw. eines Status); ≤ 0 = unbekannt, dann unverändert. */
    fun limited(maxMs: Long): Soundtrack =
        if (maxMs in 1 until clip.lengthMs) copy(clip = ClipRange(clip.startMs, clip.startMs + maxMs)) else this
}

/** Aus einem Standbild wird ein Video: Maße und Bitraten. Ohne Android – prüfbar. */
object StillVideo {
    /** Es bewegt sich nichts: Wenige Bilder reichen, das spart beim Umwandeln und Verschicken. */
    const val FPS = 15

    /** Obergrenze – ein stehendes Bild braucht nach dem ersten Schlüsselbild kaum noch etwas. */
    const val VIDEO_BITRATE = 1_500_000
    const val AUDIO_BITRATE = 192_000

    /** Selten ein neues Schlüsselbild; springen muss in einem Status niemand. */
    const val KEYFRAME_SECONDS = 5f

    private const val SHORT_SIDE = 1080
    private const val LONG_SIDE = 1920

    /** Höchstens Full HD (jeder H.264-Encoder kann das), nie vergrößert, gerade Pixelzahlen. */
    fun size(width: Int, height: Int): Pair<Int, Int> {
        val f = min(1.0, min(SHORT_SIDE.toDouble() / min(width, height), LONG_SIDE.toDouble() / max(width, height)))
        fun even(v: Double) = v.roundToInt().let { max(2, it - it % 2) }
        return even(width * f) to even(height * f)
    }
}
