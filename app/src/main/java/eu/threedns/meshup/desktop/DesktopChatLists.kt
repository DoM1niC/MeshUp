package eu.threedns.meshup.desktop

import eu.threedns.meshup.data.db.ChatListEntity
import eu.threedns.meshup.data.db.ChatListMemberEntity
import eu.threedns.meshup.devices.ChatFilterOrder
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
 *  - [SET] `{list?, name, emoji?, color?, chats?}` → `{list}`: ohne `list` (ID der Liste) neu anlegen, mit `list` ändern;
 *    `chats` = genau diese Chats
 *    (fehlt = unverändert). Was der Computer nicht sieht (gesperrte Chats, Chats, die es noch nicht gibt), bleibt darin.
 *  - [DELETE] `{list}` → `{}` löscht die Liste (auch auf den anderen eigenen Handys).
 *  - [ADD] `{list, chat, on}` → `{}` nimmt einen Chat auf bzw. heraus („Zu Liste hinzufügen“ im Menü zum Chat).
 *  - [ORDER] `{lists: [ID…]}` → `{}` (seit Stufe [ORDER_API]): neue Reihenfolge der Chips („Nach links/rechts“); fehlende
 *    Listen bleiben dahinter, unbekannte fallen weg (data.ChatLists.reorder) – gilt auch auf den anderen eigenen Handys.
 *  - Seit Stufe [FILTERS_API] (alle Filter-Chips sortierbar wie bei WhatsApp, devices.ChatFilterOrder): Antwort und Ereignis
 *    tragen dazu `filters` {order: [Schlüssel…], hidden: [Schlüssel…]} ([filtersJson]) – `order` = eingebaute (`@unread`,
 *    `@favorites`, `@groups`) und IDs der Listen in der Reihenfolge der Chips nach „Alle“ (ausgeblendete eingeschlossen),
 *    `hidden` = ausgeblendete eingebaute. [FILTER_ORDER] `{order: [Schlüssel…]}` → `{}` ordnet alle gemeinsam
 *    (data.ChatLists.reorderFilters), [FILTER_HIDE] `{filter, hidden}` → `{}` blendet einen eingebauten aus bzw. ein. Ältere
 *    Computer überlesen `filters` und zeigen die eingebauten vorn.
 *
 * Die Liste heißt in Anfragen und Antworten `list`, nicht `id` – `id` ist die Kennung der Anfrage selbst (DesktopProtocol).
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
    const val ORDER = "chatListOrder"

    /** Ab dieser Stufe kennt das Handy [ORDER] (phonecompat.js, Funktion `chatListOrder`). */
    const val ORDER_API = 53

    const val FILTER_ORDER = "chatFilterOrder"
    const val FILTER_HIDE = "chatFilterHide"

    /** Ab dieser Stufe: `filters`, [FILTER_ORDER] und [FILTER_HIDE] (phonecompat.js, Funktion `chatFilters`). */
    const val FILTERS_API = 54
    const val EVENT = "chatLists"

    /** Feld mit der ID der Liste in Anfragen und Antworten. */
    const val FIELD = "list"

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

    /** `filters` für den Computer: alle sortierbaren Chips in ihrer Reihenfolge und die ausgeblendeten eingebauten. */
    fun filtersJson(order: List<String>, hidden: Set<String>): JsonObject = obj(
        "order" to JsonArray(order.map { JsonPrimitive(it) }),
        "hidden" to JsonArray(ChatFilterOrder.BUILTIN.filter { it in hidden }.map { JsonPrimitive(it) }),
    )

    /** Schlüssel für „chatFilterOrder“ in der gewünschten Reihenfolge; null = unbrauchbar. */
    fun filterOrder(request: JsonObject): List<String>? {
        val raw = request["order"] as? JsonArray ?: return null
        if (raw.size > eu.threedns.meshup.devices.ChatListSync.MAX_LISTS + ChatFilterOrder.BUILTIN.size) return null
        return raw.map { (it as? JsonPrimitive)?.contentOrNull?.takeIf { key -> ChatFilterOrder.validKey(key) } ?: return null }
    }

    /** Filter und „ausgeblendet“ für „chatFilterHide“; null = unbrauchbar (nur eingebaute lassen sich ausblenden). */
    fun filterHide(request: JsonObject): Pair<String, Boolean>? {
        val filter = request.str("filter")?.takeIf { ChatFilterOrder.isBuiltin(it) } ?: return null
        val hidden = request.bool("hidden") ?: return null
        return filter to hidden
    }

    /** Was „chatListSet“ will; null = unbrauchbar (BAD_REQUEST). `chats` null = unverändert. */
    data class Wish(val id: String?, val name: String, val emoji: String?, val color: String?, val chats: List<String>?)

    fun wish(request: JsonObject): Wish? {
        val id = request.str(FIELD)
        val name = request.str("name") ?: return null
        val chats = if (request["chats"] is JsonArray) request.array("chats").map { (it as? JsonPrimitive)?.contentOrNull ?: return null } else null
        return Wish(id, name, request.str("emoji"), request.str("color"), chats)
    }

    /** IDs der Listen für „chatListOrder“ in der gewünschten Reihenfolge; null = unbrauchbar. */
    fun order(request: JsonObject): List<String>? {
        val raw = request["lists"] as? JsonArray ?: return null
        if (raw.size > eu.threedns.meshup.devices.ChatListSync.MAX_LISTS) return null
        return raw.map { (it as? JsonPrimitive)?.contentOrNull?.takeIf { id -> eu.threedns.meshup.devices.ChatListSync.validId(id) } ?: return null }
    }

    /** Liste und Chat für „chatListAdd“; null = unbrauchbar. */
    fun add(request: JsonObject): Triple<String, String, Boolean>? {
        val id = request.str(FIELD) ?: return null
        val chat = request.str("chat") ?: return null
        return Triple(id, chat, request.bool("on") != false)
    }
}
