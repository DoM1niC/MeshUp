package eu.threedns.meshup.data

import eu.threedns.meshup.R
import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.mesh.protocol.ViewOnceMedia

/**
 * „Einmal ansehen“ wie bei WhatsApp: ein Foto, Video oder eine Sprachnachricht, die der Empfänger
 * genau einmal öffnen kann (Bildschirmfotos gesperrt); danach ist das Medium bei ihm gelöscht und
 * der Absender sieht „Geöffnet“. Weiterleiten, Speichern, Kopieren und Teilen gibt es nicht – auch
 * der Absender kann es nach dem Senden nicht mehr öffnen. Andere Funktionen erkennen solche
 * Nachrichten an [ChatRepository.isViewOnce].
 *
 * Auf dem Draht steckt das Medium in [Payload.Message.viewOnce]. Ältere Versionen kennen das Feld
 * nicht: Sie zeigen nur den Hinweis aus [Payload.Message.text] ([fallbackText]) und bekommen das
 * Medium nie zu sehen – sonst bliebe es bei ihnen dauerhaft sichtbar.
 */
object ViewOnce {
    enum class Kind { PHOTO, VIDEO, VOICE }

    /**
     * Wie lange der Absender das Medium noch aufhebt (erneutes Senden, Video-Blöcke für die
     * Empfänger): so lange, wie Umschläge unterwegs sein dürfen. Danach – oder sobald alle es
     * geöffnet haben – ist es auch bei ihm weg.
     */
    const val KEEP_OWN_MS = 14 * 24 * 3600_000L

    /** Art einer „Einmal ansehen“-Nachricht; null bei normalen Nachrichten. Videos kommen als Datei. */
    fun kindOf(m: MessageEntity): Kind? = when {
        !m.viewOnce -> null
        m.kind == MessageKind.VOICE -> Kind.VOICE
        m.kind == MessageKind.FILE -> Kind.VIDEO
        else -> Kind.PHOTO
    }

    /** Hinweis für ältere Versionen, die „Einmal ansehen“ nicht kennen – in der Sprache des Absenders. */
    fun fallbackText(kind: Kind, texts: TextSource = AppTexts): String = texts.get(
        when (kind) {
            Kind.PHOTO -> R.string.vo_fallback_photo
            Kind.VIDEO -> R.string.vo_fallback_video
            Kind.VOICE -> R.string.vo_fallback_voice
        },
    )

    /**
     * Ausgehend: die fertige Nachricht in die Form für den Draht bringen – das Medium nach
     * [Payload.Message.viewOnce], in [Payload.Message.text] nur der Hinweis für ältere Versionen.
     * Bildunterschrift, Linkvorschau, Album und „Weitergeleitet“ gibt es bei „Einmal ansehen“ nicht.
     */
    fun wrap(m: Payload.Message, kind: Kind, texts: TextSource = AppTexts): Payload.Message = m.copy(
        text = fallbackText(kind, texts),
        image = null,
        imageWidth = 0,
        imageHeight = 0,
        audio = null,
        audioDurationMs = 0,
        waveform = null,
        file = null,
        forwarded = false,
        link = null,
        location = null,
        poll = null,
        storyId = null,
        album = null,
        vcard = null,
        ics = null,
        viewOnce = ViewOnceMedia(
            image = m.image,
            width = m.imageWidth,
            height = m.imageHeight,
            audio = m.audio,
            audioDurationMs = m.audioDurationMs,
            // Kein Vorschaubild: es bliebe beim Empfänger als dauerhafte Vorschau stehen.
            file = m.file?.copy(thumbnail = null),
        ),
    )

    /**
     * Eingehend: die Nachricht so umbauen, wie sie ohne „Einmal ansehen“ aussähe – das Medium aus
     * [Payload.Message.viewOnce], ohne den Hinweis für ältere Versionen und ohne alles, was es bei
     * „Einmal ansehen“ nicht gibt. Normale Nachrichten kommen unverändert zurück; null, wenn nicht
     * genau ein Medium drinsteckt.
     */
    fun unwrap(m: Payload.Message): Payload.Message? {
        val media = m.viewOnce ?: return m
        if (listOfNotNull(media.image, media.audio, media.file).size != 1) return null
        return m.copy(
            text = null,
            image = media.image,
            imageWidth = media.width,
            imageHeight = media.height,
            audio = media.audio,
            audioDurationMs = media.audioDurationMs,
            waveform = null,
            file = media.file?.copy(thumbnail = null),
            forwarded = false,
            link = null,
            location = null,
            poll = null,
            storyId = null,
            album = null,
            vcard = null,
            ics = null,
            viewOnce = null,
        )
    }
}
