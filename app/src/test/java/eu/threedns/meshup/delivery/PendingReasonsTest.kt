package eu.threedns.meshup.delivery

import eu.threedns.meshup.data.ResourceTexts
import eu.threedns.meshup.data.db.PendingEnvelopeRow
import eu.threedns.meshup.mesh.TransportKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Warum eine eigene Nachricht noch unterwegs ist: Ableitung, Zeitangaben, Ablauf und die Texte in beiden Sprachen. */
class PendingReasonsTest {
    private val online = OwnLink(internet = true, nodes = NodeState.CONNECTED)
    private val de = ResourceTexts.german("strings_delivery.xml")
    private val en = ResourceTexts.english("strings_delivery.xml")

    private val minute = 60_000L
    private val hour = 60 * minute
    private val day = 24 * hour

    @Test
    fun connectedGoesBeforeEverythingElse() {
        for (kind in TransportKind.entries) {
            assertEquals(PendingReason.Connected(kind), PendingReasons.of(online, RecipientLink(connectedVia = kind)))
            // Auch ohne Internet: Ein Gerät in der Nähe ist direkt verbunden.
            assertEquals(PendingReason.Connected(kind), PendingReasons.of(OwnLink(false, NodeState.OFF), RecipientLink(connectedVia = kind, wakeable = true)))
        }
    }

    @Test
    fun withoutInternetOrMeshNodeOnlyDevicesNearbyHelp() {
        val wakeable = RecipientLink(wakeable = true, lastWakeAt = 1000)
        assertEquals(PendingReason.NoInternet, PendingReasons.of(OwnLink(false, NodeState.CONNECTED), wakeable))
        assertEquals(PendingReason.NoInternet, PendingReasons.of(OwnLink(false, NodeState.OFF), wakeable))
        assertEquals(PendingReason.NodesOff, PendingReasons.of(OwnLink(true, NodeState.OFF), wakeable))
        assertEquals(PendingReason.NodeUnreachable, PendingReasons.of(OwnLink(true, NodeState.UNREACHABLE), wakeable))
        assertEquals(PendingReason.NodeConnecting, PendingReasons.of(OwnLink(true, NodeState.CONNECTING), wakeable))
    }

    @Test
    fun pushDecidesWhenOnline() {
        assertEquals(PendingReason.NotWakeable, PendingReasons.of(online, RecipientLink()))
        assertEquals(PendingReason.NotWakeable, PendingReasons.of(online, RecipientLink(wakeable = false, lastWakeAt = 5)))
        assertEquals(PendingReason.Waking, PendingReasons.of(online, RecipientLink(wakeable = true)))
        assertEquals(PendingReason.Woken(1234), PendingReasons.of(online, RecipientLink(wakeable = true, lastWakeAt = 1234)))
    }

    @Test
    fun bestReasonOfSeveralDevices() {
        // Mehrgeräte: je Gerät ein Grund, das Konto zeigt den aussichtsreichsten.
        assertEquals(
            PendingReason.Connected(TransportKind.BLUETOOTH),
            PendingReason.best(listOf(PendingReason.NotWakeable, PendingReason.Connected(TransportKind.BLUETOOTH), PendingReason.Woken(3))),
        )
        assertEquals(PendingReason.Woken(3), PendingReason.best(listOf(PendingReason.NotWakeable, PendingReason.Woken(3), PendingReason.Waking)))
        assertEquals(PendingReason.NotWakeable, PendingReason.best(listOf(PendingReason.NoInternet, PendingReason.NotWakeable, PendingReason.Expired)))
        assertNull(PendingReason.best(emptyList()))
    }

    @Test
    fun keysForTheComputer() {
        // Dieselben Namen kennt desktop/src/renderer/delivery.js (REASONS); neue Gründe zeigt der Computer mit dem Text des Handys.
        val all = listOf(
            PendingReason.Connected(TransportKind.LAN), PendingReason.InMailbox, PendingReason.Woken(1), PendingReason.Waking, PendingReason.NodeConnecting,
            PendingReason.NotWakeable, PendingReason.NodeUnreachable, PendingReason.NodesOff, PendingReason.NoInternet, PendingReason.Expired,
        )
        assertEquals(
            listOf("connected", "mailbox", "woken", "waking", "nodeConnecting", "notWakeable", "nodeUnreachable", "nodesOff", "noInternet", "expired"),
            all.map { PendingReason.key(it) },
        )
    }

    @Test
    fun inTheMailboxComesRightAfterConnected() {
        // Mehrgeräte: Liegt der Umschlag an ein Gerät im Postfach, ist das aussichtsreicher als ein Weckruf ins Leere.
        assertEquals(PendingReason.InMailbox, PendingReason.best(listOf(PendingReason.Woken(3), PendingReason.InMailbox, PendingReason.NotWakeable)))
        assertEquals(
            PendingReason.Connected(TransportKind.RELAY),
            PendingReason.best(listOf(PendingReason.InMailbox, PendingReason.Connected(TransportKind.RELAY))),
        )
        val now = 10 * day
        assertEquals(
            "Im Postfach des Mesh-Nodes von Ben abgelegt – kommt an, sobald sich das Handy dort meldet",
            DeliveryTexts.reason(PendingReason.InMailbox, "Ben", now, de),
        )
        assertEquals(
            "Left in the mesh node mailbox of Ben – arrives as soon as the phone checks in",
            DeliveryTexts.reason(PendingReason.InMailbox, "Ben", now, en),
        )
    }

    @Test
    fun pendingIsGroupedByChat() {
        val rows = listOf(
            row("m1", "ben", "ben", created = 300, expires = 900),
            row("m2", "ben", "ben", created = 100, expires = 700),
            row("g1", "group", "carl", created = 200, expires = 800),
            row("g1", "group", "dora", created = 200, expires = 800, transmitted = true),
            row("g2", "group", "carl", created = 250, expires = 850),
        )
        val chats = PendingReasons.byChat(rows)
        assertEquals(listOf("ben", "group"), chats.map { it.conversationId })
        val ben = chats[0]
        assertEquals(2, ben.messages)
        assertEquals(100, ben.oldest)
        assertEquals(700, ben.expiresAt)
        assertEquals(listOf("ben"), ben.recipients)
        val group = chats[1]
        assertEquals(2, group.messages)
        assertEquals(200, group.oldest)
        assertEquals(listOf("carl", "dora"), group.recipients)
        // Eine Gruppennachricht, die zwei noch fehlt, zählt einmal.
        assertEquals(4, PendingReasons.messageCount(rows))
        assertEquals(0, PendingReasons.messageCount(emptyList()))
    }

    @Test
    fun elapsedTimeIsRoundedDown() {
        assertEquals(Span.Now, Span.elapsed(0))
        assertEquals(Span.Now, Span.elapsed(59_999))
        // Uhren gehen nicht überall gleich: knapp in der Zukunft heißt „gerade eben“.
        assertEquals(Span.Now, Span.elapsed(-5_000))
        assertEquals(Span.Minutes(1), Span.elapsed(minute))
        assertEquals(Span.Minutes(59), Span.elapsed(hour - 1))
        assertEquals(Span.Hours(1), Span.elapsed(hour))
        assertEquals(Span.Hours(23), Span.elapsed(day - 1))
        assertEquals(Span.Days(1), Span.elapsed(day))
        assertEquals(Span.Days(13), Span.elapsed(14 * day - 1))
    }

    @Test
    fun remainingTimeIsRoundedUp() {
        // Frisch gesendet: „läuft in 14 Tagen ab“, nicht in 13.
        assertEquals(Span.Days(14), Span.remaining(14 * day - 5 * minute))
        assertEquals(Span.Days(1), Span.remaining(day))
        assertEquals(Span.Days(2), Span.remaining(day + 1))
        // Knapp unter einem Tag: aufgerundet ein Tag (nicht „24 Std.“).
        assertEquals(Span.Days(1), Span.remaining(day - 1))
        assertEquals(Span.Hours(23), Span.remaining(23 * hour))
        assertEquals(Span.Hours(1), Span.remaining(59 * minute + 30_000))
        assertEquals(Span.Hours(2), Span.remaining(hour + 1))
        assertEquals(Span.Minutes(59), Span.remaining(59 * minute))
        assertEquals(Span.Minutes(1), Span.remaining(1))
        assertEquals(Span.Minutes(1), Span.remaining(0))
    }

    @Test
    fun germanReasons() {
        val now = 10 * day
        assertEquals("Verbunden über WLAN – wird gerade zugestellt", DeliveryTexts.reason(PendingReason.Connected(TransportKind.LAN), "Ben", now, de))
        assertEquals("Verbunden über Bluetooth – wird gerade zugestellt", DeliveryTexts.reason(PendingReason.Connected(TransportKind.BLUETOOTH), "Ben", now, de))
        assertEquals("Verbunden über Mesh-Node – wird gerade zugestellt", DeliveryTexts.reason(PendingReason.Connected(TransportKind.RELAY), "Ben", now, de))
        assertEquals("Verbunden über feste Adresse – wird gerade zugestellt", DeliveryTexts.reason(PendingReason.Connected(TransportKind.DIRECT), "Ben", now, de))
        assertEquals(
            "Ben wurde vor 3 Min. per Push geweckt – kommt an, sobald sich das Handy meldet",
            DeliveryTexts.reason(PendingReason.Woken(now - 3 * minute - 10_000), "Ben", now, de),
        )
        assertEquals(
            "Ben wurde gerade eben per Push geweckt – kommt an, sobald sich das Handy meldet",
            DeliveryTexts.reason(PendingReason.Woken(now - 20_000), "Ben", now, de),
        )
        assertEquals("Ben wird per Push geweckt – kommt an, sobald sich das Handy meldet", DeliveryTexts.reason(PendingReason.Waking, "Ben", now, de))
        assertEquals(
            "Ben ist nicht per Push weckbar – kommt an, sobald Ben MeshUp öffnet oder ein anderes Gerät sie mitbringt",
            DeliveryTexts.reason(PendingReason.NotWakeable, "Ben", now, de),
        )
        assertEquals("Kein Internet – wartet auf ein Gerät in der Nähe", DeliveryTexts.reason(PendingReason.NoInternet, "Ben", now, de))
        assertEquals("Mesh-Nodes ausgeschaltet – wartet auf ein Gerät in der Nähe", DeliveryTexts.reason(PendingReason.NodesOff, "Ben", now, de))
        assertEquals("Mesh-Node nicht erreichbar – wartet auf ein Gerät in der Nähe", DeliveryTexts.reason(PendingReason.NodeUnreachable, "Ben", now, de))
        assertEquals(
            "Verbindet sich mit dem Mesh-Node – bis dahin nur über Geräte in der Nähe",
            DeliveryTexts.reason(PendingReason.NodeConnecting, "Ben", now, de),
        )
        assertEquals("Abgelaufen – nicht angekommen. Du kannst sie erneut senden.", DeliveryTexts.reason(PendingReason.Expired, "Ben", now, de))
    }

    @Test
    fun englishReasons() {
        val now = 10 * day
        assertEquals("Connected via Wi-Fi – being delivered right now", DeliveryTexts.reason(PendingReason.Connected(TransportKind.LAN), "Ben", now, en))
        assertEquals(
            "Ben was woken by push 2 h ago – arrives as soon as the phone responds",
            DeliveryTexts.reason(PendingReason.Woken(now - 2 * hour), "Ben", now, en),
        )
        assertEquals("Waking Ben by push – arrives as soon as the phone responds", DeliveryTexts.reason(PendingReason.Waking, "Ben", now, en))
        assertEquals(
            "Ben can't be woken by push – arrives as soon as Ben opens MeshUp or another device brings it along",
            DeliveryTexts.reason(PendingReason.NotWakeable, "Ben", now, en),
        )
        assertEquals("No internet – waiting for a device nearby", DeliveryTexts.reason(PendingReason.NoInternet, "Ben", now, en))
        assertEquals("Expired – didn't arrive. You can send it again.", DeliveryTexts.reason(PendingReason.Expired, "Ben", now, en))
    }

    @Test
    fun agesAndExpiryInBothLanguages() {
        assertEquals("gerade eben", DeliveryTexts.ago(30_000, de))
        assertEquals("vor 1 Min.", DeliveryTexts.ago(minute, de))
        assertEquals("vor 5 Std.", DeliveryTexts.ago(5 * hour, de))
        assertEquals("vor 1 Tag", DeliveryTexts.ago(day, de))
        assertEquals("vor 3 Tagen", DeliveryTexts.ago(3 * day, de))
        assertEquals("3 days ago", DeliveryTexts.ago(3 * day, en))
        assertEquals("1 day ago", DeliveryTexts.ago(day, en))
        assertEquals("just now", DeliveryTexts.ago(0, en))

        assertEquals("gerade gesendet", DeliveryTexts.since(10_000, de))
        assertEquals("seit 5 Min.", DeliveryTexts.since(5 * minute, de))
        assertEquals("seit 2 Std.", DeliveryTexts.since(2 * hour, de))
        assertEquals("seit 1 Tag", DeliveryTexts.since(day + hour, de))
        assertEquals("seit 2 Tagen", DeliveryTexts.since(2 * day, de))
        assertEquals("for 2 days", DeliveryTexts.since(2 * day, en))

        assertEquals("läuft in 14 Tagen ab", DeliveryTexts.expiresIn(14 * day - minute, de))
        assertEquals("läuft in 1 Tag ab", DeliveryTexts.expiresIn(day, de))
        assertEquals("läuft in 3 Std. ab", DeliveryTexts.expiresIn(3 * hour, de))
        assertEquals("läuft in 1 Min. ab", DeliveryTexts.expiresIn(5_000, de))
        assertEquals("expires in 14 days", DeliveryTexts.expiresIn(14 * day - minute, en))
        assertNull(DeliveryTexts.expiresIn(0, de))
        assertNull(DeliveryTexts.expiresIn(-1, en))
    }

    @Test
    fun detailsLine() {
        val now = 20 * day
        val info = PendingInfo(PendingReason.NotWakeable, since = now - 5 * minute, expiresAt = now + 14 * day - 5 * minute)
        assertEquals("seit 5 Min. · läuft in 14 Tagen ab", DeliveryTexts.details(info, now, de))
        assertEquals(
            "seit 5 Min. · an andere Geräte mitgegeben · läuft in 14 Tagen ab",
            DeliveryTexts.details(info.copy(handedOn = true), now, de),
        )
        assertEquals("for 5 min · handed to other devices · expires in 14 days", DeliveryTexts.details(info.copy(handedOn = true), now, en))
        // Schon abgelaufen: ohne „läuft … ab“.
        assertEquals("seit 15 Tagen", DeliveryTexts.details(info.copy(since = now - 15 * day, expiresAt = now - day), now, de))
    }

    @Test
    fun germanTextsUseRealUmlautsAndNoChatForwarding() {
        // „Weiterleiten“ heißt in der App das Weiterleiten an einen anderen Chat – das Mesh „reicht weiter“.
        de.strings.forEach { (name, text) ->
            assertTrue("$name: $text", !Regex("""\b(fuer|ueber|Geraet|Naehe|laeuft)\b""").containsMatchIn(text))
            assertTrue("$name: $text", !text.contains("weiterleiten", ignoreCase = true) || text.contains("Mesh-Weiterleitung"))
        }
        assertTrue(de.strings.getValue("delivery_info_others_text").contains("reicht sie weiter"))
    }

    private fun row(message: String, chat: String, recipient: String, created: Long, expires: Long, transmitted: Boolean = false) =
        PendingEnvelopeRow(message, chat, recipient, created, expires, transmitted)
}
