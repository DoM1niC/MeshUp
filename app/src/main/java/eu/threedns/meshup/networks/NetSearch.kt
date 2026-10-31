package eu.threedns.meshup.networks

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * Nutzer im Netz suchen (Bridge-Link 1.21, Feature search.v1) für „Neuer Chat“: In Netzen, deren Suche mehr findet als die
 * Kontaktliste (NetNetwork.caps „search“ – Telegram, LinkedIn, Discord), stehen nach mindestens [MIN_QUERY] Zeichen (entprellt
 * [DEBOUNCE_MS]) unter den eigenen Kontakten die Treffer der Bridge als Abschnitt „Weitere Treffer in …“; Antippen beginnt den
 * Chat über create_dm mit der Ghost-ID. Ohne Android, damit es sich testen lässt.
 *
 * Befehl `net.cmd search_users` mit `args {network, query}` ([args]) → `{results[]}` ([parse]), höchstens [MAX_RESULTS],
 * Einträge wie bei „contacts“: ghostId, remoteId, name, identifiers, avatar, isBot und chatId (nur wenn es den Einzelchat schon
 * gibt). Zu kurze Suche: bad_request (die App fragt dann gar nicht erst, [clean]).
 */
object NetSearch {
    const val FEATURE = "search.v1"
    const val CMD = "search_users"

    /** Ab so vielen Zeichen (ohne Leerraum außen) fragt die App die Bridge. */
    const val MIN_QUERY = 2

    /** So lange nach dem letzten Tastendruck (ms). */
    const val DEBOUNCE_MS = 400L

    /** Höchstens so viele Treffer nimmt die App (so viele schickt die Bridge höchstens). */
    const val MAX_RESULTS = 50

    /** Längste Suche, die an die Bridge geht. */
    const val MAX_QUERY = 100

    /** Höchstens so viele Kennungen je Treffer. */
    private const val MAX_IDENTIFIERS = 16

    /** Längster Name (wie ChatRepository.MAX_NAME). */
    private const val MAX_NAME = 100

    /**
     * Ein Treffer der Bridge. [chatId] = Chat-ID der Bridge des schon bestehenden Einzelchats (sonst null) – die App öffnet ihn
     * dann gleich; [avatar] = Medien-URI des Bildes.
     */
    data class Hit(
        val ghostId: String,
        val remoteId: String?,
        val name: String,
        val identifiers: List<String>,
        val avatar: String?,
        val isBot: Boolean,
        val chatId: String?,
    )

    /** Kann man im Netz suchen? Die Bridge nennt [FEATURE] ([features] aus ihrem NetHello) und das Netz „search“. */
    fun available(features: List<String>, networkCaps: String?): Boolean = FEATURE in features && NetCaps.search(networkCaps)

    /** Suche, wie sie an die Bridge geht: ohne Leerraum außen, höchstens [MAX_QUERY] Zeichen; null = zu kurz (nicht fragen). */
    fun clean(query: String?): String? = query?.trim()?.take(MAX_QUERY)?.trim()?.takeIf { it.length >= MIN_QUERY }

    fun args(network: String, query: String): JsonObject = buildJsonObject {
        put("network", network)
        put("query", query)
    }

    /**
     * Treffer aus der Antwort der Bridge: nur gültige Ghost-IDs im Netz [network], jede einmal, höchstens [MAX_RESULTS];
     * ohne Namen gilt die erste Kennung (ohne „tel:“), ganz ohne beides fällt der Treffer weg.
     */
    fun parse(data: JsonObject?, network: String): List<Hit> {
        val list = data?.get("results") as? JsonArray ?: return emptyList()
        val seen = HashSet<String>()
        val out = ArrayList<Hit>()
        for (e in list) {
            if (out.size >= MAX_RESULTS) break
            val o = e as? JsonObject ?: continue
            val ghostId = o.str("ghostId")?.takeIf { it.isNotBlank() && NetIds.isGhostId(it) } ?: continue
            if (network.isNotBlank() && !NetIds.inNetwork(ghostId, network)) continue
            if (!seen.add(ghostId)) continue
            val ids = (o["identifiers"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf { s -> s.isNotBlank() } }.take(MAX_IDENTIFIERS)
            val name = o.str("name")?.trim()?.takeIf { it.isNotEmpty() }?.take(MAX_NAME) ?: ids.firstOrNull()?.removePrefix("tel:") ?: continue
            out += Hit(
                ghostId = ghostId,
                remoteId = o.str("remoteId")?.takeIf { it.isNotBlank() },
                name = name,
                identifiers = ids,
                avatar = o.str("avatar")?.takeIf { it.isNotBlank() },
                isBot = (o["isBot"] as? JsonPrimitive)?.booleanOrNull == true,
                chatId = o.str("chatId")?.takeIf { it.isNotBlank() },
            )
        }
        return out
    }

    /**
     * Ohne Dubletten: Treffer, deren Ghost-ID schon in der Liste darüber steht ([known] – Kontakte des Netzes bzw. Einzelchats),
     * fallen weg.
     */
    fun withoutKnown(hits: List<Hit>, known: Set<String>): List<Hit> = hits.filter { it.ghostId !in known }

    /**
     * Was unter dem Namen steht: Telefonnummer, Matrix-ID („@name:server“) bzw. die erste andere Kennung ohne ihr Schema
     * („telegram:eva“ → „eva“); null = keine.
     */
    fun line(hit: Hit): String? = hit.identifiers.firstNotNullOfOrNull { id ->
        when {
            id.startsWith("tel:") -> id.removePrefix("tel:")
            id.startsWith("matrix:u/") -> "@" + id.removePrefix("matrix:u/")
            id.startsWith("mailto:") -> id.removePrefix("mailto:")
            else -> id.substringAfter(':', id).takeIf { it.isNotBlank() }
        }
    }

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
}
