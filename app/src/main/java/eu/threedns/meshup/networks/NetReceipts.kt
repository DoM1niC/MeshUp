package eu.threedns.meshup.networks

import eu.threedns.meshup.data.db.MessageStatus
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
 *  - **abgespielt** (Sprachnachrichten) gar nicht – mautrix-whatsapp übergeht diese Quittung.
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

        /** Sprachnachricht: Ob und wann sie abgespielt wurde, meldet das Netz über die Bridge nicht. */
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
     * [peerKey]) aus den gespeicherten [receipts]. [voice] = Sprachnachricht, [readReceipts] = eigene Lesebestätigungen an.
     */
    fun info(status: Int, timestamp: Long, voice: Boolean, group: Boolean, peerKey: String?, receipts: List<ReceiptEntity>, readReceipts: Boolean): Info {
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
                if (voice && playedBy.isEmpty()) hints += Hint.NO_PLAYED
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
            if (voice && playedAt == null) hints += Hint.NO_PLAYED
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
