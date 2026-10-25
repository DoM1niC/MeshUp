package eu.threedns.meshup.networks

import eu.threedns.meshup.data.db.MessageStatus
import eu.threedns.meshup.data.db.NetLoginEntity
import eu.threedns.meshup.data.db.ReceiptEntity

/**
 * Zustell- und Lesebestätigungen aus einem Netz für die Nachrichteninfo – ohne Android, damit es sich testen lässt.
 *
 * Was WhatsApp über die Bridge (bridgev2 + mautrix-whatsapp) meldet:
 *  - **gelesen** als net.receipt je Leser – im Einzelchat das Gegenüber, in Gruppen jedes Mitglied einzeln – „bis zu dieser
 *    Nachricht“ mit der Zeit des Netzes;
 *  - **zugestellt** nur im Einzelchat, je Nachricht als net.ack mit deliveredTo – ohne Zeit (es gilt, wann das Gateway die
 *    Meldung bekam, [Payload.NetAck.at][eu.threedns.meshup.mesh.protocol.Payload.NetAck.at]); in Gruppen übergeht bridgev2
 *    Zustellungen;
 *  - **abgespielt** (Sprachnachrichten) seit Bridge-Link 1.20 (played.v1) als net.receipt mit played je Hörer und genau
 *    dieser Nachricht – mautrix-whatsapp übergeht die Quittung, die eigene Bridge liest sie aus den Rohdaten (Networks.onPlayed).
 *
 * Gespeichert wird wie bei MeshUp-Nachrichten in receipts: Empfänger = x:-ID des Ghosts, ohne Umschlag, nur was gemeldet
 * wurde. Was das Netz nicht meldet, zeigt die Info nicht, sondern sagt es ([Hint]).
 */
object NetReceipts {
    /** Höchstens so weit vor der gemeldeten Nachricht gilt ein „gelesen bis …“ – der Verlauf aus dem Netz kennt keine Bestätigungen. */
    const val WINDOW_MS = 7L * 24 * 3_600_000

    /** Höchstens so viele eigene Nachrichten deckt eine Bestätigung ab. */
    const val MAX_MESSAGES = 200

    /**
     * Ab wann (ausschließlich) deckt „hat bis zur Nachricht von [upTo] gelesen“ eigene Nachrichten ab? Nicht vor der
     * neuesten, die der Leser schon bestätigt hat ([lastConfirmed]), nicht vor seiner letzten eigenen Nachricht
     * ([lastFromReader] – wer schreibt, hat den Chat gelesen, und das hat das Netz damals gemeldet) und höchstens
     * [WINDOW_MS] zurück. Die gemeldete Nachricht selbst gilt immer.
     */
    fun coversFrom(upTo: Long, lastConfirmed: Long?, lastFromReader: Long?): Long =
        maxOf(upTo - WINDOW_MS, lastConfirmed ?: Long.MIN_VALUE, lastFromReader ?: Long.MIN_VALUE)

    /** Zeitpunkt einer Bestätigung: die gemeldete Zeit, wenn sie plausibel ist, sonst die Ankunft ([now]). */
    fun timeOf(at: Long, now: Long): Long = at.takeIf { it in 1..now } ?: now

    // ---------------------------------------------------------------- Gruppen: blau erst, wenn alle gelesen haben

    /*
     * Wie bei WhatsApp werden die Haken einer eigenen Nachricht in einer Netz-Gruppe erst blau, wenn alle gelesen haben –
     * alle Mitglieder laut Bridge (group_members) außer einem selbst und eigenen weiteren Nummern, und nur die, die beim
     * Senden schon dabei waren. Wer keine Lesebestätigungen schickt, hält das Blau auf (bei WhatsApp ebenso). Bis dahin
     * bleibt der Stand, wie er ist („gesendet“; Zustellungen meldet die Bridge in Gruppen nicht).
     */

    /**
     * Seit wann die Mitglieder [members] einer Netz-Gruppe zählen: Wer schon da war, behält seinen Wert ([previous]); wer neu
     * dazukommt, zählt erst für eigene Nachrichten nach [mark] – der Zeit der neuesten Nachricht des Chats, als der Beitritt
     * bekannt wurde (die Bridge liefert der Reihe nach, auch an ein Gerät, das eine Weile offline war; die Uhrzeit beim
     * Empfang wäre dort zu spät). Kannte die App noch keine Mitglieder (neuer Chat, erster Abgleich), zählen alle von
     * Anfang an (0).
     */
    fun joinedAt(previous: Map<String, Long>, members: Collection<String>, mark: Long): Map<String, Long> =
        members.associateWith { if (previous.isEmpty()) 0L else previous[it] ?: mark }

    /**
     * Zeit der neuesten der noch nicht blauen eigenen Nachrichten ([pending]), die alle gelesen haben – bis zu ihr wird alles
     * blau; null = keine. [readByAll] prüft eine Nachricht. Wer eine Nachricht gelesen hat, hat auch die früheren gelesen
     * (das Netz meldet „gelesen bis …“), und wer erst später dazukam, zählt für die früheren nicht: Von allen gelesen sind
     * immer die älteren. Darum genügt eine Suche durch Halbieren – bei [MAX_MESSAGES] Nachrichten höchstens 8 Prüfungen.
     */
    suspend fun newestReadByAll(pending: List<Long>, readByAll: suspend (Long) -> Boolean): Long? {
        val times = pending.distinct().sortedDescending()
        var lo = 0
        var hi = times.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (readByAll(times[mid])) hi = mid else lo = mid + 1
        }
        return times.getOrNull(lo)
    }

    /**
     * Eigene weitere Nummern bei einer Bridge – weitere Logins desselben Besitzers, etwa ein zweites WhatsApp: Netz und
     * Ghost-ID, unter der sie in Gruppen des anderen Logins erscheinen („@whatsapp_49…:bridge.meshup.invalid“; die Login-ID
     * ist die Netz-ID). Sie zählen beim „gelesen von allen“ nicht mit.
     */
    fun ownLoginGhosts(logins: List<NetLoginEntity>): List<Pair<String, String>> =
        logins.filter { it.loginId.isNotBlank() && it.network.isNotBlank() }
            .map { it.network to "@${it.network.lowercase()}_${it.loginId}:${NetIds.SERVER}" }
            .filter { NetIds.isGhostId(it.second) }
            .distinct()

    /**
     * Dieselben Logins als Telefonnummer, wie sie in der Kennungsliste eines Ghosts steht („tel:+49…“) – für Gruppen, in
     * denen die eigene weitere Nummer unter einer anderen ID (etwa „lid-…“) erscheint. Aus der Nummer des Logins bzw. einer
     * Login-ID aus Ziffern.
     */
    fun ownPhoneIdentifiers(logins: List<NetLoginEntity>): List<String> =
        logins.flatMap { listOfNotNull(it.remoteProfile, it.loginId) }
            .filter { PHONE.matches(it.trim()) }
            .map { "tel:+" + it.filter(Char::isDigit) }
            .distinct()

    private val PHONE = Regex("\\+?[0-9][0-9 ()./-]{5,30}")

    /** Stand der Sendung bei der Bridge. */
    enum class State { SENDING, SENT, FAILED }

    /** Was das Netz nicht meldet bzw. noch nicht gemeldet hat – als Hinweis unter der Info. */
    enum class Hint(val key: String) {
        /** Einzelchat: weder zugestellt noch gelesen gemeldet. */
        NOTHING_YET("nothingYet"),

        /** Gruppe: noch keine Lesebestätigung. */
        NOBODY_READ("nobodyRead"),

        /** Gruppe: Das Netz meldet nur, wer gelesen hat – nicht, an wen zugestellt wurde. */
        NO_GROUP_DELIVERY("noGroupDelivery"),

        /** Sprachnachricht: Ob und wann sie abgespielt wurde, meldet das Netz über die Bridge nicht (ohne played.v1). */
        NO_PLAYED("noPlayed"),

        /** Eigene Lesebestätigungen aus – dann wie bei MeshUp auch keine fremden. */
        READ_RECEIPTS_OFF("readReceiptsOff"),
    }

    /** Was die Nachrichteninfo einer eigenen Nachricht in einem Netz-Chat zeigt. */
    data class Info(
        val state: State,
        val group: Boolean,
        /** Gesendet: Zeit der Nachricht – nur mit [State.SENT]. */
        val sentAt: Long?,
        /** Einzelchat: Zeitpunkte des Gegenübers, soweit gemeldet. */
        val readAt: Long? = null,
        val deliveredAt: Long? = null,
        val playedAt: Long? = null,
        /** Einzelchat: laut Häkchen gelesen bzw. zugestellt, ohne bekannten Zeitpunkt (etwa Nachrichten von vor dem Update). */
        val readTimeUnknown: Boolean = false,
        val deliveredTimeUnknown: Boolean = false,
        /** Gruppe: nach höchstem Stand, jeweils neueste zuerst. */
        val playedBy: List<ReceiptEntity> = emptyList(),
        val readBy: List<ReceiptEntity> = emptyList(),
        val deliveredTo: List<ReceiptEntity> = emptyList(),
        /** Gruppe: laut Häkchen gelesen, aber von wem und wann, ist nicht bekannt. */
        val readByUnknown: Boolean = false,
        val hints: List<Hint> = emptyList(),
    ) {
        /** Einzelchat: Zeile „Gelesen“ zeigen – mit Zeit, „nicht bekannt“ oder, sobald zugestellt, „–“. */
        val showRead: Boolean get() = readAt != null || readTimeUnknown || deliveredAt != null || deliveredTimeUnknown

        /** Einzelchat: Zeile „Zugestellt“ zeigen. */
        val showDelivered: Boolean get() = deliveredAt != null || deliveredTimeUnknown || showRead
    }

    /**
     * Info zu einer eigenen Nachricht mit [status] und Zeit [timestamp] in einem Netz-Chat ([group] bzw. Einzelchat mit
     * [peerKey]) aus den gespeicherten [receipts]. [voice] = Sprachnachricht, [readReceipts] = eigene Lesebestätigungen an,
     * [playedReported] = das Netz meldet „abgespielt“ (Bridge-Link 1.20) – dann kein Hinweis, solange es noch niemand hörte.
     */
    fun info(
        status: Int,
        timestamp: Long,
        voice: Boolean,
        group: Boolean,
        peerKey: String?,
        receipts: List<ReceiptEntity>,
        readReceipts: Boolean,
        playedReported: Boolean = false,
    ): Info {
        val state = when (status) {
            MessageStatus.PENDING -> State.SENDING
            MessageStatus.FAILED -> State.FAILED
            else -> State.SENT
        }
        val sent = state == State.SENT
        val hints = mutableListOf<Hint>()
        if (group) {
            val stage = { r: ReceiptEntity ->
                when {
                    r.openedAt != null -> 3
                    r.readAt != null -> 2
                    r.deliveredAt != null -> 1
                    else -> 0
                }
            }
            val playedBy = receipts.filter { stage(it) == 3 }.sortedByDescending { it.openedAt }
            val readBy = receipts.filter { stage(it) == 2 }.sortedByDescending { it.readAt }
            val deliveredTo = receipts.filter { stage(it) == 1 }.sortedByDescending { it.deliveredAt }
            val readByUnknown = sent && playedBy.isEmpty() && readBy.isEmpty() && status == MessageStatus.READ
            if (sent) {
                if (playedBy.isEmpty() && readBy.isEmpty() && !readByUnknown) hints += Hint.NOBODY_READ
                if (deliveredTo.isEmpty()) hints += Hint.NO_GROUP_DELIVERY
                if (voice && playedBy.isEmpty() && !playedReported) hints += Hint.NO_PLAYED
            }
            if (!readReceipts) hints += Hint.READ_RECEIPTS_OFF
            return Info(
                state = state,
                group = true,
                sentAt = timestamp.takeIf { sent },
                playedBy = playedBy,
                readBy = readBy,
                deliveredTo = deliveredTo,
                readByUnknown = readByUnknown,
                hints = hints,
            )
        }
        val r = receipts.firstOrNull { it.recipientKey == peerKey } ?: receipts.firstOrNull()
        val readAt = r?.readAt.takeIf { sent }
        val deliveredAt = (r?.deliveredAt ?: r?.readAt).takeIf { sent }
        val playedAt = r?.openedAt.takeIf { sent }
        val readTimeUnknown = sent && readAt == null && status == MessageStatus.READ
        val deliveredTimeUnknown = sent && deliveredAt == null && status >= MessageStatus.DELIVERED
        if (sent) {
            if (readAt == null && deliveredAt == null && !readTimeUnknown && !deliveredTimeUnknown) hints += Hint.NOTHING_YET
            if (voice && playedAt == null && !playedReported) hints += Hint.NO_PLAYED
        }
        if (!readReceipts) hints += Hint.READ_RECEIPTS_OFF
        return Info(
            state = state,
            group = false,
            sentAt = timestamp.takeIf { sent },
            readAt = readAt,
            deliveredAt = deliveredAt,
            playedAt = playedAt,
            readTimeUnknown = readTimeUnknown,
            deliveredTimeUnknown = deliveredTimeUnknown,
            hints = hints,
        )
    }
}
