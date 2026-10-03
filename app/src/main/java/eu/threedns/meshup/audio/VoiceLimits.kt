package eu.threedns.meshup.audio

/**
 * Wie lang eine Sprachnachricht sein darf – und wie sie verschickt wird.
 *
 * Kurze Sprachnachrichten stecken wie bisher im Umschlag ([eu.threedns.meshup.mesh.protocol.Payload.Message.audio])
 * und reisen damit auch über Geräte, die gerade nur zwischenspeichern. Über ca. 3½ Minuten passt das nicht mehr:
 * CBOR legt die Tondatei als Zahlenliste ab (~1,9-fach, siehe PayloadBudget), die Umschlaggrenze liegt bei 768 KB.
 *
 * Längere gehen deshalb wie Videos als Datei-Angebot ([eu.threedns.meshup.mesh.protocol.FileOffer], Opus in Ogg,
 * die Blöcke kommen P2P) – zusammen mit [eu.threedns.meshup.mesh.protocol.Payload.Message.audioDurationMs] und der
 * Wellenform. Der Empfänger zeigt sie trotzdem als Sprachnachricht mit Wellenform ([isVoiceFile]), lädt sie selbst
 * und spielt sie aus einer eigenen Tondatei ab. Ältere Versionen sehen eine Audiodatei „Sprachnachricht_….ogg“, die
 * sich öffnen lässt. Der Preis: Wie bei Videos braucht der Empfänger beim Laden eine Verbindung zu einem Gerät, das
 * die Datei hat – Zwischenspeichern allein reicht nicht.
 *
 * Entscheidung gegen eine feste Grenze von ~3 Minuten: Lange Sprachnachrichten sind im Alltag häufig (WhatsApp
 * begrenzt praktisch nicht); der Datei-Weg ist für Videos erprobt und braucht kein neues Protokoll. Nur wo es keine
 * Dateien gibt – in anonymen Gruppen laufen Blöcke über Verbindungen mit der echten Identität –, bleibt es bei dem,
 * was in einen Umschlag passt ([INLINE_MS]); die App sagt es beim Aufnehmen.
 */
object VoiceLimits {
    /** Obergrenze einer Aufnahme: 30 Minuten (~3,6 MB bei 16 kbit/s) – damit niemand versehentlich stundenlang aufnimmt. */
    const val MAX_MS = 30 * 60_000

    /** Größte Tondatei einer Aufnahme (16 kbit/s plus Ogg, mit Luft). */
    const val MAX_FILE_BYTES = 6 * 1024 * 1024

    /** Ohne Dateien (anonyme Gruppen): was sicher samt Kodierung in einen Umschlag passt. */
    const val INLINE_MS = 3 * 60_000

    /** Tondatei, die samt Zahlenlisten-Kodierung noch sicher in einen Umschlag passt (~3 Minuten). */
    const val INLINE_FILE_BYTES = 380 * 1024

    /** So lange vor dem Ende sagt die App beim Aufnehmen Bescheid. */
    const val WARN_BEFORE_MS = 15_000

    /** Empfangene Sprachnachricht als Datei: höchstens so groß (sonst bleibt es eine normale Datei) und so lang. */
    const val MAX_RECEIVED_FILE_BYTES = 16L * 1024 * 1024
    const val MAX_RECEIVED_MS = 3 * 3600_000

    /** Längste Aufnahme in einem Chat – als Pseudonym nur, was in einen Umschlag passt. */
    fun recordingLimitMs(anonymous: Boolean): Int = if (anonymous) INLINE_MS else MAX_MS

    /** Größte Tondatei einer Aufnahme in einem Chat. */
    fun recordingLimitBytes(anonymous: Boolean): Int = if (anonymous) INLINE_FILE_BYTES else MAX_FILE_BYTES

    /**
     * Ist dieses Datei-Angebot eine Sprachnachricht? Audio, mit Dauer, ohne Tondaten im Umschlag und nicht zu
     * groß – sonst zeigt die App es als gewöhnliche Datei.
     */
    fun isVoiceFile(mime: String, size: Long, audioDurationMs: Int, inlineAudio: Boolean): Boolean =
        !inlineAudio && audioDurationMs > 0 && mime.startsWith("audio/") && size in 1..MAX_RECEIVED_FILE_BYTES

    /** Dateiname für ältere Versionen, die nur die Datei sehen. */
    fun fileName(stamp: String): String = "Sprachnachricht_$stamp.ogg"

    const val MIME = "audio/ogg"
}
