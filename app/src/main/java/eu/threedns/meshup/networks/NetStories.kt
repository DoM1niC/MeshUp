package eu.threedns.meshup.networks

import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.Stories
import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.data.db.StoryNetLinkEntity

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

    /**
     * Status aus dem Netz, den ein eigenes Gerät nachreicht (Payload.OwnNetStory): Verfasser (Kontakt im Netz bzw. das
     * eigene Konto [myKey]) und Status-Chat gehören zur Bridge [bridgeKey], die Ereignis-ID ist vernünftig.
     */
    fun fromOwnDevice(bridgeKey: String, author: String, chat: String, event: String, myKey: String): Boolean {
        if (bridgeKey.length != 64 || event.isBlank() || event.length > 255) return false
        val prefix = NetIds.PREFIX + NetIds.bridgeTag(bridgeKey) + ":"
        return chat.startsWith(prefix) && (author == myKey || author.startsWith(prefix))
    }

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
        paired && FEATURE in features && NetCaps.statusSend(networkCaps) && loginStates.any(::loginCanSend)

    /** Kann ein Login in diesem Zustand einen Status senden (nicht abgemeldet oder gesperrt)? */
    fun loginCanSend(state: String): Boolean = state !in GONE_STATES

    /**
     * Kennung der Sendung eines eigenen Status in einen Status-Chat: die erste wie bisher die Status-ID, jede weitere (eine
     * je eigener Nummer, [suffix]) mit eigenem Zusatz – die Bridge erkennt Doppeltes an der Kennung.
     */
    fun statusTxn(storyId: String, suffix: String?): String = if (suffix.isNullOrEmpty()) storyId else "$storyId$TXN_SEPARATOR$suffix"

    /** Status-ID zur Kennung einer Sendung ([statusTxn]). */
    fun storyOfTxn(txn: String): String = txn.substringBefore(TXN_SEPARATOR)

    /**
     * Der Status-Chat für [login] unter den schon bekannten [chats] eines Netzes (jeder Login hat seinen eigenen): der mit
     * diesem Login; hat das Netz nur einen Login ([loginCount]), auch einer, dessen Login die Bridge nicht genannt hat.
     * null = die Bridge muss ihn anlegen bzw. nennen.
     */
    fun statusChatFor(chats: List<ConversationEntity>, login: String, loginCount: Int): ConversationEntity? =
        chats.firstOrNull { it.netLogin == login } ?: if (loginCount <= 1) chats.firstOrNull { it.netLogin == null } else null

    /**
     * Welche Verknüpfung ein eigener Status als netChatId/netEventId trägt: die erste Sendung ([statusTxn] ohne Zusatz),
     * sobald sie bestätigt ist, sonst eine andere bestätigte, sonst die erste unbestätigte.
     */
    fun primaryLink(storyId: String, links: List<StoryNetLinkEntity>): StoryNetLinkEntity? =
        links.firstOrNull { it.netEventId != null && it.txn == storyId }
            ?: links.firstOrNull { it.netEventId != null }
            ?: links.firstOrNull { it.txn == storyId }
            ?: links.firstOrNull()

    /** Trenner zwischen Status-ID und Zusatz in [statusTxn] (kommt in Status-IDs nicht vor). */
    private const val TXN_SEPARATOR = "~"

    private const val OPAQUE = 0xFF000000.toInt()

    /** Logins in diesen Zuständen können nichts senden (abgemeldet, gesperrt bzw. Zugang ungültig). */
    private val GONE_STATES = setOf("LOGGED_OUT", "BAD_CREDENTIALS")
}
