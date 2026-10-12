package eu.threedns.meshup.desktop

import eu.threedns.meshup.data.db.CallRow
import eu.threedns.meshup.data.db.CallStatus
import eu.threedns.meshup.networks.NetIds
import eu.threedns.meshup.networks.Networks
import kotlinx.serialization.json.JsonObject

/**
 * Anrufliste am Computer (Funktionsstufe 16) – dieselben Einträge wie im Reiter „Anrufe“ der App (ui.home.CallsTab). Ohne
 * Android, damit es sich testen lässt; beantwortet wird in [DesktopApi], das Ereignis startet DesktopBridge.
 *
 * `{t: "calls", limit?}` → `{calls: […]}`, neueste zuerst, `limit` [DEFAULT_LIMIT], höchstens [MAX_LIMIT]. Ändert sich die
 * Liste, kommt `{t: "event", e: "calls", calls: […]}` mit den neuesten [EVENT_LIMIT] – gleich beim Verbinden und nur an
 * Computer ab Stufe [API] ([eventWanted]; ältere überläsen es ohnehin). Je Eintrag ([entry]):
 *  - `id`, `time` (Beginn, ms), `sec` (Dauer), `outgoing`, `video`
 *  - `status` = einer aus [STATUSES] ([status]); `missed` = eingehend und nicht angenommen (rot wie in der App)
 *  - `chat`: Chat zum Öffnen (Einzelchat mit dem Gegenüber, die Gruppe bzw. der Netz-Chat); null, wenn es ihn nicht (mehr)
 *    gibt bzw. die Chatliste ihn nicht zeigt – dann geht es über „startChat“ mit `peerKey`
 *  - `peerKey`: MeshUp-Kontakt eines Einzelanrufs; null bei Gruppenanrufen und Anrufen in einem anderen Netz
 *  - `title` (Name wie in der App), `avatarId` (Bild per „avatar“), `group` (Gruppenanruf, auch in einer Netz-Gruppe)
 *  - `network`, `netLabel`: Anruf in einem anderen Netz (Plakette „über …“; zurückrufen geht dort nur am Handy)
 *
 * Stufe [DELETE_API]: `{t: "callsDelete", ids}` bzw. `{t: "callsDelete", all: true}` → `{deleted}` löscht aus der Anrufliste
 * (ChatRepository.deleteCalls bzw. clearCallLog, auch auf den anderen eigenen Geräten); die Hinweise in den Chats bleiben.
 */
internal object DesktopCallLog {
    /** Ab dieser Stufe des Handys gibt es Anfrage und Ereignis (DesktopProtocol.API_LEVEL, phonecompat.js). */
    const val API = 16

    const val REQUEST = "calls"
    const val EVENT = "calls"

    /** Ab dieser Stufe lässt sich die Anrufliste vom Computer aus löschen. */
    const val DELETE_API = 37
    const val DELETE = "callsDelete"

    const val DEFAULT_LIMIT = 100

    /** So viele hält CallDao.observeAll höchstens bereit. */
    const val MAX_LIMIT = 300
    const val EVENT_LIMIT = 100

    const val ANSWERED = "answered"
    const val MISSED = "missed"
    const val UNANSWERED = "unanswered"
    const val DECLINED = "declined"
    const val FAILED = "failed"

    /** Was `status` sein kann. */
    val STATUSES = listOf(ANSWERED, MISSED, UNANSWERED, DECLINED, FAILED)

    fun limit(requested: Int?): Int = (requested ?: DEFAULT_LIMIT).coerceIn(1, MAX_LIMIT)

    /** Bekommt dieser Computer ([remoteApi] aus seiner Info im Handshake) das Ereignis? */
    fun eventWanted(remoteApi: Int?): Boolean = (remoteApi ?: 0) >= API

    /**
     * Stand eines Anrufs ([CallStatus]) für den Computer: angenommen bzw. zustande gekommen, verpasst (eingehend), nicht
     * angenommen (ausgehend – „Keine Antwort“, auch selbst vor dem Annehmen aufgelegt), abgelehnt, fehlgeschlagen. Unbekanntes
     * gilt wie in ChatRepository.logCall als angenommen.
     */
    fun status(status: Int, outgoing: Boolean): String = when (status) {
        CallStatus.MISSED -> if (outgoing) UNANSWERED else MISSED
        CallStatus.DECLINED -> DECLINED
        CallStatus.FAILED -> FAILED
        else -> ANSWERED
    }

    /** Verpasst wie in der App (rot): eingehend und nicht angenommen. */
    fun missed(status: Int, outgoing: Boolean): Boolean = status == CallStatus.MISSED && !outgoing

    /** Wie die App einen Eintrag zeigt: Gruppenanruf? In einem anderen Netz? Name und Bild (Pfad). */
    class Shown(val group: Boolean, val network: Boolean, val title: String, val avatar: String?)

    /**
     * Wie ui.home.CallsTab: Anrufe in einem anderen Netz tragen den Netz-Chat als groupId (auch Einzelchats) – Gruppe nur, wenn
     * der Netz-Chat keiner zu zweit ist; MeshUp-Gruppenanrufe mit Name und Bild der Gruppe ([groupCallLabel], wenn sie keinen
     * Namen hat), sonst Kontakt bzw. Kontakt im Netz ([fallbackName] ohne Namen).
     */
    fun shown(row: CallRow, groupCallLabel: String, fallbackName: (String) -> String): Shown {
        val call = row.call
        val network = NetIds.isExternal(call.groupId)
        val group = call.groupId != null && (!network || (row.netKind != null && row.netKind != Networks.KIND_DM))
        val title = when {
            group -> row.groupTitle?.takeIf { it.isNotBlank() } ?: groupCallLabel
            network -> row.groupTitle?.takeIf { it.isNotBlank() } ?: row.name?.takeIf { it.isNotBlank() } ?: fallbackName(call.peerKey)
            else -> row.alias?.takeIf { it.isNotBlank() } ?: row.name?.takeIf { it.isNotBlank() } ?: fallbackName(call.peerKey)
        }
        val avatar = when {
            group -> row.groupAvatarPath
            network -> row.avatarPath ?: row.groupAvatarPath
            else -> row.avatarPath
        }
        return Shown(group, network, title, avatar)
    }

    /** Chat, den ein Eintrag öffnet: die Gruppe bzw. der Netz-Chat, sonst der Einzelchat (seine ID ist der Schlüssel). */
    fun chatOf(row: CallRow): String = row.call.groupId ?: row.call.peerKey

    /**
     * Ein Eintrag für den Computer. [chat]: zu öffnender Chat, sofern die Chatliste ihn zeigt (sonst null), [avatarId] das für
     * „avatar“ angemeldete Bild, [netLabel] der Name des Netzes (nur bei Anrufen dort), [canCall] bei Netz-Einzelchats: aus
     * MeshUp zurückrufbar (Stufe 25; null = kein Feld).
     */
    fun entry(row: CallRow, shown: Shown, chat: String?, avatarId: String?, netLabel: String?, canCall: Boolean? = null): JsonObject {
        val c = row.call
        return obj(
            "id" to c.id,
            "chat" to chat,
            "peerKey" to c.peerKey.takeIf { !shown.group && !shown.network },
            "title" to shown.title,
            "avatarId" to avatarId,
            "group" to shown.group,
            "network" to (if (shown.network) row.network else null),
            "netLabel" to (if (shown.network) netLabel else null),
            "canCall" to canCall,
            "outgoing" to c.outgoing,
            "status" to status(c.status, c.outgoing),
            "missed" to missed(c.status, c.outgoing),
            "video" to c.video,
            "time" to c.startedAt,
            "sec" to c.durationSec,
        )
    }
}
