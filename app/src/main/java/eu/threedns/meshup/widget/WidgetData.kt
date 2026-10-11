package eu.threedns.meshup.widget

import eu.threedns.meshup.R
import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.data.TextSource
import eu.threedns.meshup.data.db.ChatListRow
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.data.db.StoryEntity
import eu.threedns.meshup.ui.stories.StoryLists

/** Status-Ring um ein Profilbild im Widget. */
enum class StoryRing { NONE, SEEN, UNSEEN }

/** Ein Chat, wie ihn die Widgets zeigen. */
data class WidgetChat(
    val id: String,
    val title: String,
    val avatarPath: String?,
    val group: Boolean,
    /** Vorschau der letzten Nachricht – leer, wenn Vorschauen aus sind und nichts Neues da ist. */
    val preview: String,
    val time: Long,
    val unread: Int,
    val pinned: Boolean,
    val favorite: Boolean,
    val ring: StoryRing,
)

/** Alles, was die Widgets zeigen – einmal gebaut, von allen Widgets genutzt. */
data class WidgetSnapshot(
    /** Chats, die in Widgets erscheinen dürfen (ohne Pseudonyme, Blockierte, verlassene Gruppen). */
    val chats: List<WidgetChat>,
    /** Chats mit Ungelesenem – wie die Zahl am Chats-Tab. */
    val unreadChats: Int,
    val previews: Boolean,
) {
    fun chat(id: String?): WidgetChat? = id?.let { wanted -> chats.firstOrNull { it.id == wanted } }

    companion object {
        val EMPTY = WidgetSnapshot(emptyList(), 0, previews = true)
    }
}

/** Auswahl und Maße der Widgets – rein, damit sie prüfbar bleiben. */
object WidgetPicks {
    /** Höhe einer Chat-Zeile im Karten-Widget in dp. */
    const val ROW = 46f

    /**
     * Prüfsumme eines Stands für „schon so gezeichnet?“ (WidgetSource) – über Neustarts des Prozesses gleich (keine
     * Objekt-Kennungen), mit dem Tag ([day], etwa Tage seit 1970), damit Uhrzeit bzw. „gestern“ einmal am Tag nachziehen.
     */
    fun stamp(snapshot: WidgetSnapshot, day: Long = System.currentTimeMillis() / 86_400_000L): String =
        "$day:" + Integer.toHexString(snapshot.toString().hashCode())

    /**
     * Feste Höhe im Karten-Widget: Innenabstand (2 × 8), Kopf (30), Abstände (2 + 4) und – außer im
     * kompakten – die Schnellknöpfe unten (36). Ein übliches 4×2 (rund 180 dp) zeigt so zwei Chats.
     */
    private const val FIXED = 88f
    private const val FIXED_COMPACT = 48f

    /** Passt nicht einmal eine Zeile über die Schnellknöpfe, stehen sie als kleine Symbole im Kopf. */
    private const val COMPACT_BELOW = FIXED + ROW

    /** Breite einer Spalte der Kontakt-Reihe in dp. */
    private const val COLUMN = 70f

    /** Karten-Widget: wie die Chatliste – angeheftete zuerst, dann die neuesten. */
    fun recent(chats: List<WidgetChat>, limit: Int): List<WidgetChat> =
        chats.sortedWith(compareByDescending<WidgetChat> { it.pinned }.thenByDescending { it.time }).take(limit)

    /** Kontakt-Reihe: Favoriten zuerst, dann die übrigen letzten Chats, jeweils neueste zuerst. */
    fun row(chats: List<WidgetChat>, limit: Int): List<WidgetChat> {
        val byTime = chats.sortedByDescending { it.time }
        return (byTime.filter { it.favorite } + byTime.filterNot { it.favorite }).take(limit)
    }

    /** Sehr flaches Karten-Widget: Schnellknöpfe klein im Kopf statt groß unten. */
    fun compact(heightDp: Float): Boolean = heightDp < COMPACT_BELOW

    /** So viele Chat-Zeilen passen ins Karten-Widget ([heightDp] = Höhe des Widgets), eine bis sechs. */
    fun rowsFor(heightDp: Float): Int =
        ((heightDp - if (compact(heightDp)) FIXED_COMPACT else FIXED) / ROW).toInt().coerceIn(1, 6)

    /** So viele Profilbilder passen in die Kontakt-Reihe. */
    fun columnsFor(widthDp: Float): Int = (widthDp / COLUMN).toInt().coerceIn(3, 6)

    /** Ring: ungesehene Status im Instagram-Verlauf, sonst grau, ohne Status keiner. [viewed] je laufendem Status. */
    fun ring(viewed: List<Boolean>?): StoryRing = when {
        viewed.isNullOrEmpty() -> StoryRing.NONE
        viewed.any { !it } -> StoryRing.UNSEEN
        else -> StoryRing.SEEN
    }

    /**
     * Laufende Status je Verfasser (gesehen?) – nur gespeicherte, nicht blockierte Kontakte, wie im Status-Tab;
     * stummgeschaltete ([muted]) ohne Ring wie in der Chatliste.
     */
    fun rings(stories: List<StoryEntity>, visibleAuthors: Set<String>, now: Long, muted: Set<String> = emptySet()): Map<String, List<Boolean>> =
        StoryLists.rings(stories, visibleAuthors, muted, now)

    /** Zahl in der Plakette. */
    fun badge(count: Int): String = if (count > 99) "99+" else count.toString()

    /** Vorname bzw. erstes Wort – unter den kleinen Profilbildern der Kontakt-Reihe. */
    fun shortName(title: String): String = title.trim().split(Regex("\\s+")).firstOrNull()?.takeIf { it.isNotEmpty() } ?: title
}

/** Texte der Widgets – rein, mit [TextSource] wie die übrigen Texte der App. */
object WidgetTexts {
    /**
     * Vorschau der letzten Nachricht wie in der Chatliste, als ein Text: „Du: …“ bzw. „Anna: …“ in
     * Gruppen, Symbole für Fotos, Sprachnachrichten, Dateien und Standorte. Mit [previews] = false nur
     * „N neue Nachrichten“ (bzw. nichts, wenn alles gelesen ist).
     */
    fun preview(row: ChatListRow, previews: Boolean, texts: TextSource): String {
        val unread = row.conversation.unreadCount
        if (!previews) return if (unread > 0) texts.plural(R.plurals.widget_new_messages, unread, unread) else ""
        val kind = row.lastKind ?: return row.conversation.draft?.let { texts.get(R.string.home_draft, it) }.orEmpty().oneLine()
        if (row.lastDeleted == true) {
            return texts.get(if (row.lastOutgoing == true) R.string.home_you_deleted_message else R.string.home_message_deleted)
        }
        val body = if (row.lastSticker != null) {
            eu.threedns.meshup.data.Stickers.label(eu.threedns.meshup.data.Stickers.decode(row.lastSticker), texts.get(R.string.sticker_label))
        } else when (kind) {
            // Text und Bildunterschriften ohne Markierungszeichen der Formatierung (Widgets können nicht formatieren).
            MessageKind.IMAGE -> "📷 " + (row.lastText?.let(eu.threedns.meshup.util.TextFormat::plain) ?: texts.get(R.string.home_photo))
            MessageKind.VOICE -> "🎤 " + texts.get(R.string.home_voice_message)
            // „🎬 Name“, „🎵 Titel“ (ohne Tags der Dateiname), „📎 Name“.
            MessageKind.FILE -> eu.threedns.meshup.data.FilePreview.of(row.lastText, row.lastFileName, row.lastFileMime, texts, videoNote = row.lastVideoNote == true).line
            MessageKind.LOCATION -> "📍 " + texts.get(R.string.home_location)
            MessageKind.POLL -> texts.get(R.string.poll_preview, row.lastText.orEmpty())
            MessageKind.LOCATION_REQUEST -> eu.threedns.meshup.data.LocationRequests.preview(row.lastOutgoing == true, texts)
            MessageKind.CALL -> "📞 " + row.lastText.orEmpty()
            MessageKind.CONTACT, MessageKind.EVENT -> eu.threedns.meshup.cards.Cards.preview(kind, row.lastText, texts).orEmpty()
            MessageKind.TEXT -> eu.threedns.meshup.util.TextFormat.plain(row.lastText.orEmpty())
            else -> row.lastText.orEmpty()
        }.oneLine()
        val isGroup = row.conversation.type == ConversationType.GROUP
        return when {
            kind == MessageKind.SYSTEM || kind == MessageKind.CALL -> body
            row.lastOutgoing == true -> texts.get(R.string.home_search_you, body)
            isGroup && !row.lastSenderName.isNullOrBlank() -> "${row.lastSenderName}: $body"
            else -> body
        }
    }

    /** Titel wie in der Chatliste (Spitzname, Profilname, Kurzkennung; Gruppen mit Rückfall „Gruppe“). */
    fun title(row: ChatListRow, texts: TextSource): String = when (row.conversation.type) {
        ConversationType.GROUP -> row.conversation.title?.takeIf { it.isNotBlank() } ?: texts.get(R.string.home_group)
        // Netz-Chat: Name laut Bridge (Einzelchat: Kontakt, Gruppe: Gruppenname) – x:-IDs haben keinen MeshUp-Kontakt.
        ConversationType.NETWORK -> row.conversation.title?.takeIf { it.isNotBlank() }
            ?: row.peerName?.takeIf { it.isNotBlank() && row.conversation.peerKey != null }
            ?: texts.get(if (row.conversation.peerKey == null) R.string.home_group else R.string.net_unknown_contact)
        else -> row.peerAlias?.takeIf { it.isNotBlank() } ?: row.peerName?.takeIf { it.isNotBlank() }
            ?: ChatRepository.fallbackName(row.conversation.peerKey.orEmpty())
    }

    private fun String.oneLine(): String = replace(Regex("\\s+"), " ").trim().take(MAX_PREVIEW)

    private const val MAX_PREVIEW = 120
}
