package eu.threedns.meshup.networks

import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.files.GifMedia
import eu.threedns.meshup.mesh.protocol.Payload

/**
 * Neues Medium per Bearbeitung (Bridge-Link 1.22, editmedia.v1): WhatsApp schickt ein HD-Foto bzw. -Video zweimal – erst die
 * normale Fassung, Sekunden später die HD-Fassung als Bearbeitung; danach gilt nur noch deren Medien-URI (ein Angebot auf die
 * alte ließe sich nie laden: „Version mismatch, media was likely replaced“). Eine erst später entschlüsselte Nachricht ersetzt
 * so ihren Platzhalter. Das Gateway bereitet das neue Medium wie an einer Nachricht vor (Payload.Edit image bzw. file); hier
 * steht, was die App daraus macht ([Networks] trägt es ein). Ohne Android, damit es sich testen lässt.
 */
object NetMediaEdit {
    /** Woher die Vorschau (mediaPath) kommt. */
    enum class Preview {
        /** Das Foto der Bearbeitung selbst. */
        IMAGE,

        /** Die bisherige bleibt – ein Foto, das schon da ist, ist viel schärfer als das Vorschaubild des Netzes. */
        KEEP,

        /** Das Vorschaubild des Angebots. */
        THUMBNAIL,

        /** Keine (ein Dokument). */
        NONE,
    }

    /** Neue Art, Vorschau, Maße, Dauer und GIF der Nachricht. */
    data class Plan(val kind: Int, val preview: Preview, val width: Int, val height: Int, val durationMs: Int, val gif: Boolean)

    /**
     * Was aus [m] wird, oder null, wenn die Bearbeitung kein Medium ersetzt: nur an Text (Platzhalter), Foto und Datei – keine
     * Sprachnachricht, Karte, Umfrage, kein Standort, Sticker, keine Einmal-Ansicht oder Videonotiz. [thumbnailOk]: Taugt das
     * Vorschaubild des Angebots (vorhanden und nicht zu groß)?
     */
    fun plan(m: MessageEntity, e: Payload.Edit, thumbnailOk: Boolean): Plan? {
        if (m.deleted || m.sticker != null || m.viewOnce || m.videoNote) return null
        if (m.kind != MessageKind.TEXT && m.kind != MessageKind.IMAGE && m.kind != MessageKind.FILE) return null
        val offer = e.file
        if (offer == null) {
            val image = e.image ?: return null
            if (image.isEmpty()) return null
            return Plan(MessageKind.IMAGE, Preview.IMAGE, e.imageWidth.coerceAtLeast(0), e.imageHeight.coerceAtLeast(0), 0, gif = false)
        }
        val preview = when {
            m.kind == MessageKind.IMAGE && m.mediaPath != null && offer.mime.startsWith("image/") -> Preview.KEEP
            thumbnailOk -> Preview.THUMBNAIL
            // Ohne neues Vorschaubild bleibt das bisherige eines Angebots (etwa die normale Fassung eines Videos).
            m.kind == MessageKind.FILE && m.mediaPath != null -> Preview.KEEP
            else -> Preview.NONE
        }
        return Plan(MessageKind.FILE, preview, offer.width.coerceAtLeast(0), offer.height.coerceAtLeast(0), offer.durationMs.coerceAtLeast(0), GifMedia.acceptsVideo(offer))
    }
}
