package eu.threedns.meshup.files

import eu.threedns.meshup.mesh.protocol.FileOffer
import kotlin.math.max
import kotlin.math.min

/**
 * Videonotizen (runde, kurze Videonachrichten wie bei WhatsApp): wie sie aufgenommen und vor dem Senden umgewandelt werden
 * und wann eine empfangene Datei als Videonotiz gilt. Ohne Android – prüfbar.
 *
 * Gesendet wird immer quadratisch aus der Mitte zugeschnitten, [SIZE] × [SIZE] (kleinere Aufnahmen werden nicht
 * vergrößert), H.264 + AAC in MP4, höchstens [MAX_MS] lang, mit JPEG-Vorschaubild – so passt es auch für WhatsApp (dort
 * „PTV“). 480 × 480 reicht für den Kreis im Chat (etwa 70 % der Breite, angetippt etwas größer) und hält eine volle Minute
 * bei rund 5 MB – wichtig, weil Videos P2P in Blöcken laufen.
 */
object VideoNote {
    /** Höchstlänge: Die Kamera hört hier von selbst auf, längere Dateien werden auf den Anfang gekürzt. */
    const val MAX_MS = 60_000L

    /** Kantenlänge des fertigen Quadrats in Pixeln. */
    const val SIZE = 480

    /** Videobitrate bei [SIZE] (≈ 0,1 bit je Pixel bei 30 Bildern/s – sauber für Gesichter, ohne die Datei aufzublähen). */
    const val VIDEO_BITRATE = 700_000

    /** Ton (meist Sprache): 64 kbit/s AAC. */
    const val AUDIO_BITRATE = 64_000

    /** Kürzeste Aufnahme, die gesendet wird – darunter war es ein versehentliches Antippen. */
    const val MIN_MS = 700L

    /**
     * Seitenlänge des Quadrats für eine Aufnahme [width] × [height] (wie angezeigt): die kurze Seite, höchstens [SIZE], gerade
     * für den Encoder; 0 bei unbekannten Maßen.
     */
    fun side(width: Int, height: Int): Int {
        if (width <= 0 || height <= 0) return 0
        val s = min(SIZE, min(width, height))
        return max(2, s - s % 2)
    }

    /** Nur der Anfang einer zu langen Aufnahme ([MAX_MS]); null = ganz (oder Länge unbekannt). */
    fun clip(durationMs: Long): ClipRange? = if (durationMs > MAX_MS) ClipRange(0, MAX_MS) else null

    /** Geschätzte Größe nach dem Umwandeln (für den Hinweis vor dem Senden), [durationMs] höchstens [MAX_MS]. */
    fun estimatedBytes(durationMs: Long, withAudio: Boolean): Long {
        val ms = durationMs.coerceIn(0, MAX_MS)
        val bits = VIDEO_BITRATE.toLong() + if (withAudio) AUDIO_BITRATE else 0
        return (bits * ms / 8000.0 * 1.02).toLong()
    }

    /**
     * Gilt das empfangene Angebot [offer] als Videonotiz? Nur ein Video mit Kennzeichen – nie eine lange Sprachnachricht
     * ([voiceFile]) oder „Einmal ansehen“ ([viewOnce]); sonst bleibt es ein gewöhnliches Video bzw. eine Datei.
     */
    fun accepts(offer: FileOffer?, voiceFile: Boolean = false, viewOnce: Boolean = false): Boolean =
        offer != null && offer.videoNote && offer.mime.startsWith("video/") && !voiceFile && !viewOnce

    /** Fortschritt einer laufenden Aufnahme für den Ring: 0…1 von [MAX_MS]. */
    fun progress(elapsedMs: Long): Float = (elapsedMs.toFloat() / MAX_MS).coerceIn(0f, 1f)
}
