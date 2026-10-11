package eu.threedns.meshup.desktop

import eu.threedns.meshup.data.ContactRequests
import eu.threedns.meshup.data.db.ContactEntity
import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.data.db.GroupMemberEntity

/**
 * Kontaktanfrage aus einer Gruppe heraus am Computer (Funktionsstufe 32, desktop/src/renderer/mentionsuggest.js) – wie das
 * Blatt in der App (ui/chat/ContactRequestSheet.kt), die Regeln in data.ContactRequests; beantwortet wird die Anfrage in
 * [DesktopApi].
 *
 *  - „chatInfo“ einer MeshUp-Gruppe nennt je Mitglied `request` ([offer]): true = kein gespeicherter Kontakt, dem man eine
 *    Anfrage schicken kann (nicht ich, nicht anonym, nicht blockiert, ich hier nicht als Pseudonym). Ebenso „memberInfo“ bei
 *    MeshUp-Mitgliedern. Ältere Computer überlesen das Feld.
 *  - [REQUEST] `{chat, member}` → `{sent}`: speichert das Mitglied `member` (ID wie in „chatInfo“) der Gruppe `chat` als
 *    Kontakt und stellt sich vor – mit der Gruppe als Herkunft (Payload.Profile.viaGroup), wie „Kontaktanfrage senden“ in
 *    der App. `sent` = false: Es war inzwischen schon gespeichert (nichts gesendet). Fehler CHAT_NOT_FOUND, NOT_ALLOWED (nicht
 *    in der Gruppe, ich, anonym, blockiert, Netz, ich als Pseudonym).
 *  - Ältere Handys kennen die Anfrage nicht: Der Computer öffnet dann wie bisher die Info zum Mitglied (phonecompat.js,
 *    Funktion `contactRequest`).
 */
internal object DesktopContactRequest {
    /** Ab dieser Stufe des Handys (DesktopProtocol.API_LEVEL, phonecompat.js). */
    const val API = 32

    const val REQUEST = "contactRequest"

    /** Feld `request` je Mitglied ([ContactRequests.offer]). */
    fun offer(conv: ConversationEntity, member: GroupMemberEntity, contact: ContactEntity?, mine: Boolean): Boolean =
        ContactRequests.offer(conv, member, contact, mine)

    /** Was [REQUEST] tut: senden, „schon gespeichert“ (nichts zu tun) bzw. nicht erlaubt. */
    enum class Outcome { SEND, SAVED, NOT_ALLOWED }

    /**
     * Antwort auf [REQUEST] für [member] der Gruppe [conv]: Ist der Kontakt inzwischen gespeichert (anderes Gerät, zweiter
     * Klick), gibt es nichts zu senden – sofern die Anfrage sonst erlaubt wäre.
     */
    fun outcome(conv: ConversationEntity?, member: GroupMemberEntity?, contact: ContactEntity?, mine: Boolean): Outcome = when {
        ContactRequests.offer(conv, member, contact, mine) -> Outcome.SEND
        contact?.saved == true && ContactRequests.offer(conv, member, contact.copy(saved = false), mine) -> Outcome.SAVED
        else -> Outcome.NOT_ALLOWED
    }
}
