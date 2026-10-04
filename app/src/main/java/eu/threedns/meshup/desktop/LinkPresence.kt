package eu.threedns.meshup.desktop

/**
 * Wie es um die Verbindung zu den verknüpften Computern steht – reine Logik ohne Android, Zeiten in ms
 * seit 1970 (Wanduhr: „zuletzt aktiv“ und die Fristen überstehen einen Neustart der App).
 *
 * Anzeige in der Benachrichtigung des Dienstes und unter „Verknüpfte Geräte“:
 * - verbunden: „Mit Computer verbunden“ bzw. „Verbunden“;
 * - die ersten [CONNECTING_MS] vergeblicher Versuche (nach einem Verlust, beim Start, nach einem
 *   Netzwechsel): „Verbindet mit …“;
 * - danach: „Computer … nicht erreichbar · zuletzt 14:52“ bzw. „Nicht erreichbar seit 14:52“.
 *
 * Die Benachrichtigung nennt den Computer nur, solange er ein Grund für den Dienst ist ([LinkKeepAwake]);
 * läuft der Dienst aus anderen Gründen, steht dort nichts zum Computer.
 */
object LinkPresence {
    /** So lange heißt es „Verbindet mit …“, danach „nicht erreichbar“. */
    const val CONNECTING_MS = 90_000L

    enum class State {
        CONNECTED,
        CONNECTING,
        UNREACHABLE,

        /** Gerade kein Versuch (etwa bevor der erste beginnt). */
        IDLE,
    }

    /** Stand eines Computers; [lastSeen] = zuletzt etwas von ihm gehört (0 = nie). */
    data class Status(val state: State, val lastSeen: Long)

    /** Was die Benachrichtigung des Dienstes zum Computer sagt (null: nichts). */
    data class Notice(val state: State, val name: String, val lastSeen: Long)

    /**
     * Der Computer, der den Dienst am längsten braucht – für „Im Hintergrund wach“ in den Einstellungen: verbunden bzw.
     * bis wann MeshUp noch auf ihn wartet ([until], ms seit 1970; [Long.MAX_VALUE] solange verbunden).
     */
    data class Hold(val name: String, val connected: Boolean, val until: Long)

    data class Inputs(
        val devices: List<LinkedDesktop> = emptyList(),
        /** Gerade verbundene Computer (Schlüssel). */
        val connected: Set<String> = emptySet(),
        /** Seit wann vergeblich versucht wird, je Computer; fehlt, solange verbunden. */
        val trying: Map<String, Long> = emptyMap(),
        /** Zuletzt etwas gehört, auch wenn es noch nicht gespeichert ist (sonst gilt [LinkedDesktop.lastSeen]). */
        val heard: Map<String, Long> = emptyMap(),
        /** „Im Hintergrund verbunden bleiben“. */
        val keepConnected: Boolean = true,
        /** Eigene Push-Adresse, wenn Push aktiv ist (ntfy oder FCM), sonst null. */
        val pushAddress: String? = null,
    )

    /**
     * [keepAwake]: Braucht ein Computer den Vordergrunddienst? [nextChange]: wann sich von selbst etwas
     * ändert (Frist läuft ab, ms seit 1970), null = erst mit neuen Eingaben. [hold]: welcher Computer ihn wie
     * lange braucht (null, wenn keiner).
     */
    data class Snapshot(val statuses: Map<String, Status>, val notice: Notice?, val keepAwake: Boolean, val nextChange: Long?, val hold: Hold? = null) {
        companion object {
            val EMPTY = Snapshot(emptyMap(), null, false, null)
        }
    }

    fun state(connected: Boolean, tryingSince: Long?, now: Long): State = when {
        connected -> State.CONNECTED
        tryingSince == null -> State.IDLE
        now - tryingSince < CONNECTING_MS -> State.CONNECTING
        else -> State.UNREACHABLE
    }

    fun lastSeen(d: LinkedDesktop, heard: Map<String, Long>): Long = maxOf(d.lastSeen, heard[d.key] ?: 0)

    fun snapshot(i: Inputs, now: Long): Snapshot {
        var next: Long? = null
        fun soon(at: Long) {
            if (at > now && (next == null || at < next!!)) next = at
        }
        val statuses = LinkedHashMap<String, Status>()
        var connectedNotice: Notice? = null
        var otherNotice: Notice? = null
        var keepAwake = false
        var hold: Hold? = null
        for (d in i.devices) {
            val connected = d.key in i.connected
            val lastSeen = lastSeen(d, i.heard)
            val since = i.trying[d.key]
            val state = state(connected, since, now)
            if (state == State.CONNECTING && since != null) soon(since + CONNECTING_MS)
            statuses[d.key] = Status(state, lastSeen)
            val until = LinkKeepAwake.neededUntil(d, connected, lastSeen, i.keepConnected, i.pushAddress)
            if (now >= until) continue
            keepAwake = true
            if (until != Long.MAX_VALUE) soon(until)
            if (hold == null || until > hold.until) hold = Hold(d.displayName, connected, until)
            if (connected) {
                if (connectedNotice == null) connectedNotice = Notice(State.CONNECTED, d.displayName, lastSeen)
            } else if (otherNotice == null) {
                // Noch kein Versuch gestartet: gleich geht es los.
                otherNotice = Notice(if (state == State.IDLE) State.CONNECTING else state, d.displayName, lastSeen)
            }
        }
        return Snapshot(statuses, connectedNotice ?: otherNotice, keepAwake, next, hold)
    }
}

/**
 * Ob ein verknüpfter Computer das Handy im Hintergrund wach hält, mit Vordergrunddienst. Push (ntfy oder
 * FCM) ist die akkuschonende Art; der Dienst läuft nur, wo er nötig ist – und für einen Computer, der weg ist,
 * nie ohne Ende:
 * - verbunden: immer, auch mit „Im Hintergrund verbunden bleiben“ aus (Standby, Bildschirm aus);
 * - weg, und der Computer kann das Handy wecken (Push an, er hat die aktuelle Adresse, [canWake]): noch
 *   [AWAY_MS] nach dem letzten Lebenszeichen (Netzwechsel, Laptop kurz zu), dann schläft die App wie im
 *   Push-Modus – kommt der Computer wieder, weckt er das Handy;
 * - weg, Push an, aber der Computer kennt die aktuelle Adresse nicht ([needsAddress]: nie mit Push verbunden oder
 *   die Adresse ist seitdem neu): höchstens [NO_WAKE_MS]. Vorher lief der Dienst dann ohne Ende – ein ausgeschalteter
 *   Computer hielt das Handy dauerhaft unter „Aktive Apps“, auch mit „Dauerhaft verbunden“ aus. „Verknüpfte Geräte“
 *   sagt, wie er die Adresse bekommt; verbindet er sich wieder, hat er sie (Hello bzw. ab Stufe 8 `{t: "push"}`);
 * - weg, ganz ohne Push: höchstens [NO_PUSH_MS], mit seltener werdenden Versuchen ([LinkRetry.maxBackoff]) – sonst
 *   fände der Computer das Handy erst wieder, wenn die App offen ist; ist er länger weg, schläft die App trotzdem;
 * - „Im Hintergrund verbunden bleiben“ aus: nur noch [GRACE_MS] nach dem letzten Lebenszeichen;
 * - Computer ohne Lebenszeichen (nie gesehen) und Computer, die das Handy abweisen, zählen nicht.
 */
internal object LinkKeepAwake {
    /** Nach dem letzten Lebenszeichen noch so lange, wenn „Im Hintergrund verbunden bleiben“ aus ist. */
    const val GRACE_MS = 5 * 60_000L

    /** Mit Push: so lange nach dem letzten Lebenszeichen, dann schläft die App, bis der Computer weckt. */
    const val AWAY_MS = 10 * 60_000L

    /** Push an, aber der Computer kennt die aktuelle Adresse nicht: höchstens so lange nach dem letzten Lebenszeichen. */
    const val NO_WAKE_MS = 30 * 60_000L

    /** Ganz ohne Push: höchstens so lange nach dem letzten Lebenszeichen (ein Tag). */
    const val NO_PUSH_MS = 24 * 60 * 60_000L

    /**
     * Kann der Computer das Handy wecken? Push ist an, und er hat genau diese Adresse: beim letzten Verbinden im Hello
     * bekommen bzw. (ab Stufe [DesktopProtocol.PUSH_UPDATE_API]) während der Verbindung bestätigt.
     */
    fun canWake(d: LinkedDesktop, pushAddress: String?): Boolean = pushAddress != null && d.wake == pushAddress

    /**
     * Push ist an, aber [d] kennt die aktuelle Adresse nicht und kann das Handy deshalb nicht wecken – Hinweis unter
     * „Verknüpfte Geräte“, solange er nicht verbunden ist (abweisende Computer ausgenommen).
     */
    fun needsAddress(d: LinkedDesktop, pushAddress: String?): Boolean = pushAddress != null && d.rejection == null && d.wake != pushAddress

    /** Wie lange nach dem letzten Lebenszeichen der Dienst noch auf einen Computer wartet, der weg ist. */
    fun awayLimit(d: LinkedDesktop, keepConnected: Boolean, pushAddress: String?): Long = when {
        !keepConnected -> GRACE_MS
        canWake(d, pushAddress) -> AWAY_MS
        pushAddress != null -> NO_WAKE_MS
        else -> NO_PUSH_MS
    }

    /**
     * Bis wann [d] den Dienst braucht (ms seit 1970; vorbei = gar nicht mehr, [Long.MAX_VALUE] = solange verbunden).
     * [lastSeen]: zuletzt etwas vom Computer gehört (0 = nie).
     */
    fun neededUntil(d: LinkedDesktop, connected: Boolean, lastSeen: Long, keepConnected: Boolean, pushAddress: String?): Long = when {
        connected -> Long.MAX_VALUE
        d.rejection != null || lastSeen <= 0 -> Long.MIN_VALUE
        else -> lastSeen + awayLimit(d, keepConnected, pushAddress)
    }
}
