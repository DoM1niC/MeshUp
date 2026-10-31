package eu.threedns.meshup.desktop

import eu.threedns.meshup.networks.NetPollResult
import eu.threedns.meshup.networks.NetPollView
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/**
 * Umfrageergebnisse über die Bridge am Computer (Funktionsstufe 43, Bridge-Link 1.21 pollresults.v1 – Telegram, wo Stimmen
 * nicht einzeln kommen; networks.NetPollResults; Computer: desktop/src/renderer/actions.js pollEl) – ohne Android, damit es
 * sich testen lässt; beantwortet wird in [DesktopApi].
 *
 *  - Umfrage-JSON an Nachrichten in solchen Chats ([bubble]): `netResults: true` (Zahlen kommen über die Bridge, Wählende
 *    ohne Namen – „anonym“), mit Ergebnis dazu `results` = `{closed, totalVoters, answers: [{index, voters, chosen}]}`
 *    ([results]; `index` = Stelle der Antwort in `options`; ohne Zeitpunkt – ein neuer Abruf mit gleichen Zahlen ändert die
 *    Nachricht nicht, so laden offene Abstimmungsdetails nicht im Kreis neu). Die bekannten Felder kommen
 *    gleich aus dem Ergebnis: `voters` = alle, die abgestimmt haben, je Antwort `count` und `mine`, `recent` leer – so zeigen
 *    auch ältere Computer die richtigen Zahlen.
 *  - „votes“ („Abstimmungsdetails“, [details]): je Antwort `count` (neu) und `voters` leer, dazu `netResults` und `results`.
 *    Das Handy fragt dafür vorher sofort bei der Bridge nach (höchstens [DETAILS_WAIT_MS]).
 *  - [REQUEST] `{message, force?}` → `{results}` (bzw. `results: null`): beim Anzeigen einer solchen Umfrage nachfragen – das
 *    Handy fragt höchstens alle 30 s je Umfrage, mit `force: true` sofort. Neue Zahlen kommen auch mit dem Ereignis
 *    „messages“ (die Umfrage ändert sich). Ältere Handys kennen die Anfrage nicht (phonecompat.js, Funktion `netPollResults`).
 *
 * Für die Einmal-Ansicht aus Signal und Telegram (viewonce.v1) braucht der Computer nichts Neues: Solche Nachrichten tragen wie
 * bei MeshUp-Kontakten `viewOnce` {kind, opened, ms} und öffnen sich nur am Handy.
 */
internal object DesktopNetPolls {
    /** Ab dieser Stufe des Handys (DesktopProtocol.API_LEVEL, phonecompat.js Funktion `netPollResults`). */
    const val API = 43

    const val REQUEST = "pollResults"

    /** So lange wartet „votes“ höchstens auf ein frisches Ergebnis der Bridge. */
    const val DETAILS_WAIT_MS = 4_000L

    /** `results` für den Computer. */
    fun results(r: NetPollResult): JsonObject = obj(
        "closed" to r.closed,
        "totalVoters" to r.totalVoters,
        "answers" to JsonArray(r.counts.mapIndexed { i, c -> obj("index" to i, "voters" to c, "chosen" to (i in r.chosen)) }),
    )

    /** Umfrage-JSON der Blase ([poll] wie DesktopApi.pollJson) für eine Umfrage in einem Chat mit Ergebnissen über die Bridge. */
    fun bubble(poll: JsonObject, result: NetPollResult?, view: NetPollView?): JsonObject {
        if (result == null || view == null) return JsonObject(poll + obj("netResults" to true))
        val options = poll.array("options").mapIndexed { i, o ->
            val option = o as? JsonObject ?: return@mapIndexed o
            JsonObject(option + obj("count" to view.counts.getOrElse(i) { 0 }, "mine" to (i in view.mine), "recent" to JsonArray(emptyList())))
        }
        return JsonObject(poll + obj("voters" to view.total, "options" to JsonArray(options), "netResults" to true, "results" to results(result)))
    }

    /** Antwort auf „votes“ ([json] wie DesktopApi.pollVoters) für eine solche Umfrage: Zahlen aus [view], keine Wählenden. */
    fun details(json: JsonObject, result: NetPollResult?, view: NetPollView?): JsonObject {
        val options = json.array("options").mapIndexed { i, o ->
            val option = o as? JsonObject ?: return@mapIndexed o
            JsonObject(option + obj("count" to (view?.counts?.getOrElse(i) { 0 } ?: 0), "voters" to JsonArray(emptyList())))
        }
        return JsonObject(json + obj("options" to JsonArray(options), "netResults" to true, "results" to result?.let { results(it) }))
    }
}
