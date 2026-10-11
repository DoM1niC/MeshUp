package eu.threedns.meshup.desktop

import eu.threedns.meshup.data.MentionPerson
import eu.threedns.meshup.mesh.protocol.Mention
import eu.threedns.meshup.util.Mentions
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/**
 * Erwähnungen in Gruppen am Computer (Funktionsstufe 21, desktop/src/renderer/mentions.js) – ohne Android, damit es sich
 * testen lässt; beantwortet werden die Anfragen in [DesktopApi].
 *
 *  - An Nachrichten: `mentions` = `[{id, start, length, me, name, open}]` – nur Erwähnungen, deren ID das Handy kennt
 *    (Mitglied, ich, „*“ = alle), Bereiche in UTF-16-Einheiten des Rohtexts `text` samt „@“. [me] = ich bin gemeint (bzw.
 *    alle), [name] = der Name, unter dem ich die Person kenne (der Computer zeigt ihn statt des gesendeten, null = wie
 *    gesendet), [open] = Klick öffnet den Chat mit ihr ([CHAT]). Ältere Computer überlesen das Feld und zeigen den Text.
 *  - In der Chatliste: `mention` = ungelesene Erwähnung („@“ vor der Zahl, auch stumme Chats melden sich dann).
 *  - „send“, „edit“ und „schedule“ nehmen `mentions` = `[{id, start, length}]` (IDs wie aus „chatInfo“), ältere Handys
 *    überlesen es und senden nur den Text – daher die Stufe.
 *  - Ab Stufe 29 ([CAPTION_API]) ebenso jeder Teil in `items` von „sendMedia“: `mentions` in seiner `caption` ([caption]).
 *    Ältere Handys überlesen es und senden nur die Bildunterschrift; der Computer bietet dort keine Vorschläge an.
 *  - „chatInfo“ nennt je Mitglied einer Gruppe bzw. Netz-Gruppe `mentionName` (so steht es im Text: der Name in der Gruppe,
 *    bei Pseudonymen nie etwas von der echten Identität) und `detail` (Nummer im Netz bzw. der Name in der Gruppe, wenn ich
 *    die Person anders nenne) – für die Vorschläge nach „@“.
 *  - [CHAT] `{chat, member}` → `{chat}`: der Einzelchat mit dem erwähnten Mitglied `member` (ID wie an der Erwähnung) des
 *    Chats `chat` – nicht `id`, das trägt schon jede Anfrage (Kennung der Antwort) – ein MeshUp-Kontakt
 *    hier, ein Kontakt im Netz über die Bridge (höchstens 15 s). Fehler NOT_ALLOWED (kein Mitglied, ich, anonym),
 *    START_FAILED (die Bridge konnte keinen anlegen).
 */
internal object DesktopMentions {
    /** Ab dieser Stufe des Handys (DesktopProtocol.API_LEVEL, phonecompat.js). */
    const val API = 21

    const val CHAT = "mentionChat"

    /** Ab dieser Stufe nehmen die Teile von „sendMedia“ Erwähnungen in ihrer Bildunterschrift an ([caption]). */
    const val CAPTION_API = 29

    /**
     * Erwähnungen einer Nachricht für den Computer; null = keine (bzw. keine bekannte). In eigenen Nachrichten ([outgoing])
     * bin ich nie gemeint, auch nicht mit „@alle“.
     */
    fun json(text: String?, encoded: String?, people: Map<String, MentionPerson>, outgoing: Boolean = false, isMe: (String) -> Boolean): JsonArray? {
        if (text.isNullOrEmpty() || encoded.isNullOrEmpty()) return null
        val known = Mentions.clean(Mentions.decode(encoded), text).filter { it.id == Mention.ALL || isMe(it.id) || people.containsKey(it.id) }
        if (known.isEmpty()) return null
        return JsonArray(
            known.map { m ->
                val me = !outgoing && (m.id == Mention.ALL || isMe(m.id))
                val p = people[m.id]
                obj(
                    "id" to m.id,
                    "start" to m.start,
                    "length" to m.length,
                    "me" to me,
                    "name" to p?.known?.takeIf { !me && !p.me },
                    "open" to (p != null && p.openable && !me),
                )
            },
        )
    }

    /** `mentions` einer Anfrage („send“, „edit“, „schedule“) – Ungültiges fällt weg, geprüft wird gegen den Text beim Senden. */
    fun parse(request: JsonObject): List<Mention> = request.array("mentions").mapNotNull { e ->
        val o = e as? JsonObject ?: return@mapNotNull null
        val id = o.str("id")?.takeIf { it.isNotEmpty() && it.length <= Mentions.MAX_ID } ?: return@mapNotNull null
        val start = (o["start"] as? JsonPrimitive)?.intOrNull ?: return@mapNotNull null
        val length = (o["length"] as? JsonPrimitive)?.intOrNull ?: return@mapNotNull null
        Mention(id, start, length)
    }.take(Mentions.MAX)

    /**
     * Bildunterschrift eines Teils von „sendMedia“ samt seinen `mentions` (Stufe 29, wie bei „send“): Leerraum außen weg, die
     * Bereiche rücken mit; leer = keine (null, ohne Erwähnungen). Ob sie mitgehen (nur in Gruppen) und die Länge prüft das
     * Senden selbst (ChatRepository).
     */
    fun caption(item: JsonObject): Pair<String?, List<Mention>> = Mentions.caption(item.str("caption"), parse(item), Int.MAX_VALUE)

    /** Felder je Mitglied für „chatInfo“ ([MentionPerson] aus data.MentionPeople). */
    fun memberFields(p: MentionPerson?): Array<Pair<String, Any?>> =
        arrayOf("mentionName" to p?.label, "detail" to p?.detail)
}
