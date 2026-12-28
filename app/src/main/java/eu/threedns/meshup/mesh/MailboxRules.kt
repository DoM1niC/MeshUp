package eu.threedns.meshup.mesh

import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.Outbox
import eu.threedns.meshup.data.db.MailboxCandidate
import eu.threedns.meshup.mesh.protocol.MailboxHint
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/** Postfach-Stand eines eigenen Umschlags (envelopes.mailbox, siehe [Mailbox]). */
object MailboxState {
    /** Noch nicht abgelegt – darf, wenn der Empfänger lange genug nicht erreichbar ist. */
    const val OPEN = 0

    /** Im Postfach abgelegt, der Node weckt den Empfänger: Die App weckt nicht mehr und bleibt dafür nicht wach. */
    const val DEPOSITED = 1

    /** Im Postfach abgelegt, der Node kann den Empfänger aber nicht wecken – das tut weiter die App (wie bisher). */
    const val DEPOSITED_SELF_WAKE = 2

    /** Nie ablegen: von einem Pseudonym (das Ablage-Token gehört zur Hauptidentität und verriete, wer dahintersteht). */
    const val NEVER = 3
}

/**
 * Schlüssel des eigenen Postfachs und Ablage-Token für Kontakte – aus einem Geheimnis des Geräts ([master], 32 Byte) und dem
 * statischen Schlüssel des Nodes ([nodeKey], aus dem Noise-Handshake). Je Node andere Werte: Was ein Node sieht, nützt bei
 * keinem anderen, und die Kennung verrät den eigenen Schlüssel nicht. Der Node prüft nur [token] (meshup_node/internal/mailbox,
 * mailboxToken) – mit dem Postfach-Schlüssel, den er beim Einrichten bekommt; die Kontakte kennt er nicht.
 * Gemeinsamer Testvektor: meshup_node/internal/mailbox und MailboxKeysTest.
 */
object MailboxKeys {
    private val KEY = "MeshUp-mailbox-key/1".toByteArray()
    private val ID = "MeshUp-mailbox-id/1".toByteArray()
    private val LABEL = "MeshUp-mailbox-label/1".toByteArray()
    private val TOKEN = "MeshUp-mailbox-token/1".toByteArray()

    /** Postfach-Schlüssel (32 Byte) – bekommt nur der Node. */
    fun boxKey(master: ByteArray, nodeKey: ByteArray): ByteArray = Crypto.hmacSha256(master, KEY, nodeKey)

    /** Postfach-Kennung (16 Byte): statt des eigenen Schlüssels. */
    fun boxId(master: ByteArray, nodeKey: ByteArray): ByteArray = Crypto.hmacSha256(master, ID, nodeKey).copyOf(16)

    /** Kennung eines Kontakts (Konto [contact]) in diesem Postfach (16 Byte) – für den Node ein Pseudonym. */
    fun label(master: ByteArray, nodeKey: ByteArray, contact: ByteArray): ByteArray = Crypto.hmacSha256(master, LABEL, nodeKey, contact).copyOf(16)

    /** Ablage-Token zu [label] (16 Byte). */
    fun token(boxKey: ByteArray, label: ByteArray): ByteArray = Crypto.hmacSha256(boxKey, TOKEN, label).copyOf(16)

    /** Hinweis für Kontakt [contact] auf das Postfach an [node] – diese Version nimmt dort auch Sammel-Ablagen an. */
    fun hint(master: ByteArray, node: String, nodeKey: ByteArray, contact: ByteArray): MailboxHint {
        val label = label(master, nodeKey, contact)
        return MailboxHint(node, boxId(master, nodeKey), label, token(boxKey(master, nodeKey), label), shared = true)
    }
}

/**
 * Regeln des Postfachs ohne Android (getestet): wann ein Umschlag abgelegt wird, wohin, was die Antwort des Nodes bedeutet und
 * wie die Postfächer der Gegenüber gespeichert werden.
 *
 * Inhalte an ein nicht verbundenes Gerät gehen fast sofort ins Postfach ([CONTENT_DELAY_MS]): Ist es am Node, steht der Tunnel
 * meist vorher; sonst zeigt die Nachricht gleich ✓ statt der Uhr und liegt schon bereit, wenn der geweckte Empfänger abholt.
 * Vorher warteten sie eine Minute auf eine direkte Verbindung – so lange stand die Uhr an jeder Nachricht an ein schlafendes
 * Handy. Bestätigungen und „zuletzt online“-Hinweise (ohne Uhr) weiter erst nach [RECEIPT_DELAY_MS]. Bevor die App einschläft,
 * alles, was noch wartet – sonst käme es nicht an, wenn der Absender offline geht, bevor der Empfänger aufwacht. Nie an ein gerade
 * verbundenes Gerät. Hinweise mit Platz ([slot]) nur an Nodes, die Plätze kennen: Dort ersetzt der neue den alten.
 */
object MailboxRules {
    const val CONTENT_DELAY_MS = 1_000L
    const val RECEIPT_DELAY_MS = 3 * 60_000L

    /** Was gesammelt gehen kann (mesh.FanOut), bleibt so lange der Sammel-Ablage vorbehalten – erst dann geht es doch einzeln. */
    const val FAN_GRACE_MS = 2_000L

    /** Nach „voll“ oder einem Fehler frühestens so spät wieder. */
    const val RETRY_MS = 30 * 60_000L

    /** Ein Postfach eines Gegenübers, alles als Hex (Kennung, Label, Token je 16 Byte). */
    @Serializable
    data class Hint(val node: String, val id: String, val label: String, val token: String, val shared: Boolean = false)

    /**
     * Was eine Abholrunde höchstens annimmt (Einträge und Zeichen, Base64). Der Node begrenzt selbst auf weit weniger (16 Umschläge,
     * 1,5 MiB samt Blobs); schickt er doch mehr, bleibt es liegen ([cut]), statt den Speicher zu füllen.
     */
    class FetchRound(private val maxItems: Int = 256, private val maxChars: Long = 8L * 1024 * 1024) {
        private var items = 0
        private var chars = 0L

        /** Etwas blieb liegen – die nächste Runde setzt hinter dem letzten Angenommenen fort. */
        var cut = false
            private set

        fun take(size: Int): Boolean {
            // Einmal voll, bleibt es dabei: Sonst rutschte Kleineres dazwischen, und das Ausgelassene käme nicht mehr an die Reihe.
            if (cut || items >= maxItems || (items > 0 && chars + size > maxChars)) {
                cut = true
                return false
            }
            items++
            chars += size
            return true
        }
    }

    private val json = Json { ignoreUnknownKeys = true }
    private val HEX32 = Regex("^[0-9a-f]{32}$")

    /** Gültige Hinweise: Node wie [NodeHints.normalize], Kennung, Label und Token je 16 Byte; je Node einer, höchstens [NodeHints.MAX]. */
    fun cleanHints(hints: List<MailboxHint>): List<Hint> = hints.asSequence()
        .filter { it.id.size == 16 && it.label.size == 16 && it.token.size == 16 }
        .mapNotNull { h -> NodeHints.normalize(h.node)?.let { Hint(it, h.id.toHex(), h.label.toHex(), h.token.toHex(), h.shared) } }
        .distinctBy { it.node }
        .take(NodeHints.MAX)
        .toList()

    fun encodeHints(hints: List<Hint>): String = json.encodeToString(ListSerializer(Hint.serializer()), hints)

    fun decodeHints(text: String?): List<Hint> {
        if (text.isNullOrBlank()) return emptyList()
        return runCatching { json.decodeFromString(ListSerializer(Hint.serializer()), text) }.getOrDefault(emptyList())
            .filter { HEX32.matches(it.id) && HEX32.matches(it.label) && HEX32.matches(it.token) && it.node.isNotBlank() }
    }

    /**
     * Ist [c] jetzt dran? [linked] = gerade direkt verbundene Geräte, [beforeSleep] = die App schläft gleich ein, [shared] = geht
     * per Sammel-Ablage (mesh.FanOut): sofort – der Empfänger hört am Node „neu“ und holt gleich ab, statt dass ein Tunnel je
     * Gerät den ganzen Inhalt trägt.
     */
    fun due(c: MailboxCandidate, linked: Set<String>, now: Long, beforeSleep: Boolean, shared: Boolean = false): Boolean {
        if (c.device in linked) return false
        return beforeSleep || shared || wait(c, now) <= 0
    }

    /**
     * Wie lange (ms) [c] noch auf eine direkte Verbindung wartet, bevor er **einzeln** abgelegt wird; 0 oder weniger = jetzt.
     * [fan] = er kann gesammelt gehen: sonst ginge, während die übrigen Umschläge desselben Inhalts noch versiegelt werden, der erste
     * schon einzeln hinaus.
     */
    fun wait(c: MailboxCandidate, now: Long, fan: Boolean = false): Long {
        val delay = when {
            c.messageId == Outbox.RECEIPT_TAG || c.messageId == Outbox.SEEN_TAG -> RECEIPT_DELAY_MS
            fan -> FAN_GRACE_MS
            else -> CONTENT_DELAY_MS
        }
        return c.storedAt + delay - now
    }

    /** Das erste Postfach des Geräts an einem verbundenen Node, der eins anbietet; null = gerade keins erreichbar. */
    fun target(hints: List<Hint>, connected: Set<String>): Hint? = hints.firstOrNull { it.node in connected }

    /**
     * Soll der Node den Empfänger wecken? Für Bestätigungen und „zuletzt online“ nie (wie push.WakeWait) – und nicht für
     * Beiträge im Feed ([eu.threedns.meshup.data.Feeds.QUIET_PREFIX]): Sonst weckte jeder Beitrag alle Follower. Was im Feed
     * einen Hinweis auslöst, weckt (data.Feeds.noticeTag).
     */
    fun wakes(messageId: String?): Boolean =
        messageId != Outbox.RECEIPT_TAG && messageId != Outbox.SEEN_TAG && messageId?.startsWith(eu.threedns.meshup.data.Feeds.QUIET_PREFIX) != true

    /**
     * Platz im Postfach (meshup_node/internal/mailbox, `slot`): Ein Umschlag mit Platz ersetzt dort den bisherigen desselben Absenders –
     * für „zuletzt online“, von dem nur der neueste zählt. null = kein Platz (alles andere).
     */
    fun slot(messageId: String?): String? = if (messageId == Outbox.SEEN_TAG) SEEN_SLOT else null

    private const val SEEN_SLOT = "seen"

    /** Was nach der Antwort des Nodes ([status] aus mbox-stored, null = keine Antwort) mit dem Umschlag geschieht. */
    sealed interface Outcome {
        /** Liegt im Postfach: neuer [state] ([MailboxState.DEPOSITED] bzw. [MailboxState.DEPOSITED_SELF_WAKE]). */
        data class Deposited(val state: Int) : Outcome

        /** Diesen Umschlag erst ab [at] wieder versuchen. */
        data class Retry(val at: Long) : Outcome

        /** Dieses Postfach gilt nicht mehr (unbekannt oder Token abgelehnt) – vergessen, bis das Gegenüber ein neues nennt. */
        data object Forget : Outcome

        /** Für diesen Node vorerst gar nichts mehr (zu viele, keine Antwort) – ab [at]. */
        data class Pause(val at: Long) : Outcome
    }

    fun outcome(status: String?, wake: Boolean, now: Long, retryAfterSec: Long? = null): Outcome = when (status) {
        "stored", "duplicate" -> Outcome.Deposited(if (wake) MailboxState.DEPOSITED else MailboxState.DEPOSITED_SELF_WAKE)
        "gone", "denied" -> Outcome.Forget
        // Zu groß bzw. vom Node nicht anzunehmen: bleibt beim direkten Weg (bis der Umschlag abläuft).
        "too-large", "invalid" -> Outcome.Retry(Long.MAX_VALUE)
        "full" -> Outcome.Retry(now + RETRY_MS)
        "limited" -> Outcome.Pause(now + (retryAfterSec ?: 60).coerceIn(1, 3600) * 1000)
        null -> Outcome.Pause(now + 60_000)
        else -> Outcome.Retry(now + RETRY_MS)
    }

    /**
     * Fingerabdruck der eigenen Postfächer ([boxes]: Node → Kennung) samt Schalter – ändert er sich, bekommen die Kontakte
     * einen neuen Hinweis ([eu.threedns.meshup.mesh.protocol.Payload.Nodes]).
     */
    fun fingerprint(enabled: Boolean, boxes: Map<String, String>): String = when {
        !enabled -> "off"
        boxes.isEmpty() -> ""
        // „shared;“: Seit den Sammel-Ablagen nennen die Hinweise MailboxHint.shared – einmal neu an alle, die sie schon hatten.
        else -> "shared;" + boxes.entries.sortedBy { it.key }.joinToString(",") { "${it.key}=${it.value}" }
    }

    /** Darf der Node an diese Push-Adresse wecken? [hosts] wie im Handshake des Nodes (`wake.hosts`, „host“ bzw. „host:port“). */
    fun pushAllowed(push: String?, hosts: Set<String>): Boolean {
        if (push == null || hosts.isEmpty()) return false
        val uri = runCatching { java.net.URI(push) }.getOrNull() ?: return false
        if (uri.scheme != "https") return false
        val host = uri.host?.lowercase()?.trimEnd('.') ?: return false
        return (if (uri.port > 0) "$host:${uri.port}" else host) in hosts
    }

    /** Kennung und Schlüssel als Hex für mbox-open. */
    fun hex(bytes: ByteArray): String = bytes.toHex()

    fun bytes(hex: String): ByteArray = hex.hexToBytes()
}
