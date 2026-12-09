package eu.threedns.meshup.networks

import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.mesh.protocol.Payload

/**
 * Schreibrechte in Netz-Chats (Bridge-Link 1.25, readonly.v1, docs/netze.md): Darf ich in einem Chat keine Nachrichten senden,
 * steht statt der Eingabeleiste ein Hinweis – in der App (ui.chat.ChatScreen) und am Computer (DesktopProtocol.chatJson, Stufe 49).
 *
 * Die Bridge rechnet es aus den Stufen des Netzes (eigene Stufe unter der für Nachrichten, Ankündigungsgruppe ohne Admin-Rechte,
 * verlassen) und sagt bei readOnly, wer schreiben darf: [ROLE_ADMIN], [ROLE_MODERATOR] bzw. bei Matrix die Zahlen. Ohne
 * readOnly-Angabe (ältere Bridge) bleibt es beim Hinweis aus community.v1 – nur Admins senden, und ich bin keiner
 * ([NetCommunity.sendLocked]). Reaktionen und Umfrage-Stimmen bleiben wie bisher (das Netz entscheidet).
 *
 * Seit Bridge-Link 1.28 (threadreplies.v1): In der Ankündigungsgruppe einer WhatsApp-Community dürfen Mitglieder Ankündigungen
 * kommentieren – die Bridge meldet dann neben readOnly auch threadReplies ([ConversationEntity.netThreadReplies]). Im Thread
 * steht dort die Eingabe, in der Haupt-Timeline bleibt der Hinweis.
 */
object NetWriteAccess {
    const val ROLE_ADMIN = "admin"
    const val ROLE_MODERATOR = "moderator"

    /** Was statt der Eingabeleiste steht. */
    sealed interface Notice {
        /** „Nur Admins können Nachrichten senden“. */
        data object AdminsOnly : Notice

        /** „Nur Admins und Moderatoren können Nachrichten senden“ (Matrix: Schreibstufe 50). */
        data object AdminsAndModerators : Notice

        /** Matrix: andere Stufe nötig (etwa 25 oder 75; [need], [own]) – angezeigt wie [NotAllowed], ohne Zahlen. */
        data class Level(val need: Int, val own: Int) : Notice

        /** „Kein Recht, hier zu schreiben“ (verlassen, stummgeschaltet, Recht im Netz fehlt). */
        data object NotAllowed : Notice
    }

    /**
     * Hinweis für den Netz-Chat [c] statt der Eingabeleiste; null = Eingabe (bzw. kein Netz-Chat, Community). [inThread] = die
     * Thread-Ansicht – dort steht die Eingabe auch ohne Schreibrecht, wenn das Netz Antworten im Thread erlaubt ([threadReplies]).
     */
    fun notice(c: ConversationEntity?, inThread: Boolean = false): Notice? {
        if (c == null || c.type != ConversationType.NETWORK || c.netKind == NetCommunity.KIND_SPACE) return null
        if (inThread && threadReplies(c)) return null
        return when (c.netReadOnly) {
            null -> Notice.AdminsOnly.takeIf { NetCommunity.sendLocked(c) }
            false -> null
            true -> {
                val need = c.netSendLevel
                val own = c.netOwnLevel
                when {
                    c.netSendRole == ROLE_ADMIN -> Notice.AdminsOnly
                    c.netSendRole == ROLE_MODERATOR -> Notice.AdminsAndModerators
                    need != null && own != null -> Notice.Level(need, own)
                    // Bridge nennt keine Rolle, aber „nur Admins senden“ (community.v1): der bisherige Text.
                    (c.netAnnounce || NetCommunity.isAnnouncement(c)) && !c.netSelfAdmin -> Notice.AdminsOnly
                    else -> Notice.NotAllowed
                }
            }
        }
    }

    /** Darf ich im Netz-Chat [c] nicht schreiben (Hinweis statt Eingabe)? [inThread] wie bei [notice]. */
    fun readOnly(c: ConversationEntity?, inThread: Boolean = false): Boolean = notice(c, inThread) != null

    /**
     * Darf ich im Netz-Chat [c] in Threads antworten, obwohl ich in der Haupt-Timeline nicht schreiben darf (Bridge-Link 1.28,
     * threadreplies.v1 – Kommentare in der Ankündigungsgruppe)? Nur zusammen mit readOnly true.
     */
    fun threadReplies(c: ConversationEntity?): Boolean = c != null && c.netReadOnly == true && c.netThreadReplies

    /**
     * Schreibrechte aus [chat] übernehmen (Networks.onChat): genau, was die Bridge sagt – NetChat ist immer der ganze Stand, ohne
     * readOnly (ältere Bridge) also alles null. Rolle und Stufen nur bei readOnly, die Stufen nur zusammen, Unbekanntes fällt weg.
     */
    fun copyFrom(conv: ConversationEntity, chat: Payload.NetChat): ConversationEntity {
        val ro = chat.readOnly
        val levels = ro == true && chat.sendLevel != null && chat.ownLevel != null
        return conv.copy(
            netReadOnly = ro,
            netSendRole = chat.sendRole?.takeIf { ro == true && (it == ROLE_ADMIN || it == ROLE_MODERATOR) },
            netSendLevel = chat.sendLevel?.takeIf { levels },
            netOwnLevel = chat.ownLevel?.takeIf { levels },
            netThreadReplies = ro == true && chat.threadReplies,
        )
    }
}
