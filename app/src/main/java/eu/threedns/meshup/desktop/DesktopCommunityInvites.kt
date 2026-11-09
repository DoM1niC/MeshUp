package eu.threedns.meshup.desktop

import eu.threedns.meshup.data.db.CommunityInviteEntity
import eu.threedns.meshup.data.db.CommunityInviteState
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/**
 * Einladungen zu Communitys am Computer (Funktionsstufe 51, desktop/src/renderer/communities.js) – wie oben im Reiter
 * „Communitys“ der App (data.CommunityInvites, docs/communities-meshup.md „Einladungen“): MeshUp-Einladungen und Einladungen in
 * Matrix-Spaces über die Bridge (Bridge-Link 1.27). Ohne Android, damit es sich testen lässt; beantwortet in [DesktopApi].
 *
 *  - Ereignis `{t: "event", e: "communityInvites", invites: [...]}` gleich beim Verbinden und bei jeder Änderung (nur an Computer
 *    ab [API]); je Einladung [json]: `{id, community, name, description, avatarId, members, from, fromName, network,
 *    networkLabel, state}` – `state` "open" bzw. "accepted" (Beitritt angefragt), `network` null = MeshUp (dann auch
 *    `networkLabel`; sonst der Name des Netzes laut Bridge), `members` 0 = unbekannt.
 *  - „community“ [INVITES] `{}` → `{invites}` (dasselbe wie das Ereignis, falls die Oberfläche es verpasst hat), [ANSWER]
 *    `{invite, accept}` → `{}` (Fehler NET_SETTING mit der Meldung, wenn es nicht ging) und [REVOKE]
 *    `{chat, member}` → `{}`: eigene Einladung zurückziehen bzw. „Abgelehnt“ ausblenden (nur MeshUp-Communitys).
 *  - „community“ `members` einer MeshUp-Community nennt die eigenen Einladungen als `invited: true` (mit `declined`), `addMembers`
 *    schickt dort Einladungen und antwortet `{added, invited, failed}` (`invited` = gesendete Einladungen; ältere Computer lesen
 *    nur `added`, das dieselbe Zahl trägt).
 */
internal object DesktopCommunityInvites {
    /** Ab dieser Stufe (DesktopProtocol.API_LEVEL, phonecompat.js „communityInvites“). */
    const val API = 51

    const val EVENT = "communityInvites"

    const val INVITES = "invites"
    const val ANSWER = "inviteAnswer"
    const val REVOKE = "inviteRevoke"

    private val ACTIONS = setOf(INVITES, ANSWER, REVOKE)

    fun eventWanted(remoteApi: Int?): Boolean = remoteApi != null && remoteApi >= API

    /** Eine der Anfragen dieser Stufe? null = nein. */
    fun action(request: JsonObject): String? = (request["action"] as? JsonPrimitive)?.contentOrNull?.takeIf { it in ACTIONS }

    /** `accept` einer Anfrage [ANSWER]: true/false, sonst null (BAD_REQUEST). */
    fun accept(request: JsonObject): Boolean? = (request["accept"] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull

    fun stateName(state: Int): String = if (state == CommunityInviteState.ACCEPTED) "accepted" else "open"

    /** Die Einladungen für das Ereignis: [nameOf] = Name des Einladenden, [avatarId] = Kennung des Bildes für den Computer. */
    fun json(
        rows: List<CommunityInviteEntity>,
        nameOf: (CommunityInviteEntity) -> String,
        avatarId: (String?) -> String?,
        networkLabel: (String) -> String? = { null },
    ): JsonArray = JsonArray(
        rows.map { r ->
            obj(
                "id" to r.id,
                "community" to r.communityId,
                "name" to r.name,
                "description" to r.description,
                "avatarId" to avatarId(r.avatarPath),
                "members" to r.members,
                "from" to r.peerKey.ifBlank { null },
                "fromName" to nameOf(r),
                "network" to r.network,
                "networkLabel" to r.network?.let(networkLabel),
                "state" to stateName(r.state),
            )
        },
    )
}
