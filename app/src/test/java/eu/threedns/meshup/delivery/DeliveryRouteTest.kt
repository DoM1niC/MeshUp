package eu.threedns.meshup.delivery

import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.ResourceTexts
import eu.threedns.meshup.mesh.EnvelopeArrival
import eu.threedns.meshup.mesh.TransportKind
import eu.threedns.meshup.mesh.protocol.Payload
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Zustellweg: Ableitung (Empfänger vor Absender), Stationen, Wege, Texte in beiden Sprachen, Sammeln der Meldungen. */
class DeliveryRouteTest {
    private val de = ResourceTexts.german("strings_delivery.xml")
    private val en = ResourceTexts.english("strings_delivery.xml")

    @Test
    fun pathsFromTransports() {
        assertEquals(DeliveryPath.WIFI, DeliveryPath.of(TransportKind.LAN))
        assertEquals(DeliveryPath.BLUETOOTH, DeliveryPath.of(TransportKind.BLUETOOTH))
        assertEquals(DeliveryPath.MESH_NODE, DeliveryPath.of(TransportKind.RELAY))
        assertEquals(DeliveryPath.ADDRESS, DeliveryPath.of(TransportKind.DIRECT))
        TransportKind.entries.forEach { assertTrue(DeliveryPath.isTransport(DeliveryPath.of(it))) }
        assertTrue(!DeliveryPath.isTransport(DeliveryPath.UNKNOWN))
        assertTrue(!DeliveryPath.isTransport(DeliveryPath.RELAYED))
        assertEquals(listOf("wifi", "bluetooth", "node", "address", "relayed"), listOf(1, 2, 3, 4, 9).map { DeliveryPath.key(it) })
        assertNull(DeliveryPath.key(0))
    }

    @Test
    fun ownKnowledgeWithoutReport() {
        assertNull(DeliveryRoute.of(sentPath = 0, routeVia = 0, routeStations = -1))
        assertEquals(DeliveryRoute.Direct(DeliveryPath.WIFI), DeliveryRoute.of(DeliveryPath.WIFI, 0, -1))
        assertEquals(DeliveryRoute.Direct(DeliveryPath.BLUETOOTH), DeliveryRoute.of(DeliveryPath.BLUETOOTH, 0, -1))
        assertEquals(DeliveryRoute.Direct(DeliveryPath.MESH_NODE), DeliveryRoute.of(DeliveryPath.MESH_NODE, 0, -1))
        // Nur anderen Geräten mitgegeben, ältere Gegenseite meldet nichts: weitergereicht, Zahl unbekannt.
        assertEquals(DeliveryRoute.Relayed(), DeliveryRoute.of(DeliveryPath.RELAYED, 0, -1))
    }

    @Test
    fun recipientReportWins() {
        // Wir hatten direkt übergeben, er hatte ihn aber vorher schon über zwei Geräte bekommen.
        assertEquals(DeliveryRoute.Relayed(2, DeliveryPath.BLUETOOTH), DeliveryRoute.of(DeliveryPath.WIFI, DeliveryPath.BLUETOOTH, 2))
        assertEquals(DeliveryRoute.Relayed(1, DeliveryPath.MESH_NODE), DeliveryRoute.of(DeliveryPath.RELAYED, DeliveryPath.MESH_NODE, 1))
        // Startwert unbekannt (vor dem Update versiegelt): Zahl offen, letzte Strecke bleibt.
        assertEquals(DeliveryRoute.Relayed(null, DeliveryPath.WIFI), DeliveryRoute.of(0, DeliveryPath.WIFI, -1))
        // Unstimmig (0 Stationen trotz Weiterreichen): Zahl offen statt „0 Stationen“.
        assertEquals(DeliveryRoute.Relayed(null, DeliveryPath.WIFI), DeliveryRoute.of(DeliveryPath.RELAYED, DeliveryPath.WIFI, 0))
        // Unbekannter Weg in einer Meldung (künftige Version) zählt nicht als Meldung.
        assertEquals(DeliveryRoute.Direct(DeliveryPath.WIFI), DeliveryRoute.of(DeliveryPath.WIFI, 7, 3))
    }

    @Test
    fun mailboxRoute() {
        assertEquals("mailbox", DeliveryPath.key(DeliveryPath.MAILBOX))
        assertTrue(!DeliveryPath.isTransport(DeliveryPath.MAILBOX))
        // Abgelegt (✓), noch nichts gemeldet: im Postfach.
        assertEquals(DeliveryRoute.Mailbox, DeliveryRoute.of(DeliveryPath.MAILBOX, 0, -1))
        // Der Empfänger meldet: aus dem Postfach abgeholt – auch wenn wir es später noch direkt übergeben hatten.
        assertEquals(DeliveryRoute.Mailbox, DeliveryRoute.of(DeliveryPath.WIFI, DeliveryPath.MAILBOX, -1))
        // Kam doch direkt bzw. weitergereicht an: das gilt.
        assertEquals(DeliveryRoute.Direct(DeliveryPath.MESH_NODE), DeliveryRoute.of(DeliveryPath.MESH_NODE, 0, -1))
        assertEquals(DeliveryRoute.Relayed(1, DeliveryPath.BLUETOOTH), DeliveryRoute.of(DeliveryPath.MAILBOX, DeliveryPath.BLUETOOTH, 1))
        assertEquals("im Postfach des Mesh-Nodes abgelegt", RouteTexts.route(DeliveryRoute.Mailbox, de))
        assertEquals("left in the mesh node's mailbox", RouteTexts.route(DeliveryRoute.Mailbox, en))
    }

    @Test
    fun mailboxArrivalsReportTheirAck() {
        val scope = TestScope()
        val sent = mutableListOf<Pair<String, Payload.Route>>()
        val reports = RouteReports(scope, batchMs = 1_000) { sender, report -> sent += sender to report }
        val id = ByteArray(16) { 4 }
        val ack = ByteArray(32) { 5 }
        reports.report("ben", EnvelopeArrival(id.toHex(), TransportKind.RELAY, fromSender = false, hops = 3, mailbox = true, ack = ack))
        reports.report("ben", EnvelopeArrival(ByteArray(16) { 6 }.toHex(), TransportKind.RELAY, fromSender = false, hops = 1))
        scope.advanceTimeBy(1_001)
        scope.runCurrent()
        val entries = sent.single().second.entries
        assertEquals(DeliveryPath.MAILBOX, entries[0].via)
        assertArrayEquals(ack, entries[0].ack)
        // Über den Mesh-Node weitergereicht: keine Quittung (die läuft dort über DONE).
        assertEquals(DeliveryPath.MESH_NODE, entries[1].via)
        assertNull(entries[1].ack)
    }

    @Test
    fun stationsSubtractTheRandomStart() {
        assertEquals(2, DeliveryRoute.stations(reportedHops = 5, startHops = 3))
        assertEquals(0, DeliveryRoute.stations(3, 3))
        assertEquals(-1, DeliveryRoute.stations(2, 3))
        assertEquals(-1, DeliveryRoute.stations(-1, 0))
        assertEquals(-1, DeliveryRoute.stations(4, -1))
    }

    @Test
    fun germanTexts() {
        assertEquals("über WLAN", RouteTexts.route(DeliveryRoute.Direct(DeliveryPath.WIFI), de))
        assertEquals("über Bluetooth", RouteTexts.route(DeliveryRoute.Direct(DeliveryPath.BLUETOOTH), de))
        assertEquals("über Mesh-Node (Internet)", RouteTexts.route(DeliveryRoute.Direct(DeliveryPath.MESH_NODE), de))
        assertEquals("über feste Adresse", RouteTexts.route(DeliveryRoute.Direct(DeliveryPath.ADDRESS), de))
        assertEquals("über andere Geräte weitergereicht", RouteTexts.route(DeliveryRoute.Relayed(), de))
        assertEquals("über andere Geräte weitergereicht (1 Station)", RouteTexts.route(DeliveryRoute.Relayed(1), de))
        assertEquals(
            "über andere Geräte weitergereicht (2 Stationen), zuletzt über Bluetooth",
            RouteTexts.route(DeliveryRoute.Relayed(2, DeliveryPath.BLUETOOTH), de),
        )
        assertEquals("über andere Geräte weitergereicht, zuletzt über WLAN", RouteTexts.route(DeliveryRoute.Relayed(null, DeliveryPath.WIFI), de))
    }

    @Test
    fun englishTexts() {
        assertEquals("via Wi-Fi", RouteTexts.route(DeliveryRoute.Direct(DeliveryPath.WIFI), en))
        assertEquals("via mesh node (internet)", RouteTexts.route(DeliveryRoute.Direct(DeliveryPath.MESH_NODE), en))
        assertEquals(
            "passed on via other devices (3 stops), last via Bluetooth",
            RouteTexts.route(DeliveryRoute.Relayed(3, DeliveryPath.BLUETOOTH), en),
        )
        assertEquals("passed on via other devices (1 stop)", RouteTexts.route(DeliveryRoute.Relayed(1), en))
    }

    @Test
    fun reportsAreBatchedPerSenderAndOnlyForRelayedEnvelopes() {
        val scope = TestScope()
        val sent = mutableListOf<Pair<String, Payload.Route>>()
        val reports = RouteReports(scope, batchMs = 3_000) { sender, report -> sent += sender to report }
        val id1 = ByteArray(16) { 1 }
        val id2 = ByteArray(16) { 2 }
        val id3 = ByteArray(16) { 3 }
        reports.report("ben", EnvelopeArrival(id1.toHex(), TransportKind.BLUETOOTH, fromSender = false, hops = 4))
        reports.report("ben", EnvelopeArrival(id2.toHex(), TransportKind.LAN, fromSender = false, hops = 2))
        // Direkt vom Absender: der weiß den Weg selbst.
        reports.report("ben", EnvelopeArrival(id3.toHex(), TransportKind.LAN, fromSender = true, hops = 1))
        reports.report("carl", EnvelopeArrival(id3.toHex(), TransportKind.RELAY, fromSender = false, hops = 3))
        scope.advanceTimeBy(2_999)
        scope.runCurrent()
        assertTrue(sent.isEmpty())
        scope.advanceTimeBy(2)
        scope.runCurrent()
        assertEquals(listOf("ben", "carl"), sent.map { it.first }.sorted())
        val ben = sent.first { it.first == "ben" }.second.entries
        assertEquals(2, ben.size)
        assertArrayEquals(id1, ben[0].envelope)
        assertEquals(DeliveryPath.BLUETOOTH, ben[0].via)
        assertEquals(4, ben[0].hops)
        assertEquals(DeliveryPath.WIFI, ben[1].via)
        assertEquals(DeliveryPath.MESH_NODE, sent.first { it.first == "carl" }.second.entries.single().via)
        // Danach beginnt ein neuer Stapel.
        reports.report("ben", EnvelopeArrival(id2.toHex(), TransportKind.LAN, fromSender = false, hops = 2))
        scope.advanceTimeBy(3_001)
        scope.runCurrent()
        assertEquals(3, sent.size)
    }
}
