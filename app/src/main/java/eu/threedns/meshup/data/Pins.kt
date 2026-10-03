package eu.threedns.meshup.data

import eu.threedns.meshup.R
import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.data.db.PinEntity

/**
 * Regeln für angepinnte Nachrichten (wie bei WhatsApp): für alle im Chat, für 24 Stunden, 7 oder
 * 30 Tage, höchstens drei zugleich – eine neue löst die älteste ab. Rein, damit sich die Regeln ohne
 * Gerät prüfen lassen; Senden und Speichern macht [ChatRepository], Empfangen [IncomingHandler].
 */
object Pins {
    /** Höchstens so viele laufende Pins je Chat. */
    const val MAX = 3

    private const val HOUR_MS = 3600_000L
    private const val DAY_MS = 24 * HOUR_MS

    /** Wählbare Dauern: 24 Stunden, 7 Tage, 30 Tage. */
    val DURATIONS = listOf(DAY_MS, 7 * DAY_MS, 30 * DAY_MS)

    /** Vorauswahl im Dialog. */
    const val DEFAULT_DURATION = 7 * DAY_MS

    /** Längste Dauer, die ein Empfänger annimmt (30 Tage und etwas Spielraum). */
    const val MAX_DURATION_MS = 30 * DAY_MS + HOUR_MS

    /**
     * Was sich anpinnen lässt: was jemand geschrieben oder geschickt hat – keine Hinweise, keine
     * Anrufe, nichts Gelöschtes und keine „Einmal ansehen“-Medien.
     */
    fun canPin(m: MessageEntity): Boolean =
        !m.deleted && m.kind != MessageKind.SYSTEM && m.kind != MessageKind.CALL && !ChatRepository.isViewOnce(m)

    /**
     * Darf jemand anpinnen bzw. lösen? Im Einzelchat beide; in Gruppen die Mitglieder – ist die
     * Gruppe auf Admins beschränkt, nur die Admins.
     */
    fun mayPin(group: Boolean, member: Boolean, admin: Boolean, adminsOnly: Boolean): Boolean =
        !group || (member && (admin || !adminsOnly))

    /**
     * Ende eines empfangenen Pins nach der eigenen Uhr: Dauer ab Empfang, damit falsch gehende Uhren
     * nicht stören. 0 = gelöst, null = ungültige Dauer (Umschlag verwerfen).
     */
    fun untilFor(durationMs: Long, now: Long): Long? = when {
        durationMs == 0L -> 0L
        durationMs < 0 || durationMs > MAX_DURATION_MS -> null
        else -> now + durationMs
    }

    /** Eine Änderung gilt nur, wenn sie neuer ist als die gespeicherte – verspätete ältere überholen nicht. */
    fun isNewer(existing: PinEntity?, at: Long): Boolean = existing == null || at > existing.changedAt

    /**
     * Laufende Pins, die ein neuer Pin für [messageId] ablöst: Danach sind es höchstens [MAX], die
     * ältesten fallen weg. [active] neueste zuerst.
     */
    fun displaced(active: List<PinEntity>, messageId: String): List<PinEntity> =
        active.filter { it.messageId != messageId }.drop(MAX - 1)

    /** Systemhinweis im Verlauf: „Du hast eine Nachricht angepinnt.“ bzw. „Anna hat …“ ([who] null = man selbst). */
    fun pinnedText(who: String?, texts: TextSource = AppTexts): String =
        if (who == null) texts.get(R.string.pin_sys_you) else texts.get(R.string.pin_sys_other, who)

    /** Systemhinweis, wenn ein Admin ändert, wer anpinnen darf ([who] null = man selbst). */
    fun policyText(who: String?, adminsOnly: Boolean, texts: TextSource = AppTexts): String = when {
        who == null && adminsOnly -> texts.get(R.string.pin_policy_sys_admins_you)
        who == null -> texts.get(R.string.pin_policy_sys_all_you)
        adminsOnly -> texts.get(R.string.pin_policy_sys_admins_other, who)
        else -> texts.get(R.string.pin_policy_sys_all_other, who)
    }
}
