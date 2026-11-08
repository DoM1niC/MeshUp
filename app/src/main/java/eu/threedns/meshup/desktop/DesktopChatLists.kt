package eu.threedns.meshup.desktop

import eu.threedns.meshup.data.db.ChatListEntity
import eu.threedns.meshup.data.db.ChatListMemberEntity
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * „Eigene Listen“ der Chatliste am Computer (Funktionsstufe 45, data.ChatLists; Computer: desktop/src/renderer/chatlists.js) –
 * ohne Android, damit es sich testen lässt; beantwortet wird in [DesktopApi], das Ereignis startet DesktopBridge.
 *
 *  - Chats in „chats“ tragen `lists` = IDs der Listen, in denen sie stehen (fehlt = in keiner).
 *  - [REQUEST] → `{lists: [{id, name, emoji, color, chats}]}` in der Reihenfolge der Chips ([json]); `emoji` null = keins,
 *    `color` einer der festen Namen (devices.ChatListSync.COLORS), `chats` nur Chats, die der Computer sieht (keine gesperrten).
 *    Ändert sich etwas, kommt `{t: "event", e: "chatLists", lists}` – gleich beim Verbinden und nur an Computer ab Stufe [API].
 *  - [SET] `{id?, name, emoji?, color?, chats?}` → `{id}`: ohne `id` neu anlegen, mit `id` ändern; `chats` = genau diese Chats
 *    (fehlt = unverändert). Was der Computer nicht sieht (gesperrte Chats, Chats, die es noch nicht gibt), bleibt darin.
 *  - [DELETE] `{id}` → `{}` löscht die Liste (auch auf den anderen eigenen Handys).
 *  - [ADD] `{id, chat, on}` → `{}` nimmt einen Chat auf bzw. heraus („Zu Liste hinzufügen“ im Menü zum Chat).
 *
 * Fehler: NAME_EMPTY (Name leer), LIST_NOT_FOUND (Liste gibt es nicht mehr), BAD_REQUEST. Ältere Handys kennen die Anfragen
 * nicht – der Computer zeigt Listen erst ab dieser Stufe (phonecompat.js, Funktion `chatLists`).
 */
internal object DesktopChatLists {
    /** Ab dieser Stufe des Handys (DesktopProtocol.API_LEVEL, phonecompat.js). */
    const val API = 45

    const val REQUEST = "chatLists"
    const val SET = "chatListSet"
    const val DELETE = "chatListDelete"
    const val ADD = "chatListAdd"
    const val EVENT = "chatLists"

    /** Ereignis nur an Computer, die es kennen. */
    fun eventWanted(remoteApi: Int?): Boolean = remoteApi != null && remoteApi >= API

    /** Listen für den Computer; [visible] = Chats, die er sieht (Chatliste ohne gesperrte). */
    fun json(lists: List<ChatListEntity>, members: List<ChatListMemberEntity>, visible: Set<String>): JsonArray {
        val byList = members.groupBy({ it.listId }, { it.conversationId })
        return JsonArray(
            lists.filter { !it.deleted }.map { l ->
                obj(
                    "id" to l.id,
                    "name" to l.name,
                    "emoji" to l.emoji,
                    "color" to l.color,
                    "chats" to JsonArray(byList[l.id].orEmpty().filter { it in visible }.sorted().map { JsonPrimitive(it) }),
                )
            },
        )
    }

    /** Was „chatListSet“ will; null = unbrauchbar (BAD_REQUEST). `chats` null = unverändert. */
    data class Wish(val id: String?, val name: String, val emoji: String?, val color: String?, val chats: List<String>?)

    fun wish(request: JsonObject): Wish? {
        val id = request.str("id")
        val name = request.str("name") ?: return null
        val chats = if (request["chats"] is JsonArray) request.array("chats").map { (it as? JsonPrimitive)?.contentOrNull ?: return null } else null
        return Wish(id, name, request.str("emoji"), request.str("color"), chats)
    }

    /** Liste und Chat für „chatListAdd“; null = unbrauchbar. */
    fun add(request: JsonObject): Triple<String, String, Boolean>? {
        val id = request.str("id") ?: return null
        val chat = request.str("chat") ?: return null
        return Triple(id, chat, request.bool("on") != false)
    }
}
