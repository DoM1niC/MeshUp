package eu.threedns.meshup.desktop

import kotlinx.serialization.json.JsonObject

/**
 * Was Handy und Computer über die Verknüpfung vereinbaren – ohne Android, damit es sich testen lässt.
 *
 * Funktionsstufe („api“ im Hello), gleich wie desktop/src/renderer/phonecompat.js:
 *  1. Chats lesen und schreiben (erste Desktop-Version)
 *  2. Fotos, Videos, Dateien, Sprachnachrichten, Umfragen, Nachrichten bearbeiten, löschen und
 *     weiterleiten, Chats verwalten, Gruppen, Kontakte, Suche, Status
 *  3. Anrufe über den Computer (Hello „calls“: 1)
 *  4. Fehler mit Code, Absage verstehen, Weckruf-Adresse im Hello, Lebenszeichen
 *  5. Broadcast-Listen (Anfrage „broadcast“)
 *  6. Umfragen mit Laufzeit und beenden (poll mit „endsAt“, Anfrage „pollClose“, im Umfrage-JSON endsAt, closedAt, canClose)
 *  7. Bitte um den Live-Standort (Anfragen „locationRequest“, „locationShare“, „locationDecline“; an Nachrichten der
 *     Art 8 „locationRequest“ mit state, until, canAnswer; „locationShare“ antwortet mit started oder confirmOnPhone)
 *  8. Neue Push-Adresse während der Verbindung: `{t: "push", push}` vom Handy (null = Push aus), der Computer
 *     merkt sie sich und bestätigt mit `{t: "pushOk", push}`
 *  9. Über den Mesh-Node: QR-Code mit `r=1` (MeshUp im Browser nur so, ohne Adressen) – das Handy beobachtet den Computer am
 *     Node und verbindet sich durch einen Tunnel (RelayTransport.openLink), darin dasselbe Protokoll. Meldet der Computer
 *     das Handy ab, schickt er vorher `{t: "unlinked"}` – das Handy vergisst ihn dann ebenfalls (wie umgekehrt). Kann er
 *     eine Push-Adresse nicht wecken, bestätigt er `{t: "pushOk", push: null}`.
 * 10. Netz-Chats über eine Bridge (Plan „MeshUp-Bridges“ §5.8): an Chats `network`, `netLabel` (Name des Netzes für die
 *     Plakette „über …“) und `netKind`, `peerKey` dann null (kein MeshUp-Kontakt, keine Anrufe); Netz-Gruppen mit
 *     `group: true`; `chatInfo` liefert für sie `network`, `netLabel`, `identifiers`, `members` (nur Namen) und `security`
 *     (die ehrliche Kennzeichnung). Senden, Antworten, Reagieren und Lesen laufen über dieselben Anfragen.
 * 11. Medien in Netz-Chats (P5): Fotos, Videos, Dateien und Sprachnachrichten senden („upload“, „sendMedia“, „sendVoice“)
 *     und anzeigen bzw. abspielen („media“, „fileInfo“, „fileChunk“, „download“) wie in anderen Chats – das Handy lädt sie
 *     über die Bridge; `chatInfo` der Netz-Chats zusätzlich mit `avatarId`, `about`, `aboutAt`, `business`, `lastSeen`
 *     (nur, was das Netz liefert) und `phones` (lesbar formatiert).
 * 12. Status über eine Bridge (P6): In „stories“ auch Kontakte in anderen Netzen (`network`, `netLabel` am Verfasser und am
 *     Status, `canLike: false`), eigene Status mit `alsoNet` (auch dorthin gesendet), dazu `netStatus` = `{label, default}`,
 *     wenn eigene Status auch ins Netz können; „storyPost“ nimmt `alsoNet`, „storyMute“ auch x:-IDs, „storyViews“ nennt
 *     Betrachter aus dem Netz mit `netLabel`. „storyReply“ antwortet bei Status aus dem Netz im Einzelchat dort.
 *     Standort, Umfragen und Karten in Netz-Chats (P7): `location` mit `inNetwork` (Beginn eines Live-Standorts, den nur
 *     die App des Netzes weiterführt), Name und Anschrift stehen im `text`; Umfragen („poll“ ohne `endsAt`) und Stimmen
 *     („vote“) gehen über die Bridge, Kontakte und Termine kommen als Karten (Arten 9 und 10) wie sonst.
 *     Ohne neue Stufe (nur zusätzliche Felder): eigene Status, die im Netz selbst gepostet wurden (Bridge-Link 1.5, status.own,
 *     etwa am Handy in WhatsApp), stehen unter den eigenen mit `network` und `netLabel` („In … gepostet“);
 *     „storyDelete“ antwortet bei Status im Netz mit `netDeleted` (false: dort nicht gelöscht).
 * 13. Online-Status in Netz-Chats (Bridge-Link 1.4): Netz-Einzelchats tragen in `status` „online“ bzw. „zuletzt online …“
 *     (übersetzt wie bei MeshUp-Kontakten; fehlt = unbekannt, verborgen oder der Austausch ist aus), `chatInfo` ebenso
 *     `status`. Der Computer meldet mit `{t: "netWatch", chat, watching}`, dass er gerade in einen Netz-Chat schaut
 *     (Fenster fokussiert, Chat offen; alle 30 s wiederholt, `watching: false` beim Verlassen) – das Handy reicht es an
 *     die Bridge weiter: Solange jemand hinschaut, ist man im Netz „online“. Das Profilbild in der Info öffnet sich beim
 *     Anklicken groß (die Bilder kommen wie bisher über „avatar“, schon in voller Größe).
 * 14. Menü zum Chat in der Chatliste ([DesktopChatActions], desktop/src/renderer/chatmenu.js): `{t: "chatUnread", chat,
 *     unread}` markiert als ungelesen (Zähler mindestens 1, bis der Chat gelesen wird) bzw. als gelesen – Netz-Chats auch
 *     im Netz (NetCommand „mark_unread“); `{t: "netArchive", chat, archived}` archiviert einen Netz-Chat im Netz bzw. holt
 *     ihn zurück (MeshUp selbst kennt kein Archiv). Netz-Chats tragen in der Chatliste `netArchived`. Fehler
 *     CHAT_NOT_ALLOWED (falsche Art Chat) bzw. NET_SETTING (im Netz nicht übernommen). Stumm, Anheften, Favorit, Leeren,
 *     Löschen, Blockieren und Verlassen laufen wie bisher über „chatSet“, „clearChat“, „deleteChat“, „block“, „group“.
 *
 * Hello (dritte Handshake-Nachricht): `{name, secret|null, version: 1, calls: 1, api, appVersion, push}`.
 * Ältere Computer lesen nur name, secret und calls. Ein Computer ab Stufe 4 schickt vor dem Schließen
 * `{t: "rejected", reason}`, wenn er dieses Handy nicht (mehr) kennt; ältere schließen einfach.
 */
internal object DesktopProtocol {
    const val API_LEVEL = 14
    const val VERSION = 1
    const val CALLS = 1

    /** Der Computer ist jetzt mit einem anderen Handy gekoppelt. */
    const val REJECT_UNKNOWN_PHONE = "unknown-phone"

    /** Der Computer hat gar kein Handy mehr (dort „Handy abmelden“). */
    const val REJECT_NOT_PAIRED = "not-paired"

    /** Kopplungscode abgelaufen oder schon verbraucht. */
    const val REJECT_PAIRING_EXPIRED = "pairing-expired"

    /** Ohne Absage, aber mehrmals gleich wieder getrennt (ältere Computer). */
    const val REFUSED = "refused"

    /** Ab dieser Stufe weckt der Computer das Handy über die Push-Adresse aus dem Hello (desktop/src/main/wake.js). */
    const val WAKE_API = 4

    /**
     * Ab dieser Stufe bekommt der Computer eine neue Push-Adresse sofort ([pushUpdate]) – nicht erst beim nächsten
     * Verbinden. Ältere überlesen die Nachricht; für sie gilt weiter die Adresse aus dem Hello.
     */
    const val PUSH_UPDATE_API = 8

    /** Hello für den Computer; [push] = eigene Push-Adresse zum Wecken, wenn Push an ist. */
    fun hello(name: String, secret: String?, appVersion: String, push: String?): JsonObject = obj(
        "name" to name,
        "secret" to secret,
        "version" to VERSION,
        // Anrufe über den Computer (Protokoll in DesktopCalls).
        "calls" to CALLS,
        "api" to API_LEVEL,
        "appVersion" to appVersion,
        "push" to push,
    )

    /** Ab dieser Stufe verbindet sich das Handy auch über den Mesh-Node (QR-Code mit r=1) und versteht `{t: "unlinked"}`. */
    const val RELAY_API = 9

    /** Art im Handshake des Computers: MeshUp im Browser (eigenes Symbol, „Browser“ statt „Computer“). */
    const val KIND_BROWSER = "browser"

    /** Hat der Computer das Handy abgemeldet (ab Stufe [RELAY_API])? Dann vergisst es ihn ebenfalls. */
    fun unlinked(message: JsonObject): Boolean = message.str("t") == "unlinked"

    /** Neue Push-Adresse für den verbundenen Computer ([push] = null: Push ist aus, er kann das Handy nicht mehr wecken). */
    fun pushUpdate(push: String?): JsonObject = obj("t" to "push", "push" to push)

    /**
     * Muss der Computer die Adresse [current] noch bekommen? Nur ab [PUSH_UPDATE_API] ([remoteApi] aus seiner Info im
     * Handshake) und nur, wenn er bisher eine andere hat ([told]: aus dem Hello bzw. dem letzten [pushUpdate]).
     */
    fun pushUpdateNeeded(remoteApi: Int?, told: String?, current: String?): Boolean =
        (remoteApi ?: 0) >= PUSH_UPDATE_API && told != current

    /** Bestätigung einer [pushUpdate]: Diese Adresse hat der Computer jetzt; [Ack.push] = null heißt „Push aus“. */
    class Ack(val push: String?)

    /** Bestätigt [message] eine neue Push-Adresse? null, wenn es keine Bestätigung ist. */
    fun pushAck(message: JsonObject): Ack? =
        if (message.str("t") == "pushOk") Ack(message.str("push")?.takeIf { it.isNotBlank() }) else null

    /** Grund einer Absage des Computers; null, wenn [message] keine ist. */
    fun rejection(message: JsonObject): String? =
        if (message.str("t") == "rejected") message.str("reason")?.take(32)?.ifBlank { null } ?: REFUSED else null

    /** Fehlerantwort; [code] lesen Computer ab Stufe 4, ältere zeigen nur [message]. */
    fun error(id: Int, message: String, code: String?): JsonObject =
        if (code == null) obj("id" to id, "ok" to false, "error" to message) else obj("id" to id, "ok" to false, "error" to message, "code" to code)
}

/** Fehler einer Anfrage mit festem Code für den Computer, z. B. UNKNOWN_REQUEST (siehe DesktopApi.fail). */
internal class DesktopError(val code: String, message: String) : IllegalStateException(message)

/** Der Computer hat die Verbindung abgewiesen ([DesktopProtocol.rejection]). */
internal class DesktopRejected(val reason: String) : java.io.IOException("Abgewiesen: $reason")

/**
 * Lebenszeichen einer Verbindung zum Computer – reine Logik, Zeiten in ms. Tot ist die Verbindung,
 * wenn vom Computer zu lange nichts kam ([deadAfterMs]). Ein Ping (der Computer antwortet mit Pong,
 * auch ältere) geht raus, wenn wir [pingAfterMs] lang nichts gesendet oder nichts bekommen haben.
 * Große eigene Sendungen verlängern die Frist: Die Antwort steht dort hinter unseren Daten (gerechnet
 * mit [minRate] Byte/s). [probe] verlangt eine schnelle Antwort, etwa wenn die App in den Vordergrund kommt.
 */
internal class LinkLiveness(
    private val pingAfterMs: Long,
    private val deadAfterMs: Long,
    now: Long,
    private val minRate: Long = MIN_RATE,
) {
    enum class Action { NONE, PING, DEAD }

    private var lastReceived = now
    private var lastSent = now
    private var lastPing = now
    private var sentSince = 0L
    private var probeUntil = 0L

    @Synchronized
    fun received(now: Long) {
        lastReceived = now
        sentSince = 0
        probeUntil = 0
    }

    @Synchronized
    fun sent(now: Long, bytes: Int) {
        lastSent = now
        sentSince += bytes
    }

    /** Wann zuletzt etwas vom Computer kam (dieselbe Uhr wie die übrigen Zeiten). */
    @Synchronized
    fun lastReceived(): Long = lastReceived

    /** Ein Ping ist raus. */
    @Synchronized
    fun pinged(now: Long) {
        lastPing = now
    }

    /** Antwort binnen [timeoutMs] verlangen, sonst gilt die Verbindung als tot. */
    @Synchronized
    fun probe(now: Long, timeoutMs: Long) {
        val until = now + timeoutMs
        if (probeUntil == 0L || until < probeUntil) probeUntil = until
    }

    @Synchronized
    fun check(now: Long): Action {
        val backlog = backlogMs()
        return when {
            probeUntil != 0L && now >= probeUntil + backlog -> Action.DEAD
            now - lastReceived >= deadAfterMs + backlog -> Action.DEAD
            now - lastSent >= pingAfterMs -> Action.PING
            now - lastReceived >= pingAfterMs && now - lastPing >= pingAfterMs -> Action.PING
            else -> Action.NONE
        }
    }

    /** Wie lange bis zur nächsten fälligen Prüfung (ms, mindestens 0). */
    @Synchronized
    fun nextCheckIn(now: Long): Long {
        val backlog = backlogMs()
        var next = minOf(lastReceived + deadAfterMs + backlog, lastSent + pingAfterMs, maxOf(lastReceived, lastPing) + pingAfterMs)
        if (probeUntil != 0L) next = minOf(next, probeUntil + backlog)
        return (next - now).coerceAtLeast(0)
    }

    private fun backlogMs(): Long = sentSince * 1000 / minRate

    companion object {
        const val MIN_RATE = 32L * 1024
    }
}

/**
 * Wartezeit bis zum nächsten Verbindungsversuch: verdoppelt sich bis [maxMs] bzw. bis zur Grenze, die
 * [next] mitgibt (je länger der Computer weg ist, desto höher, [LinkRetry.maxBackoff]); [reset] nach
 * Erfolg oder Anstoß.
 */
internal class ReconnectBackoff(private val minMs: Long, private val maxMs: Long) {
    private var next = minMs

    fun next(limit: Long = maxMs): Long {
        val wait = next.coerceAtMost(limit)
        next = (wait * 2).coerceAtMost(maxOf(limit, minMs))
        return wait
    }

    fun reset() {
        next = minMs
    }
}

/**
 * Ältere Computer schicken keine Absage: Wird die Verbindung mehrmals hintereinander gleich wieder
 * geschlossen, ohne dass der Computer etwas geschickt hat, gilt das als Absage ([DesktopProtocol.REFUSED]).
 */
internal class QuickCloses(private val limit: Int = 3) {
    private var count = 0

    /** Sitzung zu Ende; [accepted] = der Computer hat etwas geschickt bzw. sie hielt eine Weile. true = abgewiesen. */
    fun record(accepted: Boolean): Boolean {
        count = if (accepted) 0 else count + 1
        return count >= limit
    }

    fun reset() {
        count = 0
    }
}

/** Wann es wieder versucht wird: nach einer Absage nur selten, sonst mit wachsenden Pausen. */
internal object LinkRetry {
    /** Nach einer ausdrücklichen Absage nur noch selten – sofort wieder erst nach neuer Kopplung (QR-Code). */
    const val REJECTED_RETRY_MS = 30 * 60_000L

    /** Ohne Absage, nur sofort getrennt: etwas öfter – vielleicht war der Computer nur gestört. */
    const val REFUSED_RETRY_MS = 10 * 60_000L

    /** Noch so lange warten (ms) – oder null: jetzt versuchen. Zeiten in ms seit 1970. */
    fun waitAfterRejection(reason: String?, rejectedAt: Long, now: Long): Long? {
        if (reason == null) return null
        val pause = if (reason == DesktopProtocol.REFUSED) REFUSED_RETRY_MS else REJECTED_RETRY_MS
        return (rejectedAt + pause - now).takeIf { it > 0 && now >= rejectedAt }
    }

    /** Längste Pause, solange der Computer höchstens [LinkKeepAwake.AWAY_MS] weg ist. */
    const val SHORT_MAX_BACKOFF_MS = 60_000L

    /** … bis zu einer Stunde weg. */
    const val MEDIUM_MAX_BACKOFF_MS = 5 * 60_000L

    /** … länger weg. */
    const val LONG_MAX_BACKOFF_MS = 15 * 60_000L

    /**
     * Längste Pause zwischen zwei Versuchen, solange der Computer nicht erreichbar ist: je länger er weg ist
     * ([awayMs] seit dem letzten Lebenszeichen), desto seltener – akkuschonend, vor allem ohne Push, wo der
     * Dienst dafür weiterläuft. Netzwechsel, App öffnen, Weckruf und ein Fund per mDNS versuchen trotzdem sofort.
     */
    fun maxBackoff(awayMs: Long): Long = when {
        awayMs < LinkKeepAwake.AWAY_MS -> SHORT_MAX_BACKOFF_MS
        awayMs < 60 * 60_000L -> MEDIUM_MAX_BACKOFF_MS
        else -> LONG_MAX_BACKOFF_MS
    }
}
