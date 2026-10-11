package eu.threedns.meshup.desktop

import eu.threedns.meshup.call.CallMediaDevice
import eu.threedns.meshup.call.CallState
import eu.threedns.meshup.call.CallUpgrade
import eu.threedns.meshup.call.VideoRequest
import eu.threedns.meshup.data.AppTexts
import eu.threedns.meshup.data.TextSource

/**
 * Im laufenden Sprachanruf zu Video wechseln am Computer (Funktionsstufe 32, call.CallUpgrade). Der Wechsel läuft wie jeder
 * Anruf im CallManager des Handys; der Computer, auf dem Ton und Bild laufen, bietet dieselben Möglichkeiten wie die
 * Anrufansicht der App. Ohne Android, damit es sich testen lässt; benutzt in [DesktopCalls].
 *
 *  - Das Ereignis „call“ trägt `canVideo` („Video“ geht gerade: Anfrage im 1:1-Anruf bzw. Kamera im Gruppenanruf),
 *    `videoHint` (warum nicht – fertig übersetzt, für den gesperrten Knopf), `videoRequest` (`sent` = ich frage, `received` =
 *    das Gegenüber fragt, sonst null) und `videoNotice` (kurz nach einer Ablehnung bzw. ohne Antwort). Solange ich frage,
 *    kommt schon `profile` – der Computer zeigt die Vorschau seiner Kamera, sendet aber erst, wenn `video` true ist.
 *  - `{t: "callVideoRequest"}` fragt bzw. schaltet im Gruppenanruf die Kamera ein, `{t: "callVideoRequest", cancel: true}`
 *    zieht die eigene Anfrage zurück, `{t: "callVideoAnswer", accept}` beantwortet die des Gegenübers → `{}`. Nur auf dem
 *    Computer, auf dem Ton und Bild gerade laufen ([here]); sonst bzw. wenn es gerade nicht geht, ein Fehler mit Text.
 *
 * Ältere Computer überlesen die Felder und kennen die Anfragen nicht: Läuft der Anruf dort, fragt die Anrufansicht des Handys
 * (bzw. dessen Leiste), und nach dem Wechsel zeigen auch sie das Bild – `video` wird einfach true. Ältere Handys schicken
 * nichts davon; der Computer zeigt den Knopf dann nicht (phonecompat.js, Funktion `videoSwitch`).
 */
internal object DesktopVideoSwitch {
    /** Ab dieser Stufe (DesktopProtocol.API_LEVEL, phonecompat.js). */
    const val API = 32

    const val REQUEST = "callVideoRequest"
    const val ANSWER = "callVideoAnswer"

    /** Läuft der Anruf ([media] = Endgerät des CallManagers) gerade auf diesem Computer ([device] = seine Sitzung als Endgerät)? */
    fun here(media: CallMediaDevice?, device: CallMediaDevice?): Boolean = media != null && media === device

    /** Felder des Ereignisses „call“. */
    fun callFields(s: CallState, texts: TextSource = AppTexts): Array<Pair<String, Any?>> {
        val option = CallUpgrade.option(s)
        val request = when (s.videoRequest.takeIf { !s.video }) {
            VideoRequest.SENT -> "sent"
            VideoRequest.RECEIVED -> "received"
            null -> null
        }
        return arrayOf(
            "canVideo" to CallUpgrade.available(option),
            "videoHint" to CallUpgrade.hint(s, option, texts),
            "videoRequest" to request,
            "videoNotice" to s.videoNotice,
        )
    }

    /** Warum „Video“ gerade nicht geht – als Fehlertext für [REQUEST]; null = kein bestimmter Grund. */
    fun hint(s: CallState?, texts: TextSource = AppTexts): String? = CallUpgrade.hint(s, CallUpgrade.option(s), texts)
}
