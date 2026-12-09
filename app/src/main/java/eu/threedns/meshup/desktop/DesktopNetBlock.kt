package eu.threedns.meshup.desktop

import eu.threedns.meshup.networks.NetBlock
import eu.threedns.meshup.networks.NetCaps
import eu.threedns.meshup.networks.NetSearch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Funktionsstufe 42 (Bridge-Link 1.21, desktop/src/renderer/netblock.js): Kontakte im Netz blockieren und Nutzer im Netz suchen
 * am Computer – wie in der App (networks.NetBlock, networks.NetSearch). Ohne Android, damit es sich testen lässt; beantwortet
 * werden die Anfragen in [DesktopApi].
 *
 *  - Netz-Einzelchats tragen in „chats“ und „chatInfo“ `netBlocked` (Kontakt im Netz blockiert), `netCaps` dazu [capsFields]:
 *    `block` (Blockieren anbieten: Bridge mit block.v1, Netz mit caps.block, Einzelchat), `blockSpam` („Auch melden“) und
 *    `noUnblock` (der Chat meldet no_unblock – Freigeben nicht anbieten). An anderen Chats ist `netBlocked` null.
 *  - [BLOCK] `{chat, block, reportSpam?}` → `{blocked}` bzw. `{pending: true}`, wenn die Bridge länger als [WAIT_MS] braucht
 *    (es läuft auf dem Handy weiter; der neue Stand kommt mit „chats“). Fehler BAD_REQUEST (block fehlt bzw. kein
 *    Wahrheitswert), CHAT_NOT_FOUND, NOT_ALLOWED (kein Netz-Einzelchat bzw. hier nicht möglich: ohne `block`, Freigeben mit
 *    `noUnblock`, Melden ohne `blockSpam`), NET_SETTING (im Netz nicht übernommen – mit der Meldung der Bridge).
 *  - [SEARCH] `{query, network?}` → `{query, networks: [{network, label, targets, loading?, error?}]}`: je Netz, in dem sich
 *    suchen lässt (verbundener Login, Bridge mit search.v1, Netz mit caps.search; mit `network` = ID bzw. Name nur dieses), die
 *    Treffer der Bridge im Format der Ziele von „forwardTargets“ ([target]: `id`, `title`, `subtitle`, `avatarId`, `group`,
 *    `broadcast`, `netLabel`, `favorite`, `newChat`, dazu `bot`). Ziele mit Chat tragen dessen ID (`newChat` false), sonst die
 *    x:-ID des Kontakts – „startTarget“ nimmt beide an (der Kontakt bekommt seinen Chat über die Bridge, create_dm). Unter
 *    [NetSearch.MIN_QUERY] Zeichen fragt das Handy die Bridge nicht (`targets` leer) – so erfährt der Computer, wo sich suchen
 *    lässt. Braucht die Bridge länger als [SEARCH_WAIT_MS], steht `loading: true` da: kurz darauf noch einmal fragen, das
 *    Ergebnis liegt dann bereit ([DesktopNetSearch]). `error` = Text für die Anzeige (etwa „Telegram-Bridge antwortet nicht“).
 *
 * Ältere Handys kennen die Anfragen nicht – der Computer bietet beides erst ab dieser Stufe an (phonecompat.js, Funktionen
 * `netBlock` und `netSearch`).
 */
internal object DesktopNetBlock {
    /** Ab dieser Stufe des Handys (DesktopProtocol.API_LEVEL, phonecompat.js). */
    const val API = 42

    const val BLOCK = "netBlock"
    const val SEARCH = "netSearch"

    /** So lange wartet die Antwort auf [BLOCK] höchstens (der Computer gibt nach 20 s auf, die Bridge hat bis 60 s). */
    const val WAIT_MS = 15_000L

    /** So lange wartet die Antwort auf [SEARCH] je Netz auf die Bridge, sonst `loading`. */
    const val SEARCH_WAIT_MS = 8_000L

    /** Felder für `netCaps` eines Netz-Chats (Stufe 42). */
    fun capsFields(options: NetBlock.Options, chat: NetCaps): Map<String, Boolean> = linkedMapOf(
        "block" to options.block,
        "blockSpam" to options.spam,
        "noUnblock" to chat.noUnblock,
    )

    /** Was eine Anfrage [BLOCK] will: blockieren bzw. freigeben und ob melden; null = ungültig (BAD_REQUEST). */
    data class Request(val block: Boolean, val reportSpam: Boolean)

    fun request(json: JsonObject): Request? {
        val block = json.bool("block") ?: return null
        return Request(block, block && json.bool("reportSpam") == true)
    }

    /** Darf der Computer das laut [options] (wie in der App angeboten)? */
    fun allowed(options: NetBlock.Options, r: Request): Boolean =
        if (r.block) options.block && (!r.reportSpam || options.spam) else options.unblock

    /**
     * Ein Treffer als Ziel wie in „forwardTargets“: [id] = Chat-ID ([hasChat]) bzw. x:-ID, [label] = Name des Netzes für die
     * Plakette, [avatarId] = Kennung des Bildes (falls schon da).
     */
    fun target(id: String, hit: NetSearch.Hit, label: String, avatarId: String?, hasChat: Boolean): JsonObject = obj(
        "id" to id,
        "title" to hit.name,
        "subtitle" to NetSearch.line(hit),
        "avatarId" to avatarId,
        "group" to false,
        "broadcast" to false,
        "netLabel" to label,
        "favorite" to false,
        "newChat" to !hasChat,
        "bot" to hit.isBot,
    )

    /** Passt der Wunsch `network` der Anfrage zum Netz [id] mit dem Namen [label]? Ohne Wunsch: jedes. */
    fun wanted(request: JsonObject, id: String, label: String): Boolean {
        val want = request.str("network")?.trim()?.takeIf { it.isNotEmpty() } ?: return true
        return want == id || want.equals(label, ignoreCase = true)
    }
}

/**
 * Suchen im Netz für den Computer ([DesktopNetBlock.SEARCH]): Jede Suche (Bridge, Netz, Text) läuft einmal im Hintergrund und
 * bleibt [KEEP_MS] gemerkt – fragt der Computer nach `loading` noch einmal, bekommt er das Ergebnis. Dazu die Treffer, die das
 * Handy dem Computer genannt hat: „startTarget“ nimmt nur sie (und die Ziele aus „forwardTargets“) an. Ohne Android.
 */
internal class DesktopNetSearch(private val scope: CoroutineScope, private val now: () -> Long = System::currentTimeMillis) {
    /** Ein Treffer, den der Computer starten darf: über welche Bridge, in welchem Netz. */
    data class Offered(val bridgeKey: String, val network: String, val hit: NetSearch.Hit, val at: Long)

    private class Job(val at: Long) {
        lateinit var result: Deferred<Result<List<NetSearch.Hit>>>

        /** Wann die Suche scheiterte (0 = nicht bzw. noch nicht). */
        @Volatile
        var failedAt = 0L
    }

    private val jobs = LinkedHashMap<String, Job>()
    private val offered = LinkedHashMap<String, Offered>()

    /**
     * Ergebnis der Suche [query] im Netz [network] der Bridge [bridgeKey] – höchstens [waitMs] gewartet; null = läuft noch
     * (später erneut fragen). [run] fragt die Bridge (Networks.searchUsers); ein Fehlschlag gilt nur kurz ([FAIL_MS]).
     */
    suspend fun search(bridgeKey: String, network: String, query: String, waitMs: Long, run: suspend () -> Result<List<NetSearch.Hit>>): Result<List<NetSearch.Hit>>? {
        val key = "$bridgeKey\u0000$network\u0000$query"
        val job = synchronized(this) {
            val t = now()
            jobs.entries.removeAll { (_, j) -> t - j.at > KEEP_MS || j.failedAt > 0 && t - j.failedAt > FAIL_MS }
            jobs[key] ?: Job(t).also { j ->
                j.result = scope.async {
                    val r = try {
                        run()
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Result.failure(e)
                    }
                    if (r.isFailure) j.failedAt = now()
                    r
                }
                jobs[key] = j
                while (jobs.size > MAX_JOBS) jobs.remove(jobs.keys.first())
            }
        }
        return withTimeoutOrNull(waitMs) { job.result.await() }
    }

    /** Treffer [id] (Chat-ID bzw. x:-ID) dem Computer genannt – „startTarget“ darf ihn starten. */
    @Synchronized
    fun offer(id: String, bridgeKey: String, network: String, hit: NetSearch.Hit) {
        offered.remove(id)
        offered[id] = Offered(bridgeKey, network, hit, now())
        while (offered.size > MAX_OFFERED) offered.remove(offered.keys.first())
    }

    /** Ein genannter Treffer, solange er gilt ([OFFER_MS]); null = unbekannt bzw. zu alt. */
    @Synchronized
    fun offered(id: String): Offered? = offered[id]?.takeIf { now() - it.at <= OFFER_MS }

    companion object {
        /** Ergebnisse so lange merken (ms). */
        const val KEEP_MS = 60_000L

        /** Ein Fehlschlag gilt so lange (danach fragt die nächste Anfrage die Bridge neu). */
        const val FAIL_MS = 5_000L
        const val MAX_JOBS = 32

        /** Genannte Treffer bleiben so lange startbar (ms) – höchstens so viele. */
        const val OFFER_MS = 30 * 60_000L
        const val MAX_OFFERED = 500
    }
}

/** Antwort-Eintrag je Netz für [DesktopNetBlock.SEARCH]. */
internal fun netSearchEntry(network: String, label: String, targets: List<JsonObject>, loading: Boolean, error: String?): JsonObject {
    val base = obj("network" to network, "label" to label, "targets" to kotlinx.serialization.json.JsonArray(targets))
    val extra = buildMap<String, kotlinx.serialization.json.JsonElement> {
        if (loading) put("loading", JsonPrimitive(true))
        if (error != null) put("error", JsonPrimitive(error))
    }
    return JsonObject(base + extra)
}
