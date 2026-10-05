package eu.threedns.meshup.networks

import java.util.concurrent.ConcurrentHashMap

/**
 * Wann ein Profil- bzw. Gruppenbild aus dem Netz (NetCommand „avatar“) wieder geholt werden darf, nachdem es nicht kam. Ohne
 * Android und mit eigener Uhr ([clock], ms), damit es sich testen lässt.
 *
 * Der Gateway merkt sich Fehlschläge nicht: Ohne Pause kostete eine nicht mehr lieferbare Bild-URI in einer belebten
 * WhatsApp-Gruppe mit jeder Nachricht einen vergeblichen Abruf über Mesh bzw. Mobilfunk. Deshalb zählen Fehlschläge je
 * Besitzer (Kontakt bzw. Chat im Netz) und Bild: Nach dem ersten wartet ein neuer Versuch [FIRST_PAUSE_MS], nach jedem
 * weiteren doppelt so lange, höchstens [MAX_PAUSE_MS]. Ein neues Bild (andere URI) beginnt von vorn, ein gelungener Abruf
 * vergisst den Fehlschlag. Nur im Speicher – nach einem Neustart wird einmal neu versucht.
 */
class NetAvatarBackoff(private val clock: () -> Long) {
    private class Failure(val uri: String, val count: Int, val at: Long)

    /** Letzter Fehlschlag je Besitzer (höchstens einer: ein neues Bild ersetzt den alten Eintrag). */
    private val failures = ConcurrentHashMap<String, Failure>()

    /** Darf das Bild [uri] von [owner] jetzt geholt werden – kein Fehlschlag damit bzw. die Pause ist um? */
    fun mayFetch(owner: String, uri: String): Boolean {
        val f = failures[owner]?.takeIf { it.uri == uri } ?: return true
        val since = clock() - f.at
        // Uhr zurückgestellt: lieber einmal zu früh versuchen als stundenlang gar nicht.
        return since < 0 || since >= pause(f.count)
    }

    /** Das Bild [uri] von [owner] kam nicht (keine Antwort, Fehler des Gateways, leer). */
    fun failed(owner: String, uri: String) {
        val now = clock()
        failures.compute(owner) { _, f -> Failure(uri, if (f?.uri == uri) f.count + 1 else 1, now) }
    }

    /** Das Bild [uri] von [owner] ist da. */
    fun succeeded(owner: String, uri: String) {
        failures.computeIfPresent(owner) { _, f -> f.takeIf { it.uri != uri } }
    }

    companion object {
        /** Pause nach dem ersten Fehlschlag. */
        const val FIRST_PAUSE_MS = 10 * 60_000L

        /** Längste Pause (nach vielen Fehlschlägen in Folge). */
        const val MAX_PAUSE_MS = 6 * 60 * 60_000L

        /** Pause nach [failures] Fehlschlägen in Folge: 10, 20, 40 … Minuten, höchstens sechs Stunden. */
        fun pause(failures: Int): Long =
            if (failures <= 0) 0 else (FIRST_PAUSE_MS shl (failures - 1).coerceAtMost(MAX_SHIFT)).coerceAtMost(MAX_PAUSE_MS)

        /** Mehr Verdopplungen braucht es bis zur längsten Pause nicht (und so läuft nichts über). */
        private const val MAX_SHIFT = 10
    }
}
