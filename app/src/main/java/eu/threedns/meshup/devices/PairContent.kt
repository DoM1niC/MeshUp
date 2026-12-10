package eu.threedns.meshup.devices

/**
 * Was beim Koppeln mitkommt (Mehrgeräte Phase 5a, Entscheidung 8). Videos und Dateien nie: Die lädt das neue Gerät bei
 * Bedarf per P2P von einem direkt verbundenen Gerät, das sie hat – dem Hauptgerät oder dem Absender (files.FileTransfers).
 */
enum class PairContent(val wire: Int) {
    /** Texte und Vorschaubilder (Standard): Fotos verkleinert, Video- und Linkbilder wie sie sind, ohne Sprachnachrichten. */
    PREVIEWS(0),

    /** Dazu Fotos und Sprachnachrichten in voller Größe – nur über WLAN oder Bluetooth, nie über den Mesh-Node. */
    FULL(1),
    ;

    companion object {
        fun of(wire: Int): PairContent = entries.firstOrNull { it.wire == wire } ?: PREVIEWS
    }
}

/** Ungefähre Größe der Kopplungsdatei je Auswahl – steht da, bevor gewählt wird. */
data class PairSizes(val previews: Long, val full: Long) {
    fun of(content: PairContent): Long = if (content == PairContent.FULL) full else previews
}

/** Teilstand am neuen Gerät für INFO: Schnappschuss und ungefähr, wie viel davon schon da ist. */
class PairPartial(val snapshot: ByteArray, val have: Long)

/** Teil einer abgebrochenen Übertragung, den das neue Gerät schon hat ([size] = ganze Datei). */
data class PairResume(val content: PairContent, val have: Long, val size: Long) {
    val remaining: Long get() = (size - have).coerceAtLeast(0)
}

/**
 * Was das Hauptgerät bei „Gerät … hinzufügen?“ zeigt: Größe je Auswahl, ob nur über den Mesh-Node verbunden (dann nur
 * Texte und Vorschaubilder) und ob sich ein abgebrochener Versuch fortsetzen lässt.
 */
data class PairRequest(val sizes: PairSizes, val relay: Boolean, val resume: PairResume? = null)

/**
 * Angebot des Hauptgeräts (OFFER) aus Sicht des neuen Geräts: Größe, Schnappschuss (Kennung, Zeitpunkt), Prüfsummen und
 * Inhalt; [have] = davon schon geprüft da. Ohne Schnappschuss und Prüfsummen (Phase 2) lässt es sich nicht fortsetzen.
 */
@Suppress("ArrayInDataClass")
data class PairOffer(
    val size: Long,
    val snapshot: ByteArray?,
    val createdAt: Long,
    val blocks: PairBlocks?,
    val content: PairContent,
    val have: Long = 0,
) {
    val remaining: Long get() = (size - have).coerceAtLeast(0)

    /** Ein Abbruch lässt sich fortsetzen (Schnappschuss und Prüfsummen bekannt). */
    val resumable: Boolean get() = snapshot != null && blocks != null

    companion object {
        /** Aus OFFER; null, wenn Größe oder Prüfsummen nicht stimmen. [maxSize]: beim Konto-Umzug größer ([MoveProtocol.MAX_SIZE]). */
        fun of(m: PairMessage, maxSize: Long = PairProtocol.MAX_SIZE): PairOffer? {
            if (m.size <= 0 || m.size > maxSize) return null
            val blocks = m.hashes?.let { PairBlocks.parse(m.size, m.block, it) ?: return null }
            val snapshot = m.sid?.takeIf { it.size == PairProtocol.SNAPSHOT_SIZE && blocks != null }
            return PairOffer(m.size, snapshot?.copyOf(), m.at, blocks, PairContent.of(m.media))
        }
    }
}
