package eu.threedns.meshup.desktop

import eu.threedns.meshup.networks.NetMembers
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Mitglieder einer Netz-Gruppe am Computer verwalten (Funktionsstufe 22, desktop/src/renderer/panels.js) – wie in der
 * Netz-Info der App (networks.NetMembers, Bridge-Link 1.14). Ohne Android, damit es sich testen lässt; beantwortet werden
 * die Anfragen in [DesktopApi].
 *
 *  - „chatInfo“ einer Netz-Gruppe nennt `memberActions` (was ich hier darf, in der Reihenfolge kick, ban, unban, invite –
 *    nach dem Feature der Bridge, den member_actions des Chats und meiner Rolle; leer = nichts; „revoke“ = Einladungen
 *    zurückziehen), `reason` (ein Grund lässt sich mitgeben, nur in Netzen mit Bann), `banned` = `[{key, name, detail}]`
 *    (Gebannte, etwa in Matrix) und `invited` = `[{key, name}]` (Eingeladene, noch nicht beigetreten – zurückziehen mit
 *    „kick“). Ohne neue
 *    Stufe dazu `memberCount` (Zahl aller Mitglieder; große Gruppen kommen mit gekürzter Liste – ältere Computer zählen die
 *    Liste).
 *  - [MEMBER] `{chat, member, action, reason?}` → `{}` bzw. `{pending: true}`: entfernen, bannen, entbannen, einladen
 *    (`member` = Schlüssel aus `members` bzw. `banned` bzw. aus [CANDIDATES]); zum Einladen per Nummer bzw. Kennung statt
 *    `member` `identifier`. Die Antwort kommt, wenn der neue Stand da ist – dauert es länger als [WAIT_MS], mit
 *    `pending` (es läuft auf dem Handy weiter, der Computer fragt „chatInfo“ später neu). Fehler BAD_REQUEST (unbekannte
 *    Aktion, kein Mitglied), CHAT_NOT_FOUND, NOT_ALLOWED (darf ich hier nicht), MEMBER_FAILED (mit der Meldung der
 *    Bridge, etwa „Nur Admins …“).
 *  - [CANDIDATES] `{chat}` → `{contacts: [{key, name, about, avatarId}], phone, byId, idHint}`: wen ich hinzufügen kann
 *    (Kontakte des Netzes ohne die Mitglieder und Gebannten) und ob per Telefonnummer bzw. Kennung.
 *
 * Ältere Handys kennen die Anfragen nicht – der Computer bietet die Verwaltung erst ab dieser Stufe an (phonecompat.js,
 * Funktion `netMembers`).
 */
internal object DesktopNetMembers {
    /** Ab dieser Stufe des Handys (DesktopProtocol.API_LEVEL, phonecompat.js). */
    const val API = 22

    const val MEMBER = "netMember"
    const val CANDIDATES = "netMemberCandidates"

    /** So lange wartet die Antwort auf [MEMBER] höchstens (der Computer gibt nach 20 s auf). */
    const val WAIT_MS = 15_000L

    /** Längste Kennung bzw. Nummer beim Einladen. */
    const val MAX_IDENTIFIER = 255

    /** Aktion einer Anfrage, wenn sie gültig und hier erlaubt ist; null = ungültig (BAD_REQUEST). */
    fun action(request: JsonObject): String? = request.str("action")?.takeIf { NetMembers.isAction(it) }

    /** Darf ich [action] laut [options]? An einem eingeladenen Mitglied ([invited]) heißt „kick“: Einladung zurückziehen. */
    fun allowed(options: NetMembers.Options, action: String, invited: Boolean = false): Boolean =
        if (invited && action == NetMembers.KICK) options.revoke else action in options.list()

    /** Kennung bzw. Nummer zum Einladen (ohne Leerraum außen, nicht leer, nicht zu lang); null = keine. */
    fun identifier(request: JsonObject): String? =
        request.str("identifier")?.trim()?.takeIf { it.isNotEmpty() && it.length <= MAX_IDENTIFIER }

    /** Felder für „chatInfo“ einer Netz-Gruppe. */
    fun infoFields(options: NetMembers.Options, memberCount: Int, banned: List<JsonObject>, invited: List<JsonObject> = emptyList()): Array<Pair<String, Any?>> = arrayOf(
        "memberActions" to JsonArray(options.list().map { JsonPrimitive(it) }),
        "reason" to options.reason,
        "memberCount" to memberCount,
        "banned" to JsonArray(banned),
        "invited" to JsonArray(invited),
    )
}
