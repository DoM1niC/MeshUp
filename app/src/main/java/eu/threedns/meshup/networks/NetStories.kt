package eu.threedns.meshup.networks

import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.Stories

/**
 * Status im Netz einer Bridge (Plan „MeshUp-Bridges“ §8, P6) – die Regeln ohne Android, damit sie sich testen lassen.
 *
 * Status aus dem Netz kommen im Status-Chat der Bridge (NetChat kind „status“) als NetEvent mit Payload.Story; der Ghost
 * ist der Verfasser. Sie laufen 24 Stunden ab der Zeit des Netzes ([expiresAt]), wecken nicht und benachrichtigen nicht.
 * Eigene Status gehen auf Wunsch auch dorthin – wer sie im Netz sieht, bestimmt dessen Status-Privatsphäre, nicht die
 * MeshUp-Auswahl.
 */
object NetStories {
    /** Art des Status-Chats in NetChat.kind. */
    const val KIND_STATUS = "status"

    /** Feature des Bridge-Links für Status in beide Richtungen (NetHello.features). */
    const val FEATURE = "status.v1"

    /** Lokale ID eines Status aus dem Netz: stabil aus Bridge und Ereignis-ID, nur Buchstaben und Ziffern wie andere Status-IDs. */
    fun storyId(bridgeKey: String, eventId: String): String =
        "n" + Crypto.sha256("$bridgeKey|$eventId".toByteArray(Charsets.UTF_8)).toHex().take(31)

    /** Ablauf: 24 Stunden ab der Zeit des Netzes ([at], höchstens jetzt). */
    fun expiresAt(at: Long, now: Long): Long = (at.takeIf { it in 1..now } ?: now) + Stories.TTL_MS

    /**
     * Hintergrund eines Text-Status aus dem Netz: jede Farbe, die das Netz schickt (WhatsApp kennt mehr als die zehn von
     * MeshUp), immer deckend; ohne Angabe die erste von MeshUp.
     */
    fun background(argb: Int): Int = if (argb == 0) Stories.BACKGROUNDS.first() else argb or OPAQUE

    /** Schrift (0 normal, 1 Serifen, 2 Schreibschrift – netzneutral wie in MeshUp); Unbekanntes wird normal. */
    fun font(font: Int): Int = font.takeIf { it in 0 until Stories.FONTS } ?: 0

    /**
     * Darf ein eigener Status an diese Bridge? Sie muss gekoppelt sein, Status über den Link können ([features]) und das
     * Netz Status senden dürfen ([networkCaps]); dazu ein Login in diesem Netz, der nicht abgemeldet oder gesperrt ist.
     */
    fun canSend(paired: Boolean, features: List<String>, networkCaps: String?, loginStates: List<String>): Boolean =
        paired && FEATURE in features && NetCaps.statusSend(networkCaps) && loginStates.any { it !in GONE_STATES }

    private const val OPAQUE = 0xFF000000.toInt()

    /** Logins in diesen Zuständen können nichts senden (abgemeldet, gesperrt bzw. Zugang ungültig). */
    private val GONE_STATES = setOf("LOGGED_OUT", "BAD_CREDENTIALS")
}
