package eu.threedns.meshup.devices

import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.data.db.MessageStatus
import eu.threedns.meshup.util.Mentions

/**
 * Mehrgeräte Phase 5b: was eine Lieferung des Lückenfüllers ([GapItem]) hier bewirkt – ohne Android. Eine fehlende
 * Nachricht wird zu genau der Zeile, die das andere eigene Gerät hat: mit seiner Zeit, gelesen oder ungelesen wie dort,
 * ohne Benachrichtigung (nachgeliefert ist immer alt). Eine vorhandene gleicht nur ihren Zustand an – und nur in eine
 * Richtung: gelöscht, gelesen, abgespielt und geöffnet werden nie zurückgenommen, eine Bearbeitung gilt nur, wenn sie
 * neuer ist. So ändert dieselbe Lieferung zweimal nichts.
 */
object GapItems {
    /** Nachrichten-IDs wie beim Empfang, auch mit dem Zusatz „~absender“ (gleiche ID von zwei Absendern). */
    private val MESSAGE_ID = Regex("^[A-Za-z0-9-]{1,64}(~[0-9a-f]{8})?$")
    private val KEY = Regex("^[0-9a-f]{64}$")
    private val GROUP_ID = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")

    /** Was ein eigenes Gerät nie liefert: Hinweise und Anrufeinträge schreibt jedes Gerät selbst. */
    private val KINDS = (MessageKind.TEXT..MessageKind.STICKER_PACK).toSet() - MessageKind.SYSTEM - MessageKind.CALL

    fun isGroup(chat: String): Boolean = GROUP_ID.matches(chat)

    /**
     * Benachrichtigt eine ankommende Nachricht (Chat nicht offen)? Nicht, wenn sie als Funkspruch schon live zu hören war
     * ([heardLive]) oder auf einem anderen eigenen Gerät schon gelesen ist ([readElsewhere]) – und nie, wenn sie nachgeliefert
     * wird ([catchUp]: kam während der Kopplung am Hauptgerät an, data.IncomingHandler). Was der Lückenfüller bringt, geht gar
     * nicht erst diesen Weg (data.OwnGapStore übernimmt still).
     */
    fun notifies(heardLive: Boolean, readElsewhere: Boolean, catchUp: Boolean): Boolean = !heardLive && !readElsewhere && !catchUp

    /**
     * Passt [item] zu diesem Konto ([myKey])? Eigene Nachrichten tragen das eigene Konto als Absender, fremde ein anderes;
     * in einem Einzelchat kommen fremde nur vom Gegenüber; nie ein Chat mit dem eigenen Konto.
     */
    fun valid(item: GapItem, myKey: String): Boolean {
        if (!MESSAGE_ID.matches(item.id) || item.kind !in KINDS || !KEY.matches(item.sender)) return false
        if (item.outgoing != (item.sender == myKey)) return false
        return when {
            isGroup(item.chat) -> true
            KEY.matches(item.chat) -> item.chat != myKey && (item.outgoing || item.sender == item.chat)
            else -> false
        }
    }

    /**
     * Die Zeile für eine hier fehlende Nachricht aus [item] – mit den hier gespeicherten Dateien ([mediaPath],
     * [linkImagePath]) und dem Manifest einer P2P-Datei ([fileId]). null = nicht übernehmen: ungültig, nur ein Zustand oder
     * schon abgelaufen (selbstlöschend). Zeiten nie in der Zukunft; „Einmal ansehen“ kommt ohne Medium – eingehend gilt es
     * hier als geöffnet. Ein eigener Live-Standort, den dieses Gerät ([myDevice]) gar nicht teilt, läuft mit dem Gerät, das
     * ihn teilt; Sterne bleiben je Gerät. Erwähnungen nur in Gruppen; ob ich gemeint bin, entscheidet dieses Gerät wie beim
     * Empfang (der Lückenfüller kennt nur Chats der Hauptidentität – gemeint ist also das Konto).
     */
    fun entity(item: GapItem, myKey: String, myDevice: String, now: Long, mediaPath: String?, linkImagePath: String?, fileId: String?): MessageEntity? {
        if (!item.full || !valid(item, myKey)) return null
        if (item.expiresAt in 1..now) return null
        val deleted = item.deleted
        val live = item.outgoing && item.kind == MessageKind.LOCATION && item.liveUntil > now
        val mentions = if (deleted || !isGroup(item.chat)) emptyList() else Mentions.clean(item.mentions, item.text)
        return MessageEntity(
            id = item.id,
            conversationId = item.chat,
            senderKey = item.sender,
            outgoing = item.outgoing,
            kind = item.kind,
            text = if (deleted) null else item.text,
            mediaPath = if (deleted || item.viewOnce) null else mediaPath,
            mediaWidth = item.mediaWidth.coerceIn(0, 100_000),
            mediaHeight = item.mediaHeight.coerceIn(0, 100_000),
            mediaDuration = item.mediaDuration.coerceAtLeast(0),
            waveform = if (deleted) null else item.waveform?.take(WAVEFORM_MAX)?.toByteArray(),
            played = item.outgoing || item.played,
            fileId = if (deleted || item.viewOnce) null else fileId,
            replyToId = item.replyTo?.takeIf { MESSAGE_ID.matches(it) },
            // Thread (data.Threads): wie beim Empfang geprüft – die Wurzel ist eine Nachrichten-ID, nie die Nachricht selbst.
            threadRootId = threadOf(item),
            replyFallback = eu.threedns.meshup.data.Threads.fallback(item.replyFallback, item.replyTo?.takeIf { MESSAGE_ID.matches(it) }, threadOf(item)),
            timestamp = item.timestamp.coerceIn(1, now),
            sentAt = item.sentAt.coerceAtLeast(1),
            status = if (item.outgoing) item.status.coerceIn(MessageStatus.PENDING, MessageStatus.FAILED) else MessageStatus.DELIVERED,
            read = item.outgoing || item.read,
            deleted = deleted,
            forwarded = item.forwarded,
            linkUrl = if (deleted) null else item.linkUrl?.takeIf { it.length <= 2048 && (it.startsWith("https://") || it.startsWith("http://")) },
            linkTitle = if (deleted) null else item.linkTitle?.take(200),
            linkDescription = if (deleted) null else item.linkDescription?.take(300),
            linkImagePath = if (deleted) null else linkImagePath,
            latitude = item.latitude?.takeIf { it.isFinite() && it in -90.0..90.0 },
            longitude = item.longitude?.takeIf { it.isFinite() && it in -180.0..180.0 },
            accuracy = item.accuracy.coerceIn(0f, 100_000f),
            liveUntil = item.liveUntil.coerceAtLeast(0),
            locationUpdatedAt = item.locationUpdatedAt.coerceIn(0, now),
            expiresAt = item.expiresAt.coerceAtLeast(0),
            editedAt = item.editedAt.coerceAtLeast(0),
            storyId = item.storyId?.takeIf { MESSAGE_ID.matches(it) },
            albumId = item.albumId?.takeIf { MESSAGE_ID.matches(it) },
            albumIndex = item.albumIndex.coerceIn(0, 100),
            viewOnce = item.viewOnce,
            // Ohne Medium lässt es sich hier nicht öffnen: eingehend gleich „geöffnet“ (dort kann man es noch ansehen).
            viewedAt = if (item.viewOnce && !item.outgoing) item.viewedAt.takeIf { it > 0 } ?: now else item.viewedAt.coerceAtLeast(0),
            radio = item.radio && item.kind == MessageKind.VOICE,
            // Videonotiz: Das Kennzeichen steckt im Manifest der Datei.
            videoNote = item.kind == MessageKind.FILE && fileId != null && eu.threedns.meshup.files.VideoNote.accepts(item.file, viewOnce = item.viewOnce),
            requestState = item.requestState.coerceIn(0, 3),
            requestUntil = item.requestUntil.coerceAtLeast(0),
            liveDevice = item.liveDevice?.takeIf { live && it != myDevice && KEY.matches(it) },
            mentions = Mentions.encode(mentions),
            mentionsMe = !item.outgoing && Mentions.mentionsMe(mentions, myKey, myKey),
            // Sticker nur an Foto bzw. Datei, geprüft wie beim Empfang (die ID rechnet erst die Datei nach).
            sticker = if (deleted || item.viewOnce || (item.kind != MessageKind.IMAGE && item.kind != MessageKind.FILE)) {
                null
            } else {
                eu.threedns.meshup.data.Stickers.decode(item.sticker)?.let { eu.threedns.meshup.data.Stickers.encode(eu.threedns.meshup.data.Stickers.clean(it)) }
            },
        )
    }

    /** Thread einer gelieferten Nachricht (MessageEntity.threadRootId): eine gültige ID, nicht sie selbst; sonst Haupt-Timeline. */
    private fun threadOf(item: GapItem): String? =
        eu.threedns.meshup.data.Threads.incoming(item.thread, item.id, story = item.storyId != null && item.kind != MessageKind.STORY)
            ?.takeIf { MESSAGE_ID.matches(it) }

    /**
     * Was eine Lieferung an der vorhandenen Nachricht [local] ändert – nur Zuwachs: [delete] (für alle gelöscht), [edit]
     * (neuerer Text mit seiner Zeit), [read], [played], [viewedAt] (eingehendes „Einmal ansehen“ geöffnet) und die Häkchen
     * einer eigenen Nachricht ([receipts], beim Zusammenführen wachsen auch sie nur). null = nichts zu tun.
     */
    data class StateChange(
        val delete: Boolean = false,
        val edit: Pair<String, Long>? = null,
        val read: Boolean = false,
        val played: Boolean = false,
        val viewedAt: Long = 0,
        val receipts: List<GapReceipt> = emptyList(),
    )

    fun stateChange(local: MessageEntity, item: GapItem): StateChange? {
        if (local.id != item.id || local.outgoing != item.outgoing) return null
        val delete = item.deleted && !local.deleted
        val edit = item.text?.takeIf {
            !item.deleted && !local.deleted && item.editedAt > local.editedAt && it.isNotBlank() &&
                (local.kind == MessageKind.TEXT || local.kind == MessageKind.IMAGE)
        }?.let { it to item.editedAt }
        val read = !local.outgoing && item.read && !local.read
        val played = !local.outgoing && local.kind == MessageKind.VOICE && item.played && !local.played
        val viewedAt = if (!local.outgoing && local.viewOnce && local.viewedAt == 0L && item.viewedAt > 0) item.viewedAt else 0
        val receipts = if (local.outgoing) item.receipts else emptyList()
        if (!delete && edit == null && !read && !played && viewedAt == 0L && receipts.isEmpty()) return null
        return StateChange(delete, edit, read, played, viewedAt, receipts)
    }

    private const val WAVEFORM_MAX = 128
}
