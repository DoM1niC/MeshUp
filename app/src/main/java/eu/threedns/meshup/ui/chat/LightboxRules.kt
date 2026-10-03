package eu.threedns.meshup.ui.chat

import eu.threedns.meshup.data.db.MessageKind

/**
 * Was die Lightbox (MediaViewerScreen) zeigt, wo sie aufgeht und was im Album als Video gilt – reine Regeln für
 * Unit-Tests; die Abfrage MessageDao.observeViewerMedia folgt [shows].
 *
 * Fotos in Originalqualität (und vom Computer „als Datei“) gehen als Datei-Nachricht mit Bild-MIME. Im Album zeigten
 * sie früher ein Abspielsymbol wie Videos, und die Lightbox kannte sie nicht: Sie ging dann auf Seite 0 auf und
 * spielte das älteste Video des Chats ab – ein ganz anderes als das angetippte.
 */
object LightboxRules {
    fun isVideo(mime: String?): Boolean = mime?.startsWith("video/") == true

    fun isImage(mime: String?): Boolean = mime?.startsWith("image/") == true

    /** Fotos (Bild in der Nachricht) sowie Dateien mit Bild oder Video – Dokumente öffnet der Chat auf eigenem Weg. */
    fun shows(kind: Int, mediaPath: String?, fileMime: String?): Boolean = when (kind) {
        MessageKind.IMAGE -> mediaPath != null
        MessageKind.FILE -> isImage(fileMime) || isVideo(fileMime)
        else -> false
    }

    /** Seite der Nachricht [id]; null, wenn sie fehlt – dann nie eine andere zeigen. */
    fun pageOf(ids: List<String>, id: String): Int? = ids.indexOf(id).takeIf { it >= 0 }

    /**
     * Album-Kachel mit Abspielsymbol? Nur Videos. Solange der Typ der Datei noch nicht bekannt ist, entscheidet die
     * Dauer: Videos haben eine, Fotos nicht.
     */
    fun tileIsVideo(kind: Int, fileMime: String?, durationMs: Int): Boolean = when {
        kind != MessageKind.FILE -> false
        fileMime != null -> isVideo(fileMime)
        else -> durationMs > 0
    }
}
