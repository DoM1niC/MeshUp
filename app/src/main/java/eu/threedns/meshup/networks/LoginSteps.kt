package eu.threedns.meshup.networks

import eu.threedns.meshup.mesh.protocol.Payload

/**
 * Welcher Schritt der Bridge zu einem Login-Vorgang ([Networks.LoginView]) gehört. Nach dem Starten ist der Vorgang noch
 * unbekannt, bis die Bridge antwortet ({process}) – der erste Schritt kann vor dieser Antwort kommen und gilt dann schon.
 * Ist das aber ein verspäteter Schritt eines abgebrochenen Vorgangs (etwa der erneuerte QR-Code nach „Erneut versuchen“),
 * stellt die Antwort den richtigen Vorgang wieder her: Schritte anderer Vorgänge bleiben so lange gemerkt.
 */
internal object LoginSteps {
    /** Schritte, mit denen ein Vorgang endet. */
    val FINAL = setOf("complete", "error", "cancelled")

    /** So viele Schritte anderer Vorgänge bleiben höchstens gemerkt (die neuesten). */
    const val MAX_EARLY = 4

    /** Schritt [s] der Bridge; [view] = der laufende Login (null = keiner). Ergebnis null = weiterhin keiner. */
    fun onStep(view: Networks.LoginView?, s: Payload.NetLoginStep): Networks.LoginView? = when {
        // Ein Login, den dieses Gerät nicht begonnen hat (anderes eigenes Gerät): nur anzeigen, wenn es noch keinen gibt.
        view == null -> if (s.type in FINAL) null else Networks.LoginView(s.network, s.flow, s, process = s.process)
        // Schritte eines anderen Vorgangs zählen nicht – gemerkt nur, falls die Antwort der Bridge gleich diesen Vorgang nennt.
        view.process != null && view.process != s.process ->
            if (s.type in FINAL) view else view.copy(early = (view.early - s.process + (s.process to s)).entries.toList().takeLast(MAX_EARLY).associate { it.key to it.value })
        // Vorgang noch unbekannt: Das Ende eines alten (etwa „abgebrochen“ nach „Erneut versuchen“) überlesen.
        view.process == null && s.type in FINAL -> view
        else -> view.copy(step = s, error = null, process = s.process)
    }

    /**
     * Die Bridge hat das Starten beantwortet: Ab jetzt zählt nur noch [process] – auch wenn inzwischen ein Schritt eines
     * anderen (abgebrochenen) Vorgangs angezeigt wird. Dessen Schritt verschwindet; kam der eigene schon, steht er wieder da.
     */
    fun onStarted(view: Networks.LoginView, process: String): Networks.LoginView = when {
        view.process == process -> view
        view.process == null && view.step == null -> view.copy(process = process)
        else -> view.copy(process = process, step = view.early[process], error = null, early = view.early - process)
    }
}
