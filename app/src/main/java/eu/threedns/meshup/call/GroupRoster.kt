package eu.threedns.meshup.call

/** Stand eines anderen Teilnehmers im Gruppenanruf – aus meiner Sicht. */
enum class PeerState {
    /** Eingeladen, noch keine Antwort. */
    INVITED,

    /** Es klingelt bei ihm. */
    RINGING,

    /** Laut einem anderen Teilnehmer im Anruf; er selbst hat sich noch nicht gemeldet. */
    CONNECTING,

    /** Im Anruf, Ton fließt. */
    JOINED,

    /** Im Anruf, aber die Verbindung zu ihm ist gerade weg. */
    RECONNECTING,
    DECLINED,
    BUSY,
    NO_ANSWER,

    /** Soll im Anruf sein, meldet sich aber nicht. */
    UNREACHABLE,
    LEFT,
}

/**
 * Wer in einem Gruppenanruf ist. Was ein Teilnehmer selbst meldet (JOIN, PRESENT, LEAVE, RINGING,
 * REJECT), zählt; Listen anderer ([eu.threedns.meshup.mesh.protocol.CallSignal.members]) sind nur
 * Hinweise ([PeerState.CONNECTING]), bis er sich selbst meldet. Nicht thread-sicher.
 */
class GroupRoster(private val now: () -> Long = System::currentTimeMillis) {
    private class Entry(var state: PeerState, var since: Long)

    private val entries = LinkedHashMap<String, Entry>()

    val keys: Set<String> get() = entries.keys

    fun state(key: String): PeerState? = entries[key]?.state

    fun states(): Map<String, PeerState> = entries.mapValues { it.value.state }

    private fun set(key: String, state: PeerState) {
        val e = entries[key]
        if (e == null) {
            entries[key] = Entry(state, now())
        } else if (e.state != state) {
            e.state = state
            e.since = now()
        }
    }

    /** Eingeladen. [again] = ausdrücklich erneut (auch nach Ablehnen oder Verlassen). */
    fun invite(key: String, again: Boolean = false) {
        val s = entries[key]?.state
        if (s == null || (again && s in CLOSED)) set(key, PeerState.INVITED)
    }

    /** Laut einem anderen Teilnehmer im Anruf. Überschreibt nichts, was er selbst gemeldet hat. */
    fun hint(key: String) {
        val s = entries[key]?.state
        if (s == null || s == PeerState.INVITED || s == PeerState.RINGING || s == PeerState.NO_ANSWER) set(key, PeerState.CONNECTING)
    }

    fun ringing(key: String) {
        val s = entries[key]?.state
        if (s == null || s == PeerState.INVITED || s == PeerState.NO_ANSWER) set(key, PeerState.RINGING)
    }

    /** JOIN oder PRESENT von ihm selbst. */
    fun joined(key: String) = set(key, PeerState.JOINED)

    fun left(key: String) {
        if (key in entries) set(key, PeerState.LEFT)
    }

    /** Abgelehnt bzw. besetzt – gilt nicht mehr, wenn er längst drin ist (verspätetes Signal). */
    fun rejected(key: String, busy: Boolean) {
        val s = entries[key]?.state
        if (s != PeerState.JOINED && s != PeerState.RECONNECTING) set(key, if (busy) PeerState.BUSY else PeerState.DECLINED)
    }

    fun linkLost(key: String) {
        if (entries[key]?.state == PeerState.JOINED) set(key, PeerState.RECONNECTING)
    }

    /** Verbindung wieder da – ob er noch im Anruf ist, klärt das PRESENT, das wir ihm dann schicken. */
    fun linkBack(key: String) {
        if (entries[key]?.state == PeerState.RECONNECTING) set(key, PeerState.JOINED)
    }

    /**
     * Fristen: Wer nicht abnimmt, gilt nach [ringMs] als „keine Antwort“; wer laut anderen drin ist, sich
     * aber nicht meldet, nach [confirmMs] als nicht erreichbar; eine abgerissene Verbindung nach [graceMs]
     * als verlassen. Liefert true, wenn sich etwas geändert hat.
     */
    fun expire(ringMs: Long, confirmMs: Long, graceMs: Long): Boolean {
        val t = now()
        var changed = false
        for ((_, e) in entries) {
            val next = when (e.state) {
                PeerState.INVITED, PeerState.RINGING -> PeerState.NO_ANSWER.takeIf { t - e.since >= ringMs }
                PeerState.CONNECTING -> PeerState.UNREACHABLE.takeIf { t - e.since >= confirmMs }
                PeerState.RECONNECTING -> PeerState.LEFT.takeIf { t - e.since >= graceMs }
                else -> null
            } ?: continue
            e.state = next
            e.since = t
            changed = true
        }
        return changed
    }

    /** An sie geht mein Ton. */
    fun audioTargets(): Set<String> = keysIn(PeerState.JOINED, PeerState.RECONNECTING)

    /** Mit ihnen läuft etwas: Verbindungen bevorzugt halten bzw. aufbauen. */
    fun watched(): Set<String> = keysIn(PeerState.INVITED, PeerState.RINGING, PeerState.CONNECTING, PeerState.JOINED, PeerState.RECONNECTING)

    /** Klingelt noch irgendwo (oder ist auf dem Weg dorthin)? */
    fun anyPending(): Boolean = entries.values.any { it.state == PeerState.INVITED || it.state == PeerState.RINGING || it.state == PeerState.CONNECTING }

    fun anyJoined(): Boolean = entries.values.any { it.state == PeerState.JOINED }

    /** Im Anruf, auch wenn die Verbindung gerade weg ist. */
    fun anyActive(): Boolean = entries.values.any { it.state == PeerState.JOINED || it.state == PeerState.RECONNECTING }

    private fun keysIn(vararg states: PeerState): Set<String> = entries.filterValues { it.state in states }.keys.toSet()

    companion object {
        private val CLOSED = setOf(PeerState.DECLINED, PeerState.BUSY, PeerState.NO_ANSWER, PeerState.UNREACHABLE, PeerState.LEFT)
    }
}
