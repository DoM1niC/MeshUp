package eu.threedns.meshup.desktop

import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.networks.NetWriteAccess

/**
 * Funktionsstufe 49 (desktop/src/renderer/communities.js, app.js renderComposer): Schreibrechte in Netz-Chats (Bridge-Link 1.25,
 * readonly.v1, networks.NetWriteAccess) – der Computer zeigt statt der Eingabe denselben Hinweis wie die App. Das Handy
 * entscheidet (auch für ältere Bridges ohne readOnly, dann wie community.v1), der Computer zeigt nur an.
 *
 * Netz-Chats in „chats“ tragen [chatFields]: `readOnly` (true = Hinweis statt Eingabe, false = Eingabe) und bei true
 * `writeNotice` – "admins" („Nur Admins können Nachrichten senden“), "moderators" („Nur Admins und Moderatoren …“), "level"
 * („Schreiben erst ab Stufe {sendLevel} – du hast {ownLevel}“, Matrix) bzw. "denied" („Du darfst in diesem Chat nicht
 * schreiben“) –, bei "level" dazu `sendLevel` und `ownLevel`. An anderen Chats fehlt alles (MeshUp-Gruppen: `announce` seit
 * Stufe 47). Ältere Handys schicken kein `readOnly` – der Computer bleibt dann bei `announce`/`selfAdmin` (Stufe 46).
 */
internal object DesktopWriteAccess {
    /** Ab dieser Stufe des Handys (DesktopProtocol.API_LEVEL, phonecompat.js). */
    const val API = 49

    const val ADMINS = "admins"
    const val MODERATORS = "moderators"
    const val LEVEL = "level"
    const val DENIED = "denied"

    /** Name des Hinweises für „chats“. */
    fun noticeName(n: NetWriteAccess.Notice): String = when (n) {
        NetWriteAccess.Notice.AdminsOnly -> ADMINS
        NetWriteAccess.Notice.AdminsAndModerators -> MODERATORS
        is NetWriteAccess.Notice.Level -> LEVEL
        NetWriteAccess.Notice.NotAllowed -> DENIED
    }

    /**
     * Felder eines Chats in „chats“ (an anderen als Netz-Chats null, fehlen also). Seit Stufe 52 (DesktopNetInvites, Bridge-Link 1.28)
     * dazu `threadReplies` (true = im Thread steht die Eingabe trotz `readOnly` – Kommentare in Ankündigungsgruppen; sonst fehlt es).
     */
    fun chatFields(c: ConversationEntity, network: Boolean): Array<Pair<String, Any?>> {
        val n = if (network) NetWriteAccess.notice(c) else null
        val level = n as? NetWriteAccess.Notice.Level
        return arrayOf(
            "readOnly" to (if (network) n != null else null),
            "writeNotice" to n?.let(::noticeName),
            "sendLevel" to level?.need,
            "ownLevel" to level?.own,
            "threadReplies" to (network && n != null && NetWriteAccess.threadReplies(c)).takeIf { it },
        )
    }
}
