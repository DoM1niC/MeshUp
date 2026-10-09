package eu.threedns.meshup.data

import eu.threedns.meshup.data.db.StoryEntity
import eu.threedns.meshup.data.db.StoryViewEntity
import eu.threedns.meshup.mesh.protocol.LinkPreviewInfo
import eu.threedns.meshup.mesh.protocol.Mention
import eu.threedns.meshup.net.LinkPreview
import eu.threedns.meshup.util.Mentions

/** Status (Stories) wie bei WhatsApp: Fotos, Videos oder Text, 24 Stunden sichtbar. */
object Stories {
    const val TTL_MS = 24 * 60 * 60_000L
    const val MAX_TEXT = 700
    /**
     * Höchstlänge eines Videostatus – 90 s wie inzwischen bei WhatsApp. Im Editor wählt man den Ausschnitt; ohne Wahl (etwa
     * vom Computer ohne Zuschnitt) wird ein längeres Video auf den Anfang gekürzt. Ältere Versionen kürzten auf 30 s.
     */
    const val MAX_VIDEO_MS = 90_000L

    /**
     * Länge empfangener Videostatus höchstens (Angabe des Absenders): doppelt so viel Spielraum wie die eigene Grenze, falls
     * eine spätere Version längere zulässt. Ältere Versionen begrenzen auf 60 s – das ist nur die gespeicherte Angabe:
     * Fortschritt und Weiterblättern im Betrachter richten sich nach dem Video selbst (Player-Länge, Ende der Wiedergabe),
     * ein 90-s-Status läuft dort ganz.
     */
    const val MAX_RECEIVED_VIDEO_MS = MAX_VIDEO_MS * 2

    /** Anzeigedauer von Fotos und Textstatus im Betrachter. */
    const val IMAGE_SHOW_MS = 6_000L

    /** Hintergründe für Textstatus. */
    val BACKGROUNDS = listOf(
        0xFF0078D4, 0xFF7B47B8, 0xFF1F7A72, 0xFFB23A6B, 0xFFE65100,
        0xFF2E7D4F, 0xFF37474F, 0xFFC2185B, 0xFF5C6BC0, 0xFF8D6E63,
    ).map { it.toInt() }

    /** Schriften für Textstatus: normal, Serifen, fett. */
    const val FONTS = 3

    /**
     * Textstatus: Grenzen der per Pinch gewählten Schriftgröße, relativ zur automatischen nach Länge
     * (1 = automatisch, wie bei älteren Versionen).
     */
    const val TEXT_SCALE_MIN = 0.5f
    const val TEXT_SCALE_MAX = 4f

    /** Schriftgröße eines Textstatus in den Grenzen; Unsinn (NaN, unendlich) wird zur automatischen. */
    fun textScale(raw: Float): Float = if (raw.isFinite()) raw.coerceIn(TEXT_SCALE_MIN, TEXT_SCALE_MAX) else 1f

    /** Envelope-Kennung: Status-Umschläge wecken niemanden per Push. */
    fun envelopeTag(storyId: String) = "story:$storyId"

    /**
     * Status aus dem Netz einer Bridge (P6): eines Kontakts dort – oder ein eigener, der im Netz selbst gepostet wurde
     * (Bridge-Link status.own, etwa am Handy in WhatsApp). Eigene aus MeshUp, die auch dorthin gingen, haben kein Netz,
     * nur den Status-Chat.
     */
    fun postedInNet(story: StoryEntity): Boolean = story.network != null

    /**
     * Darf man [story] speichern und als Foto bzw. Video weiterleiten? Eigene immer, fremde, solange der Verfasser es nicht
     * abgeschaltet hat (Status-Datenschutz, Payload.Story.noSave). Status aus anderen Netzen kennen das nicht – erlaubt.
     */
    fun canCopy(story: StoryEntity, myKey: String): Boolean = story.authorKey == myKey || !story.noSave

    /** Höchstens so viele Erwähnungen je Status. */
    const val MAX_MENTIONS = 20

    /**
     * Text und Erwähnungen eines neuen eigenen Status (Bildunterschrift bzw. Textstatus): Leerraum außen weg, höchstens
     * [MAX_TEXT] Zeichen – die Bereiche rücken mit ([Mentions.trimmed]). Erwähnt bleibt nur, wer den Status sehen darf
     * ([audience], nach Status-Datenschutz), ohne „@alle“; die anderen bleiben „@Name“ als Text. Leerer Text = null.
     */
    fun outgoingMentions(text: String?, mentions: List<Mention>, audience: Set<String>): Pair<String?, List<Mention>> {
        val (out, ms) = Mentions.trimmed(text.orEmpty(), mentions, MAX_TEXT)
        if (out.isBlank()) return null to emptyList()
        return out to Mentions.clean(ms.filter { it.id != Mention.ALL && it.id in audience }, out, MAX_MENTIONS)
    }

    /** Erwähnungen eines empfangenen Status: nur brauchbare Bereiche in [text], ohne „@alle“. */
    fun receivedMentions(text: String?, mentions: List<Mention>): List<Mention> =
        Mentions.clean(mentions.filter { it.id != Mention.ALL }, text, MAX_MENTIONS)

    /** Bin ich ([myKey], das Konto) in einem fremden Status erwähnt? */
    fun mentionsMe(story: StoryEntity, myKey: String): Boolean =
        story.authorKey != myKey && Mentions.decode(story.mentions).any { it.id == myKey }

    /**
     * Stand eines Aufrufs nach einem „angesehen“ ([liked] null) oder einem Like bzw. dessen Rücknahme von
     * [viewerKey]. Es zählt der früheste Aufruf. Beim Like gewinnt die letzte Änderung nach [at] – das ist die
     * Uhr des Zuschauers, so ist egal, in welcher Reihenfolge die Umschläge ankommen. [now] begrenzt nur die
     * angezeigte Aufrufzeit; Like-Zeiten werden roh verglichen, sie stammen alle von derselben Uhr.
     */
    fun mergeView(old: StoryViewEntity?, storyId: String, viewerKey: String, at: Long, liked: Boolean?, now: Long): StoryViewEntity {
        val seen = minOf(at, now)
        val view = old?.copy(viewedAt = minOf(old.viewedAt, seen)) ?: StoryViewEntity(storyId, viewerKey, seen)
        return if (liked != null && at > view.likedAt) view.copy(liked = liked, likedAt = at) else view
    }

    /** Linkvorschau an einem Status: Link höchstens so lang, Bild höchstens so groß (wie an Nachrichten). */
    const val MAX_LINK_URL = 2048
    const val MAX_LINK_IMAGE = 64 * 1024

    /**
     * Linkvorschau eines Status (Payload.Story.link), geprüft wie an Nachrichten: nur http(s) bis [MAX_LINK_URL] Zeichen,
     * Titel und Beschreibung gekürzt, ein zu großes Bild fällt weg (aus dem Netz verkleinert es der Aufrufer vorher). Ohne
     * Titel, Beschreibung und Bild bzw. ohne Text, zu dem sie gehört: keine.
     */
    fun link(raw: LinkPreviewInfo?, text: String?): LinkPreviewInfo? {
        val url = raw?.url?.trim()?.takeIf { it.length <= MAX_LINK_URL && (it.startsWith("https://") || it.startsWith("http://")) } ?: return null
        if (text.isNullOrBlank()) return null
        val title = raw.title?.trim()?.take(LinkPreview.MAX_TITLE_LENGTH)?.ifEmpty { null }
        val description = raw.description?.trim()?.take(LinkPreview.MAX_DESCRIPTION_LENGTH)?.ifEmpty { null }
        val image = raw.image?.takeIf { it.isNotEmpty() && it.size <= MAX_LINK_IMAGE }
        if (title == null && description == null && image == null) return null
        return LinkPreviewInfo(url, title, description, image)
    }

    /** Linkvorschau eines gespeicherten Status ohne das Bild (das liest der Aufrufer aus [StoryEntity.linkImagePath]). */
    fun linkOf(story: StoryEntity, image: ByteArray?): LinkPreviewInfo? =
        story.linkUrl?.let { LinkPreviewInfo(it, story.linkTitle, story.linkDescription, image) }

    /** Zeitpunkt der nächsten eigenen Like-Änderung: jetzt, aber immer nach der letzten – auch wenn die Uhr zurückspringt. */
    fun nextLikeAt(last: Long, now: Long): Long = maxOf(now, last + 1)
}
