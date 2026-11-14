package eu.threedns.meshup.mesh

/**
 * Lebenszeichen einer Mesh-Verbindung – reine Logik (Unit-Tests), alle Zeiten in ms auf einer Uhr, die im Tiefschlaf
 * weiterläuft (SystemClock.elapsedRealtime).
 *
 * Gepingt wird nur bei Stille: wenn [Profile.pingAfterMs] lang nichts gesendet wurde (hält NAT-Zuordnung und Mesh-Node wach)
 * oder nichts kam (fragt nach einem Lebenszeichen) – und nur von einer Seite, der, die verbunden hat ([pinger]). Die andere
 * pingt erst nach der anderthalbfachen Zeit, falls die erste schweigt (etwa im Tiefschlaf); im Normalfall antwortet sie nur
 * (PONG). Ältere Versionen pingen weiter alle 20 s von beiden Seiten – das verträgt sich.
 *
 * Kommt [Profile.deadAfterMs] lang nichts, wird nicht gleich getrennt, sondern erst per PING nachgefragt ([Action.PROBE]):
 * Nach dem Tiefschlaf stimmt die Stille oft nicht (die Gegenseite schlief auch, Daten liegen noch im Puffer). Erst wenn
 * darauf binnen [REPLY_MS] nichts kommt, ist die Verbindung tot ([Action.CLOSE]).
 */
internal object LinkTiming {
    /** Ping nach so langer Stille, tot nach so langer Stille (plus Nachfrage). */
    data class Profile(val pingAfterMs: Long, val deadAfterMs: Long)

    /** WLAN und Bluetooth: kein NAT dazwischen, ein Gerät, das geht, soll bald als getrennt gelten. */
    val NEARBY = Profile(pingAfterMs = 30_000L, deadAfterMs = 75_000L)

    /**
     * Über den Mesh-Node bzw. eine feste Adresse (oft über NAT im Mobilnetz): alle 60 s reicht für die Zuordnungen, der
     * Node trennt Tunnel erst nach 180 s ohne Daten (relay.js, DATA_IDLE_TIMEOUT_MS).
     */
    val REMOTE = Profile(pingAfterMs = 60_000L, deadAfterMs = 150_000L)

    /** Im Anruf fließt ohnehin Ton; eine hängende Verbindung soll aber nicht länger bleiben als früher. */
    const val CALL_DEAD_MS = 70_000L

    /** Antwortfrist auf eine Nachfrage – großzügig für Mobilfunk, der erst aus dem Ruhezustand kommt. */
    const val REPLY_MS = 5_000L

    fun profile(kind: TransportKind): Profile = when (kind) {
        TransportKind.LAN, TransportKind.BLUETOOTH -> NEARBY
        TransportKind.DIRECT, TransportKind.RELAY -> REMOTE
    }

    /** Ab so viel Stille pingt diese Seite: die verbindende sofort, die andere erst als Rückfall. */
    fun pingAfter(profile: Profile, pinger: Boolean): Long = if (pinger) profile.pingAfterMs else profile.pingAfterMs * 3 / 2

    enum class Action { NONE, PING, PROBE, CLOSE }

    /**
     * Zustand einer Verbindung: zuletzt etwas empfangen bzw. gesendet, zuletzt gepingt; [probeAt] = offene Nachfrage
     * (gilt, solange danach nichts kam), 0 = keine.
     */
    data class State(val lastReceived: Long, val lastSent: Long, val lastPing: Long, val probeAt: Long = 0)

    private fun probing(s: State) = s.probeAt > 0 && s.probeAt > s.lastReceived

    /**
     * PING, wenn so lange nichts gesendet oder nichts empfangen wurde – höchstens einer je Frist, auch wenn er (volle
     * Leitung) noch nicht draußen ist.
     */
    fun check(now: Long, s: State, profile: Profile, pinger: Boolean, deadAfterMs: Long = profile.deadAfterMs): Action {
        if (probing(s)) return if (now - s.probeAt >= REPLY_MS) Action.CLOSE else Action.NONE
        if (now - s.lastReceived >= deadAfterMs) return Action.PROBE
        return if (now >= nextPing(s, pingAfter(profile, pinger))) Action.PING else Action.NONE
    }

    /** Wann [check] frühestens wieder etwas anderes als [Action.NONE] liefern kann (absolute Zeit). */
    fun nextCheck(s: State, profile: Profile, pinger: Boolean, deadAfterMs: Long = profile.deadAfterMs): Long {
        if (probing(s)) return s.probeAt + REPLY_MS
        return minOf(s.lastReceived + deadAfterMs, nextPing(s, pingAfter(profile, pinger)))
    }

    private fun nextPing(s: State, after: Long): Long = maxOf(s.lastPing, minOf(s.lastSent, s.lastReceived)) + after

    /**
     * Geht gerade ein großer Frame hinaus? [lastChunkSent] = wann zuletzt ein Stück davon ans System ging (0 = nie). Die
     * Nachfrage (PING) wartet dann noch dahinter – [Action.CLOSE] gilt erst, wenn auch das Schreiben [REPLY_MS] lang stockt.
     * Bei einer toten Gegenseite stockt es, sobald der Sendepuffer voll ist; das Trennen verschiebt sich nur um diese Frist.
     */
    fun writing(now: Long, lastChunkSent: Long): Boolean = lastChunkSent > 0 && now - lastChunkSent < REPLY_MS
}

/**
 * Begrenzt eingehende Handshakes – reine Logik (Unit-Tests). Vor dem Handshake kennt die Engine die Gegenseite nicht: Wer nur
 * verbindet und schweigt, belegte sonst je Verbindung bis zur Frist einen Thread. Höchstens [max] zugleich, je Adresse im WLAN
 * höchstens [maxPerHost] (null = Adresse unbekannt bzw. nicht aussagekräftig, etwa Tunnel über denselben Mesh-Node).
 */
internal class HandshakeGate(private val max: Int, private val maxPerHost: Int) {
    private var total = 0
    private val hosts = HashMap<String, Int>()

    /** Platz für einen weiteren Handshake? Dann belegt – danach genau einmal [leave] mit derselben Adresse. */
    @Synchronized
    fun enter(host: String?): Boolean {
        if (total >= max) return false
        if (host != null) {
            val n = hosts[host] ?: 0
            if (n >= maxPerHost) return false
            hosts[host] = n + 1
        }
        total++
        return true
    }

    @Synchronized
    fun leave(host: String?) {
        if (total > 0) total--
        if (host != null) {
            val n = (hosts[host] ?: 0) - 1
            if (n > 0) hosts[host] = n else hosts.remove(host)
        }
    }
}

/**
 * Bis wann eine Gegenstelle die Zustellquittungen (DONE) schon bekommen hat – je Geräteschlüssel. Liegt dauerhaft in einer
 * kleinen Datei, damit nach einem Neustart des Prozesses nicht wieder alle Quittungen an jede Verbindung gehen. Gehört zum
 * Gerät [owner]: Eine Datei eines anderen Schlüssels (Konto gewechselt, wiederhergestellt) gilt nicht.
 */
internal object DoneSyncMarks {
    private const val HEADER = "done-sync 1"

    /** Höchstens so viele Gegenstellen – die zuletzt abgeglichenen bleiben. */
    const val MAX_PEERS = 2000

    fun encode(owner: String, marks: Map<String, Long>): String = buildString {
        append(HEADER).append(' ').append(owner).append('\n')
        marks.entries.sortedByDescending { it.value }.take(MAX_PEERS).forEach { (key, until) ->
            append(key).append(' ').append(until).append('\n')
        }
    }

    fun decode(owner: String, text: String): Map<String, Long> {
        val lines = text.lineSequence().filter { it.isNotBlank() }.toList()
        if (lines.firstOrNull() != "$HEADER $owner") return emptyMap()
        val out = HashMap<String, Long>()
        for (line in lines.drop(1)) {
            val key = line.substringBefore(' ')
            val until = line.substringAfter(' ', "").toLongOrNull() ?: continue
            if (key.length != 64 || key.any { it !in '0'..'9' && it !in 'a'..'f' } || until <= 0) continue
            out[key] = until
        }
        return out
    }
}
