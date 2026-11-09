package eu.threedns.meshup.networks

import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.share.ChatFixtures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Schreibrechte in Netz-Chats (Bridge-Link 1.25, readonly.v1, NetWriteAccess): Übernahme aus NetChat (dreiwertig, Rolle und
 * Stufen nur bei readOnly), Entscheidung Hinweis bzw. Eingabe samt Text (nur Admins, Admins und Moderatoren, Stufen, nicht
 * erlaubt) und das Verhalten mit einer älteren Bridge ohne readOnly (wie community.v1: announce und selfAdmin).
 */
class NetWriteAccessTest {
    private val group = ChatFixtures.netGroup("g", 0, "G").conversation
    private val chat = Payload.NetChat(chatId = "!g:bridge", network = "matrix", kind = "group")

    @Test
    fun copiesWhatTheBridgeSays() {
        val ro = NetWriteAccess.copyFrom(group, chat.copy(readOnly = true, sendRole = "moderator", sendLevel = 50, ownLevel = 0))
        assertEquals(true, ro.netReadOnly)
        assertEquals("moderator", ro.netSendRole)
        assertEquals(50, ro.netSendLevel)
        assertEquals(0, ro.netOwnLevel)
        // NetChat ist der ganze Stand: ohne Angabe (ältere Bridge) wieder alles null.
        val old = NetWriteAccess.copyFrom(ro, chat)
        assertNull(old.netReadOnly)
        assertNull(old.netSendRole)
        assertNull(old.netSendLevel)
        assertNull(old.netOwnLevel)
        // Rolle und Stufen nur bei readOnly true, die Stufen nur zusammen, unbekannte Rollen fallen weg.
        val free = NetWriteAccess.copyFrom(group, chat.copy(readOnly = false, sendRole = "admin", sendLevel = 50, ownLevel = 0))
        assertEquals(false, free.netReadOnly)
        assertNull(free.netSendRole)
        assertNull(free.netSendLevel)
        val half = NetWriteAccess.copyFrom(group, chat.copy(readOnly = true, sendRole = "owner", sendLevel = 50))
        assertNull(half.netSendRole)
        assertNull(half.netSendLevel)
        assertNull(half.netOwnLevel)
    }

    @Test
    fun noticeFollowsReadOnly() {
        val n = NetWriteAccess.Notice.AdminsOnly
        assertNull("darf schreiben", NetWriteAccess.notice(group.copy(netReadOnly = false)))
        assertNull("auch wenn announce gesetzt ist – readOnly gilt", NetWriteAccess.notice(group.copy(netReadOnly = false, netAnnounce = true)))
        assertEquals(n, NetWriteAccess.notice(group.copy(netReadOnly = true, netSendRole = "admin")))
        assertEquals(NetWriteAccess.Notice.AdminsAndModerators, NetWriteAccess.notice(group.copy(netReadOnly = true, netSendRole = "moderator", netSendLevel = 50, netOwnLevel = 0)))
        assertEquals(NetWriteAccess.Notice.Level(75, 25), NetWriteAccess.notice(group.copy(netReadOnly = true, netSendLevel = 75, netOwnLevel = 25)))
        assertEquals(NetWriteAccess.Notice.Level(0, -1), NetWriteAccess.notice(group.copy(netReadOnly = true, netSendLevel = 0, netOwnLevel = -1)))
        assertEquals(NetWriteAccess.Notice.NotAllowed, NetWriteAccess.notice(group.copy(netReadOnly = true)))
        // Ohne Rolle, aber „nur Admins senden“ laut community.v1: der bisherige Text.
        assertEquals(n, NetWriteAccess.notice(group.copy(netReadOnly = true, netAnnounce = true)))
        assertEquals(NetWriteAccess.Notice.NotAllowed, NetWriteAccess.notice(group.copy(netReadOnly = true, netAnnounce = true, netSelfAdmin = true)))
        // Einzelchats auch (Matrix: stummgeschaltet), Communitys und andere Chats nie.
        val dm = group.copy(peerKey = "x:bbbbbbbb:matrix:@bob", netKind = "dm")
        assertEquals(NetWriteAccess.Notice.NotAllowed, NetWriteAccess.notice(dm.copy(netReadOnly = true)))
        assertNull(NetWriteAccess.notice(group.copy(netKind = NetCommunity.KIND_SPACE, netReadOnly = true)))
        assertNull(NetWriteAccess.notice(group.copy(type = ConversationType.GROUP, netReadOnly = true)))
        assertNull(NetWriteAccess.notice(null))
        assertTrue(NetWriteAccess.readOnly(group.copy(netReadOnly = true)))
        assertFalse(NetWriteAccess.readOnly(group.copy(netReadOnly = false)))
    }

    @Test
    fun olderBridgeKeepsTheCommunityRule() {
        // readOnly null (Bridge vor 1.25): wie bisher „Nur Admins können Nachrichten senden“ bei announce ohne Admin.
        assertNull(NetWriteAccess.notice(group))
        assertEquals(NetWriteAccess.Notice.AdminsOnly, NetWriteAccess.notice(group.copy(netAnnounce = true)))
        assertNull(NetWriteAccess.notice(group.copy(netAnnounce = true, netSelfAdmin = true)))
        assertEquals("jede Ankündigungsgruppe", NetWriteAccess.Notice.AdminsOnly, NetWriteAccess.notice(group.copy(netDefaultSub = true)))
        assertNull("Einzelchats nie", NetWriteAccess.notice(group.copy(peerKey = "x:bbbbbbbb:whatsapp:lid-1", netAnnounce = true)))
    }

    @Test
    fun payloadRoundTripAndOldBytes() {
        val full = chat.copy(readOnly = true, sendRole = "admin", sendLevel = 100, ownLevel = -5)
        assertEquals(full, Codec.decodePayload(Codec.encodePayload(full)))
        // Ohne die neuen Felder dieselben Bytes wie vorher (null fehlt) – ältere Apps lesen den Rest unverändert.
        val bytes = String(Codec.encodePayload(chat), Charsets.ISO_8859_1)
        for (name in listOf("readOnly", "sendRole", "sendLevel", "ownLevel")) assertFalse(name, bytes.contains(name))
        val withFalse = String(Codec.encodePayload(chat.copy(readOnly = false)), Charsets.ISO_8859_1)
        assertTrue("false ist eine Angabe", withFalse.contains("readOnly"))
    }

    /**
     * Bridge-Link 1.28 (threadreplies.v1): In der Ankündigungsgruppe dürfen Mitglieder im Thread antworten – dort die Eingabe, in
     * der Haupt-Timeline der Hinweis. Nur zusammen mit readOnly true; NetChat ist der ganze Stand.
     */
    @Test
    fun threadRepliesOpenTheInputOnlyInThreads() {
        val cag = NetWriteAccess.copyFrom(group, chat.copy(network = "whatsapp", readOnly = true, sendRole = "admin", threadReplies = true))
        assertTrue(cag.netThreadReplies)
        assertTrue(NetWriteAccess.threadReplies(cag))
        assertEquals(NetWriteAccess.Notice.AdminsOnly, NetWriteAccess.notice(cag))
        assertTrue(NetWriteAccess.readOnly(cag))
        assertNull("im Thread die Eingabe", NetWriteAccess.notice(cag, inThread = true))
        assertFalse(NetWriteAccess.readOnly(cag, inThread = true))
        // Ohne threadReplies bleibt es auch im Thread beim Hinweis.
        val plain = NetWriteAccess.copyFrom(group, chat.copy(readOnly = true, sendRole = "admin"))
        assertFalse(plain.netThreadReplies)
        assertEquals(NetWriteAccess.Notice.AdminsOnly, NetWriteAccess.notice(plain, inThread = true))
        // threadReplies ohne readOnly true zählt nicht (die Bridge schickt es nur zusammen).
        assertFalse(NetWriteAccess.copyFrom(group, chat.copy(readOnly = false, threadReplies = true)).netThreadReplies)
        assertFalse(NetWriteAccess.copyFrom(group, chat.copy(threadReplies = true)).netThreadReplies)
        assertFalse(NetWriteAccess.threadReplies(group.copy(netReadOnly = false, netThreadReplies = true)))
        // Neuer Stand ohne threadReplies: wieder aus.
        assertFalse(NetWriteAccess.copyFrom(cag, chat.copy(readOnly = true, sendRole = "admin")).netThreadReplies)
        // Rundreise durch CBOR.
        val back = Codec.decodePayload(Codec.encodePayload(chat.copy(readOnly = true, threadReplies = true))) as Payload.NetChat
        assertTrue(back.threadReplies)
        assertFalse((Codec.decodePayload(Codec.encodePayload(chat)) as Payload.NetChat).threadReplies)
    }
}
