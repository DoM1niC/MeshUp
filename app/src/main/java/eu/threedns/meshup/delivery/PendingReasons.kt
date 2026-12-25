package eu.threedns.meshup.delivery

import eu.threedns.meshup.R
import eu.threedns.meshup.data.AppTexts
import eu.threedns.meshup.data.TextSource
import eu.threedns.meshup.data.db.PendingEnvelopeRow
import eu.threedns.meshup.mesh.TransportKind

/*
 * Warum ist eine eigene Nachricht noch nicht angekommen? Ohne Server gibt es keine Stelle, die das weiß – die App
 * kann nur ableiten, was sie selbst sieht: Ist ein Gerät des Empfängers direkt verbunden (WLAN, Bluetooth, Tunnel
 * über den Mesh-Node)? Hat dieses Handy Internet und einen Mesh-Node? Kennt es eine Push-Adresse des Empfängers,
 * und wann ging der letzte Weckruf hinaus? Der Mesh-Node bewahrt nichts auf (meshup_node/README.md) – er vermittelt nur
 * Tunnel zwischen zwei Geräten, die beide gerade online sind. Hier steht nur die reine Ableitung samt Texten;
 * was gerade gilt, sammelt PendingDeliveries.
 */

/** Mesh-Nodes aus Sicht dieses Geräts. */
enum class NodeState {
    /** Ausgeschaltet oder keiner eingetragen. */
    OFF,

    /** Verbindung wird aufgebaut. */
    CONNECTING,
    CONNECTED,

    /** Eingetragen, aber gerade nicht erreichbar. */
    UNREACHABLE,
}

/** Eigene Lage: Internet (von Android geprüft) und Mesh-Nodes. */
data class OwnLink(val internet: Boolean, val nodes: NodeState)

/**
 * Was die App über die Verbindung zu einem Empfänger weiß. Empfänger ist ein Konto: [connectedVia] ist der beste
 * direkte Weg zu irgendeinem seiner Geräte, [wakeable] und [lastWakeAt] gelten für seine Push-Adresse. Gehen
 * Umschläge künftig je Gerät, füllt man das je Gerät und fasst die Gründe mit [PendingReason.best] zusammen.
 */
data class RecipientLink(
    val connectedVia: TransportKind? = null,
    /** Eine Push-Adresse ist bekannt (aus seinem Profil). */
    val wakeable: Boolean = false,
    /** Letzter Weckruf seit dem Start der App; 0 = keiner. */
    val lastWakeAt: Long = 0,
)

/** Wahrscheinlicher Grund, warum eine eigene Nachricht einen Empfänger noch nicht erreicht hat. */
sealed interface PendingReason {
    /** Ein Gerät des Empfängers ist verbunden – die Nachricht geht gerade raus. */
    data class Connected(val via: TransportKind) : PendingReason

    /** Im Postfach seines Mesh-Nodes abgelegt (mesh.Mailbox); kommt an, sobald sich sein Handy dort meldet. */
    data object InMailbox : PendingReason

    /** Per Push geweckt (um [at]); kommt an, sobald sich sein Handy meldet. */
    data class Woken(val at: Long) : PendingReason

    /** Weckbar, der Weckruf geht gleich hinaus. */
    data object Waking : PendingReason

    /** Verbindung zum Mesh-Node wird aufgebaut – bis dahin nur über Geräte in der Nähe. */
    data object NodeConnecting : PendingReason

    /** Keine Push-Adresse: kommt an, wenn er MeshUp öffnet oder ein anderes Gerät die Nachricht mitbringt. */
    data object NotWakeable : PendingReason

    /** Mesh-Node nicht erreichbar – nur über Geräte in der Nähe. */
    data object NodeUnreachable : PendingReason

    /** Mesh-Nodes ausgeschaltet – nur über Geräte in der Nähe. */
    data object NodesOff : PendingReason

    /** Kein Internet – nur über Geräte in der Nähe. */
    data object NoInternet : PendingReason

    /** Umschlag abgelaufen, die Nachricht steht als fehlgeschlagen da („Erneut senden“). */
    data object Expired : PendingReason

    companion object {
        /** Der aussichtsreichste von mehreren Gründen, etwa je Gerät eines Empfängers; null bei keinem. */
        fun best(reasons: Collection<PendingReason>): PendingReason? = reasons.minByOrNull { rank(it) }

        /** Name für den Computer (DesktopApi, desktop/src/renderer/delivery.js). */
        fun key(r: PendingReason): String = when (r) {
            is Connected -> "connected"
            InMailbox -> "mailbox"
            is Woken -> "woken"
            Waking -> "waking"
            NodeConnecting -> "nodeConnecting"
            NotWakeable -> "notWakeable"
            NodeUnreachable -> "nodeUnreachable"
            NodesOff -> "nodesOff"
            NoInternet -> "noInternet"
            Expired -> "expired"
        }

        private fun rank(r: PendingReason): Int = when (r) {
            is Connected -> 0
            InMailbox -> 1
            is Woken -> 2
            Waking -> 3
            NodeConnecting -> 4
            NotWakeable -> 5
            NodeUnreachable -> 6
            NodesOff -> 7
            NoInternet -> 8
            Expired -> 9
        }
    }
}

object PendingReasons {
    /**
     * Grund aus eigener Lage und dem, was über den Empfänger bekannt ist. Verbunden geht vor allem; ohne Internet,
     * ohne Mesh-Node (aus, nicht erreichbar, noch im Aufbau) hilft auch kein Weckruf – das Gegenüber fände dann
     * ohnehin keinen Weg zu uns, außer über Geräte in der Nähe.
     */
    fun of(own: OwnLink, recipient: RecipientLink): PendingReason {
        recipient.connectedVia?.let { return PendingReason.Connected(it) }
        if (!own.internet) return PendingReason.NoInternet
        return when (own.nodes) {
            NodeState.OFF -> PendingReason.NodesOff
            NodeState.UNREACHABLE -> PendingReason.NodeUnreachable
            NodeState.CONNECTING -> PendingReason.NodeConnecting
            NodeState.CONNECTED -> when {
                !recipient.wakeable -> PendingReason.NotWakeable
                recipient.lastWakeAt > 0 -> PendingReason.Woken(recipient.lastWakeAt)
                else -> PendingReason.Waking
            }
        }
    }

    /** Ausstehendes je Chat, die am längsten wartenden zuerst. */
    fun byChat(rows: List<PendingEnvelopeRow>): List<PendingChat> =
        rows.groupBy { it.conversationId }.map { (id, list) ->
            PendingChat(
                conversationId = id,
                messages = list.mapTo(HashSet()) { it.messageId }.size,
                oldest = list.minOf { it.createdAt },
                expiresAt = list.minOf { it.expiresAt },
                recipients = list.sortedBy { it.createdAt }.map { it.recipientKey }.distinct(),
            )
        }.sortedBy { it.oldest }

    /** Zahl der Nachrichten, die noch mindestens einen Empfänger nicht erreicht haben. */
    fun messageCount(rows: List<PendingEnvelopeRow>): Int = rows.mapTo(HashSet()) { it.messageId }.size
}

/** Stand einer Nachricht für einen Empfänger: Grund, seit wann unterwegs, Ablauf, schon an andere Geräte übergeben. */
data class PendingInfo(val reason: PendingReason, val since: Long, val expiresAt: Long, val handedOn: Boolean = false)

/** Ausstehendes eines Chats (Einzelchat, Gruppe oder Kopien einer Rundnachricht). */
data class PendingChat(
    val conversationId: String,
    val messages: Int,
    val oldest: Long,
    val expiresAt: Long,
    /** Empfänger, die noch etwas bekommen – zuerst die, auf die am längsten gewartet wird. */
    val recipients: List<String>,
)

/** Zeitspanne grob wie in der Oberfläche: unter einer Minute, Minuten, Stunden, Tage. */
sealed interface Span {
    data object Now : Span

    data class Minutes(val n: Int) : Span

    data class Hours(val n: Int) : Span

    data class Days(val n: Int) : Span

    companion object {
        private const val MINUTE = 60_000L
        private const val HOUR = 60 * MINUTE
        private const val DAY = 24 * HOUR

        /** Vergangene Zeit, abgerundet („vor 3 Min.“ ab 3:00, „seit 1 Tag“ bis knapp 2 Tage). */
        fun elapsed(ms: Long): Span = when {
            ms < MINUTE -> Now
            ms < HOUR -> Minutes((ms / MINUTE).toInt())
            ms < DAY -> Hours((ms / HOUR).toInt())
            else -> Days((ms / DAY).toInt())
        }

        /** Verbleibende Zeit, aufgerundet: Ein frisch gesendeter Umschlag „läuft in 14 Tagen ab“, nicht in 13. */
        fun remaining(ms: Long): Span {
            val minutes = ceil(ms, MINUTE).coerceAtLeast(1)
            if (minutes < 60) return Minutes(minutes.toInt())
            val hours = ceil(ms, HOUR)
            if (hours < 24) return Hours(hours.toInt())
            return Days(ceil(ms, DAY).toInt())
        }

        private fun ceil(ms: Long, unit: Long) = (ms + unit - 1) / unit
    }
}

/** Texte zu [PendingReason] und den Zeitangaben – über [TextSource], damit Unit-Tests beide Sprachen prüfen. */
object DeliveryTexts {
    /** Grund für [name]; [now] für „vor 3 Min.“. */
    fun reason(reason: PendingReason, name: String, now: Long, texts: TextSource = AppTexts): String = when (reason) {
        is PendingReason.Connected -> texts.get(R.string.delivery_reason_connected, via(reason.via, texts))
        PendingReason.InMailbox -> texts.get(R.string.delivery_reason_mailbox, name)
        is PendingReason.Woken -> texts.get(R.string.delivery_reason_woken, name, ago(now - reason.at, texts))
        PendingReason.Waking -> texts.get(R.string.delivery_reason_waking, name)
        PendingReason.NodeConnecting -> texts.get(R.string.delivery_reason_node_connecting)
        PendingReason.NotWakeable -> texts.get(R.string.delivery_reason_not_wakeable, name)
        PendingReason.NodeUnreachable -> texts.get(R.string.delivery_reason_node_unreachable)
        PendingReason.NodesOff -> texts.get(R.string.delivery_reason_nodes_off)
        PendingReason.NoInternet -> texts.get(R.string.delivery_reason_no_internet)
        PendingReason.Expired -> texts.get(R.string.delivery_reason_expired)
    }

    /** Name eines Wegs: „WLAN“, „Bluetooth“, „Mesh-Node“, „feste Adresse“. */
    fun via(kind: TransportKind, texts: TextSource = AppTexts): String = texts.get(
        when (kind) {
            TransportKind.LAN -> R.string.delivery_via_wifi
            TransportKind.BLUETOOTH -> R.string.delivery_via_bluetooth
            TransportKind.RELAY -> R.string.delivery_via_node
            TransportKind.DIRECT -> R.string.delivery_via_address
        },
    )

    /** „gerade eben“, „vor 3 Min.“, „vor 2 Std.“, „vor 3 Tagen“. */
    fun ago(ms: Long, texts: TextSource = AppTexts): String = when (val s = Span.elapsed(ms)) {
        Span.Now -> texts.get(R.string.delivery_just_now)
        is Span.Minutes -> texts.plural(R.plurals.delivery_minutes_ago, s.n, s.n)
        is Span.Hours -> texts.plural(R.plurals.delivery_hours_ago, s.n, s.n)
        is Span.Days -> texts.plural(R.plurals.delivery_days_ago, s.n, s.n)
    }

    /** „gerade gesendet“, „seit 5 Min.“, „seit 2 Std.“, „seit 3 Tagen“. */
    fun since(ms: Long, texts: TextSource = AppTexts): String = when (val s = Span.elapsed(ms)) {
        Span.Now -> texts.get(R.string.delivery_since_now)
        is Span.Minutes -> texts.plural(R.plurals.delivery_since_minutes, s.n, s.n)
        is Span.Hours -> texts.plural(R.plurals.delivery_since_hours, s.n, s.n)
        is Span.Days -> texts.plural(R.plurals.delivery_since_days, s.n, s.n)
    }

    /** „läuft in 14 Tagen ab“, „läuft in 3 Std. ab“; null, wenn schon abgelaufen. */
    fun expiresIn(ms: Long, texts: TextSource = AppTexts): String? {
        if (ms <= 0) return null
        return when (val s = Span.remaining(ms)) {
            // Aufgerundet gibt es kein „gleich“ – mindestens eine Minute.
            Span.Now -> texts.plural(R.plurals.delivery_expires_minutes, 1, 1)
            is Span.Minutes -> texts.plural(R.plurals.delivery_expires_minutes, s.n, s.n)
            is Span.Hours -> texts.plural(R.plurals.delivery_expires_hours, s.n, s.n)
            is Span.Days -> texts.plural(R.plurals.delivery_expires_days, s.n, s.n)
        }
    }

    /** Zweite Zeile: „seit 5 Min. · an andere Geräte mitgegeben · läuft in 14 Tagen ab“. */
    fun details(info: PendingInfo, now: Long, texts: TextSource = AppTexts): String = listOfNotNull(
        since(now - info.since, texts),
        texts.get(R.string.delivery_handed_on).takeIf { info.handedOn },
        expiresIn(info.expiresAt - now, texts),
    ).joinToString(" · ")
}
