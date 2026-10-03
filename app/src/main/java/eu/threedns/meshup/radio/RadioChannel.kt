package eu.threedns.meshup.radio

/**
 * Kanalvergabe eines Funk-Chats (Halbduplex): Höchstens einer spricht. Wer drückt, während ein anderer
 * spricht, bekommt „belegt“. Drücken zwei fast gleichzeitig (ihre TALKs kreuzen sich unterwegs),
 * entscheidet bei allen Beteiligten dieselbe Regel ([wins]): Wer früher gedrückt hat – auf die Sekunde
 * abgerundet, nach der Uhr des Sprechenden –, bei Gleichstand der kleinere Schlüssel. Das ist eine
 * feste Rangfolge: Jedes Gerät, das beide TALKs sieht, kommt zum selben Ergebnis, auch zu dritt und
 * egal in welcher Reihenfolge sie ankommen. Wer verliert, hört sofort auf zu senden.
 *
 * Reine Logik ohne Android; Zeiten in ms nach [clock] (elapsedRealtime). Nicht threadsicher – der
 * RadioManager ruft alles aus einem Thread.
 */
class RadioChannel(private val myKey: String, private val clock: () -> Long) {

    /** Wer spricht: [key] mit Funkspruch [txId]; [startedAt] = Uhr des Sprechenden (für [wins]). */
    data class Talker(
        val key: String,
        val txId: String,
        val startedAt: Long,
        val messageId: String?,
        /** Lokal: seit wann er spricht und wann zuletzt etwas von ihm kam. */
        val since: Long,
        val lastHeard: Long,
    ) {
        /** Rang für gleichzeitiges Drücken: die Sekunde des Drückens. */
        val rank: Long get() = Math.floorDiv(startedAt, 1000L)
    }

    sealed interface Result {
        /** [talker] hat jetzt den Kanal; [preempted] = wer ihn dafür verloren hat (null = war frei). */
        data class Taken(val talker: Talker, val preempted: Talker?) : Result

        /** Derselbe Funkspruch noch einmal (etwa nach einer neuen Verbindung): nichts ändert sich. */
        data object Refreshed : Result

        /** Der Kanal bleibt bei [holder]; der neue Anspruch hat verloren. */
        data class Busy(val holder: Talker) : Result
    }

    /** Wer gerade spricht (auch ich); null = Kanal frei. */
    var holder: Talker? = null
        private set

    /** Spreche ich gerade? */
    val mine: Boolean get() = holder?.key == myKey

    /** Ich drücke: [Result.Busy], wenn jemand anderes spricht. */
    fun talk(txId: String, startedAt: Long, messageId: String?): Result {
        expire()
        val current = holder
        if (current != null && current.key != myKey) return Result.Busy(current)
        val now = clock()
        val me = Talker(myKey, txId, startedAt, messageId, now, now)
        holder = me
        return Result.Taken(me, null)
    }

    /** TALK von [key] kam an. */
    fun onTalk(key: String, txId: String, startedAt: Long, messageId: String?): Result {
        expire()
        val now = clock()
        val current = holder
        if (current != null && current.key == key && current.txId == txId) {
            holder = current.copy(lastHeard = now)
            return Result.Refreshed
        }
        val claim = Talker(key, txId, startedAt, messageId, now, now)
        // Derselbe Absender mit neuem Funkspruch (das END ging verloren): einfach weiter.
        if (current == null || current.key == key || wins(claim, current)) {
            holder = claim
            return Result.Taken(claim, current?.takeIf { it.key != key })
        }
        return Result.Busy(current)
    }

    /** Ton von [key]: gehört er zum laufenden Funkspruch? Zählt dann als Lebenszeichen. */
    fun onAudio(key: String, txId: String): Boolean {
        val current = holder ?: return false
        if (current.key != key || current.txId != txId) return false
        holder = current.copy(lastHeard = clock())
        return true
    }

    /** END von [key]: liefert den beendeten Sprecher, wenn damit der Kanal frei wurde. */
    fun onEnd(key: String, txId: String): Talker? {
        val current = holder ?: return null
        if (current.key != key || current.txId != txId) return null
        holder = null
        return current
    }

    /** Ich lasse los (oder habe verloren): true, wenn ich den Kanal hatte. */
    fun release(txId: String): Boolean {
        val current = holder ?: return false
        if (current.key != myKey || current.txId != txId) return false
        holder = null
        return true
    }

    /** Verbindung zu [key] weg: Spricht er gerade, ist der Kanal frei. Liefert ihn. */
    fun onLinkLost(key: String): Talker? {
        val current = holder ?: return null
        if (current.key != key || key == myKey) return null
        holder = null
        return current
    }

    /**
     * Fremder Sprecher ohne Lebenszeichen ([SILENCE_TIMEOUT_MS]) oder länger als erlaubt
     * ([MAX_TALK_MS]): Kanal frei. Liefert ihn. Den eigenen Funkspruch beendet der RadioManager.
     */
    fun expire(): Talker? {
        val current = holder ?: return null
        if (current.key == myKey) return null
        val now = clock()
        if (now - current.lastHeard > SILENCE_TIMEOUT_MS || now - current.since > MAX_TALK_MS + GRACE_MS) {
            holder = null
            return current
        }
        return null
    }

    companion object {
        /** So lange ohne Ton und Signal gilt ein Sprecher als weg (Verbindung abgerissen). */
        const val SILENCE_TIMEOUT_MS = 2_500L

        /** Längster Funkspruch; danach wird automatisch losgelassen. */
        const val MAX_TALK_MS = 60_000L

        /** Spielraum für die Uhren und Verzögerungen anderer, bevor ein fremder Funkspruch als hängend gilt. */
        const val GRACE_MS = 5_000L

        /**
         * Gewinnt [a] gegen [b]? Feste Rangfolge: früher gedrückt (auf die Sekunde, Uhr des
         * Sprechenden), dann der kleinere Schlüssel, zuletzt die kleinere Funkspruch-ID.
         */
        fun wins(a: Talker, b: Talker): Boolean = when {
            a.rank != b.rank -> a.rank < b.rank
            a.key != b.key -> a.key < b.key
            else -> a.txId < b.txId
        }
    }
}
