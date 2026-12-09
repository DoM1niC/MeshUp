package eu.threedns.meshup.networks

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/**
 * Ergebnis einer Netz-Umfrage laut Bridge (Bridge-Link 1.21, pollresults.v1, `net.cmd poll_results`) – für Netze, deren
 * Stimmen nicht einzeln kommen (Telegram, anonyme Umfragen). Nur im Speicher, nie in der Datenbank. [counts] = Stimmen je
 * Antwort in der Reihenfolge der Umfrage (Index wie Payload.Message.poll.options), [totalVoters] = alle, die abgestimmt
 * haben, [chosen] = eigene Wahl laut Netz, [closed] = im Netz beendet, [at] = wann geholt (Uhr dieses Geräts).
 */
data class NetPollResult(val closed: Boolean, val totalVoters: Int, val counts: List<Int>, val chosen: Set<Int>, val at: Long)

/** Was die Blase zeigt: Stimmen je Antwort, alle Wählenden ([total], „N Stimmen“), eigene Wahl und ob beendet. */
data class NetPollView(val counts: List<Int>, val total: Int, val mine: Set<Int>, val closed: Boolean) {
    /** Anteil der Antwort [index] an allen, die abgestimmt haben (Länge des Balkens). */
    fun fraction(index: Int): Float = if (total <= 0) 0f else (counts.getOrElse(index) { 0 }.toFloat() / total).coerceIn(0f, 1f)
}

/**
 * Regeln für Umfrageergebnisse über die Bridge – ohne Android, damit es sich testen lässt. Die App fragt nach (kein Push):
 * beim Anzeigen einer solchen Umfrage im offenen Chat höchstens alle [REFRESH_MS] je Umfrage, beim Öffnen von „Stimmen
 * ansehen“ und [AFTER_VOTE_MS] nach einer eigenen Stimme sofort. Das Gateway ergänzt je Antwort `index` (Stelle der Option);
 * kennt es die Umfrage nicht (-1 bei allen), ordnet die App nach der Reihenfolge, wenn die Zahl der Antworten passt.
 */
object NetPollResults {
    const val CMD = "poll_results"

    /** Beim Anzeigen höchstens so oft je Umfrage. */
    const val REFRESH_MS = 30_000L

    /** So lange nach einer eigenen Stimme noch einmal fragen (die Stimme muss erst im Netz ankommen). */
    const val AFTER_VOTE_MS = 2_000L

    /** Auch „sofort“ höchstens einmal in dieser Zeit je Umfrage – gegen Schleifen und doppelte Klicks. */
    const val FORCE_MIN_MS = 1_000L

    /** Ergebnisse höchstens so vieler Umfragen im Speicher (die zuletzt gefragten bleiben). */
    const val MAX_KEPT = 200

    /** Argumente für `net.cmd poll_results`: der Chat und die Ereignis-ID der Umfrage (= ID der Nachricht in der App). */
    fun args(chatId: String, eventId: String): JsonObject = buildJsonObject {
        put("chatId", chatId)
        put("eventId", eventId)
    }

    /**
     * Antwort des Gateways ({closed, totalVoters, answers [{id, index, voters, chosen}]}) → Ergebnis für eine Umfrage mit
     * [optionCount] Antworten. Antworten ohne passenden Index zählen nicht – außer keine hat einen und es sind genau so viele
     * wie Optionen (dann nach der Reihenfolge). [NetPollResult.totalVoters] ist nie kleiner als die meisten Stimmen einer
     * Antwort. null = unbrauchbar.
     */
    fun parse(data: JsonObject?, optionCount: Int, at: Long): NetPollResult? {
        if (data == null || optionCount <= 0) return null
        val answers = (data["answers"] as? JsonArray)?.mapNotNull { it as? JsonObject } ?: return null
        val indexOf = { a: JsonObject -> a.int("index")?.takeIf { it in 0 until optionCount } }
        val byOrder = answers.none { indexOf(it) != null } && answers.size == optionCount
        val counts = IntArray(optionCount)
        val chosen = sortedSetOf<Int>()
        answers.forEachIndexed { i, a ->
            val index = indexOf(a) ?: (if (byOrder) i else return@forEachIndexed)
            counts[index] = (counts[index] + (a.int("voters") ?: 0).coerceAtLeast(0)).coerceAtMost(Int.MAX_VALUE / 2)
            if (a.bool("chosen")) chosen += index
        }
        val total = (data.int("totalVoters") ?: 0).coerceAtLeast(0)
        return NetPollResult(data.bool("closed"), maxOf(total, counts.maxOrNull() ?: 0), counts.toList(), chosen, at)
    }

    /**
     * Jetzt nachfragen? Mit [force], wenn zuletzt vor mindestens [FORCE_MIN_MS] gefragt wurde, sonst nach [REFRESH_MS]; eine
     * zurückgestellte Uhr wartet nicht.
     */
    fun due(lastAsked: Long?, now: Long, force: Boolean): Boolean =
        lastAsked == null || now < lastAsked || now - lastAsked >= (if (force) FORCE_MIN_MS else REFRESH_MS)

    /**
     * Anzeige aus dem Ergebnis [result] und der eigenen Stimme aus MeshUp ([local], gespeichert um [localAt]; null = keine):
     * Die neuere gilt. Ist die eigene Stimme neuer als das Ergebnis (gerade abgestimmt, die Bridge wurde noch nicht wieder
     * gefragt), zählt sie gleich mit – die alte eigene Wahl laut Netz nicht mehr.
     */
    fun view(result: NetPollResult, local: Set<Int>?, localAt: Long): NetPollView {
        val size = result.counts.size
        val mine = (if (local != null && localAt > result.at) local else result.chosen).filterTo(sortedSetOf()) { it in 0 until size }
        if (mine == result.chosen) return NetPollView(result.counts, result.totalVoters, mine, result.closed)
        val counts = result.counts.mapIndexed { i, c -> (c + (if (i in mine) 1 else 0) - (if (i in result.chosen) 1 else 0)).coerceAtLeast(0) }
        val total = result.totalVoters + (if (mine.isNotEmpty()) 1 else 0) - (if (result.chosen.isNotEmpty()) 1 else 0)
        return NetPollView(counts, total.coerceAtLeast(counts.maxOrNull() ?: 0), mine, result.closed)
    }

    private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.let { p ->
        p.intOrNull ?: p.content.toDoubleOrNull()?.takeIf { it.isFinite() }?.toLong()?.coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong())?.toInt()
    }

    private fun JsonObject.bool(key: String): Boolean = (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull == true
}

/**
 * Ergebnisse je Umfrage (Nachrichten-ID) und wann zuletzt gefragt wurde – nur im Speicher, höchstens
 * [NetPollResults.MAX_KEPT] Umfragen (die am längsten nicht gefragten fallen weg). Threadsicher.
 */
class NetPollResultCache {
    private val _results = MutableStateFlow<Map<String, NetPollResult>>(emptyMap())
    val results: StateFlow<Map<String, NetPollResult>> = _results.asStateFlow()
    private val asked = LinkedHashMap<String, Long>(16, 0.75f, true)

    /**
     * Soll für [id] jetzt gefragt werden ([NetPollResults.due])? Dann gilt ab [now] als gefragt – gleichzeitige Anzeigen fragen
     * so nur einmal, und eine Bridge, die nicht antwortet, wird nicht häufiger gefragt.
     */
    @Synchronized
    fun claim(id: String, now: Long, force: Boolean): Boolean {
        if (!NetPollResults.due(asked[id], now, force)) return false
        asked[id] = now
        if (asked.size > NetPollResults.MAX_KEPT) {
            val drop = asked.keys.first()
            asked.remove(drop)
            _results.update { it - drop }
        }
        return true
    }

    /** Neues Ergebnis für [id]; ein älteres (später angekommenes) ersetzt ein neueres nicht. */
    fun put(id: String, result: NetPollResult) {
        _results.update { all -> if ((all[id]?.at ?: Long.MIN_VALUE) > result.at) all else all + (id to result) }
    }
}
