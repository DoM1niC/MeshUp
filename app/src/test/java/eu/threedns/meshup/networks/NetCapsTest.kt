package eu.threedns.meshup.networks

import eu.threedns.meshup.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Fähigkeiten mehrerer Netze (WhatsApp und Snapchat über die Bridge): Was die RoomFeatures nicht nennen, kann das Netz
 * nicht (bridgev2 lässt Stufe 0 und false weg); ganz ohne Angabe gilt, was MeshUp kann. Dazu Netz-Fähigkeiten aus dem
 * NetHello und was der Computer davon bekommt.
 */
class NetCapsTest {

    /** Auszug aus den RoomFeatures von mautrix-whatsapp (capabilities.go), wie die Bridge sie als NetChat.caps schickt. */
    private val whatsapp = """
        {"id":"fi.mau.whatsapp.capabilities.2025_01_10","formatting":{"bold":2},
         "file":{"m.image":{"mime_types":{"image/jpeg":2,"image/png":1},"caption":2},
                 "m.video":{"mime_types":{"video/mp4":2}},"m.audio":{"mime_types":{"audio/mpeg":2}},
                 "org.matrix.msc3245.voice":{"mime_types":{"audio/ogg; codecs=opus":2,"audio/ogg":0}},
                 "m.file":{"mime_types":{"*/*":2}},"m.sticker":{"mime_types":{"image/webp":2}}},
         "max_text_length":65536,"location_message":2,"poll":2,"poll_end":0,"poll_max_options":12,"poll_option_max_length":100,
         "reply":2,"edit":2,"edit_max_age":900,"delete":2,"delete_max_age":172800,"reaction":2,"reaction_count":1,
         "read_receipts":true,"typing_notifications":true,"delete_chat":true}
    """.trimIndent()

    /** So meldet eine Snapchat-Bridge ihre Chats: Text, Antworten, Reaktionen, Löschen, Lesen, Tippen – sonst nichts. */
    private val snapchat = """{"id":"eu.threedns.meshup.snapchat.v1","reply":2,"delete":2,"reaction":2,"read_receipts":true,"typing_notifications":true}"""

    @Test
    fun whatsappCanEverything() {
        val c = NetCaps.parse(whatsapp)
        assertTrue(c.edit && c.delete && c.reply && c.reaction && c.location && c.poll && c.typing && c.readReceipts)
        assertEquals(900_000L, c.editMaxAgeMs)
        assertEquals(172_800_000L, c.deleteMaxAgeMs)
        assertTrue(c.images && c.videos && c.audio && c.voice && c.documents && c.visualMedia && c.anyFile)
        assertTrue(c.canSendFile(NetCaps.FILE_STICKER))
        assertFalse("GIF nicht genannt", c.canSendFile(NetCaps.FILE_GIF))
        assertTrue(NetCaps.cards(rich = true, networkCaps = null, chat = c))
    }

    @Test
    fun snapchatIsTextOnly() {
        val c = NetCaps.parse(snapchat)
        assertTrue(c.reply && c.reaction && c.delete && c.typing && c.readReceipts)
        assertFalse("Bearbeiten fehlt = geht nicht", c.edit)
        assertFalse(c.poll)
        assertFalse(c.location)
        assertFalse(c.images || c.videos || c.audio || c.voice || c.documents || c.visualMedia || c.anyFile)
        // Ohne Frist: Löschen jederzeit, Bearbeiten nie.
        assertEquals(0L, c.deleteMaxAgeMs)
        assertTrue(c.canDelete(0, 365L * 86_400_000))
        assertFalse(c.canEdit(1_000, 1_000))
        // Karten auch dann nicht, wenn die Bridge rich.v1 nennt: Das Netz nimmt nichts außer Text.
        assertFalse(NetCaps.cards(rich = true, networkCaps = null, chat = c))
    }

    @Test
    fun withoutCapabilitiesMeshUpDefaults() {
        for (text in listOf(null, "", "kein json", "{}", "[]")) {
            val c = NetCaps.parse(text)
            assertEquals(text.toString(), NetCaps.DEFAULT, c)
            assertTrue(c.edit && c.poll && c.location && c.anyFile && c.voice)
            assertNull(c.files)
        }
    }

    @Test
    fun fileTypesNeedASupportedMime() {
        // Nur abgelehnte bzw. verworfene Dateitypen (≤ 0) zählen nicht; „file“ kaputt = keine Anhänge.
        val c = NetCaps.parse("""{"reply":2,"file":{"m.image":{"mime_types":{"image/png":0,"image/gif":-1}},"m.video":{"mime_types":{"video/mp4":1}},"m.file":"kaputt"}}""")
        assertFalse(c.images)
        assertTrue(c.videos && c.visualMedia)
        assertFalse(c.documents)
        // Sprachnachrichten gehen auch als Audio.
        assertTrue(NetCaps.parse("""{"file":{"m.audio":{"mime_types":{"audio/mpeg":2}}}}""").voice)
        assertFalse(NetCaps.parse("""{"file":{"m.audio":{"mime_types":{"audio/mpeg":2}}}}""").documents)
    }

    @Test
    fun networkCapsFromTheHello() {
        val wa = """{"disappearingMessages":true,"ffmpeg":true,"statusReceive":true,"statusSend":true}"""
        val sc = """{"disappearingMessages":false,"ffmpeg":true,"cards":false,"lookupPhone":false,"presence":false}"""
        assertTrue(NetCaps.statusSend(wa) && NetCaps.statusReceive(wa))
        assertFalse("Snapchat: keine Status", NetCaps.statusSend(sc) || NetCaps.statusReceive(sc))
        assertTrue("ohne Angabe wie bisher (rich.v1 entscheidet)", NetCaps.cardsSend(wa))
        assertFalse(NetCaps.cardsSend(sc))
        assertNull(NetCaps.lookupPhone(wa))
        assertEquals(false, NetCaps.lookupPhone(sc))
        assertTrue(NetCaps.presence(wa))
        assertFalse(NetCaps.presence(sc))
        assertFalse(NetCaps.cards(rich = true, networkCaps = sc, chat = NetCaps.DEFAULT))
        assertFalse(NetCaps.cards(rich = false, networkCaps = wa, chat = NetCaps.DEFAULT))
        assertTrue(NetCaps.cards(rich = true, networkCaps = wa, chat = NetCaps.DEFAULT))
    }

    @Test
    fun newChatByIdOnlyWhereTheBridgeSaysSo() {
        // Matrix: neuer Chat per Matrix-ID, mit Beispiel; WhatsApp und Snapchat sagen nichts dazu – dann nicht.
        val mx = """{"cards":false,"lookupPhone":false,"presence":false,"lookupId":true,"idHint":"@name:server"}"""
        val sc = """{"cards":false,"lookupPhone":false,"presence":false}"""
        assertTrue(NetCaps.lookupId(mx))
        assertEquals("@name:server", NetCaps.idHint(mx))
        assertFalse(NetCaps.lookupId(sc))
        assertNull(NetCaps.idHint(sc))
        assertFalse("ohne Caps (ältere Bridge)", NetCaps.lookupId(null))
        assertNull("leeres Beispiel zählt nicht", NetCaps.idHint("""{"lookupId":true,"idHint":" "}"""))
        assertNull("kaputtes JSON", NetCaps.idHint("{"))
    }

    @Test
    fun presenceOfAllContactsAndContactList() {
        // Steam meldet den Stand aller Freunde laufend; Discord und LinkedIn haben keine Kontaktliste.
        val steam = """{"cards":false,"lookupPhone":false,"presence":true,"presenceAll":true,"lookupId":true}"""
        val dc = """{"cards":false,"lookupPhone":false,"presence":false,"contacts":false}"""
        val wa = """{"disappearingMessages":true,"ffmpeg":true}"""
        assertTrue(NetCaps.presenceAll(steam))
        assertFalse("ohne Angabe wie WhatsApp: nur Chats, in die jemand schaut", NetCaps.presenceAll(wa))
        assertFalse(NetCaps.presenceAll(null))
        assertFalse(NetCaps.contacts(dc))
        assertTrue("ohne Angabe gibt es eine Kontaktliste", NetCaps.contacts(wa))
        assertTrue(NetCaps.contacts(steam))
        assertTrue(NetCaps.contacts(null))
    }

    @Test
    fun phoneNumbersOnlyWhereTheNetworkHasThem() {
        // Ohne Angabe der Bridge geschätzt: Anmeldung per Nummer (WhatsApp „phone“) oder Kontakte mit tel:-Kennung.
        assertTrue(Networks.phoneNetwork(listOf("qr", "phone"), emptyList()))
        assertTrue(Networks.phoneNetwork(listOf("qr"), listOf(listOf("tel:+49170"))))
        assertFalse("Snapchat: Cookies, Benutzernamen", Networks.phoneNetwork(listOf("cookies"), listOf(listOf("username:lucas"))))
        assertFalse(Networks.phoneNetwork(emptyList(), emptyList()))
    }

    @Test
    fun operatorForTheHonestLabel() {
        assertEquals(R.string.net_operator_whatsapp, Networks.operatorRes("whatsapp"))
        assertEquals(R.string.net_operator_snapchat, Networks.operatorRes("snapchat"))
        assertEquals(R.string.net_operator_signal, Networks.operatorRes("signal"))
        assertEquals(R.string.net_operator_telegram, Networks.operatorRes("telegram"))
        assertNull(Networks.operatorRes("icq"))
        assertNull(Networks.operatorRes(null))
        // Ohne Ende-zu-Ende-Verschlüsselung sieht der Betreiber auch Inhalte.
        assertEquals(R.string.net_security_text, Networks.securityTextRes("signal"))
        assertEquals(R.string.net_security_text, Networks.securityTextRes("whatsapp"))
        for (n in listOf("telegram", "discord", "linkedin")) assertEquals(n, R.string.net_security_text_plain, Networks.securityTextRes(n))
    }

    @Test
    fun flagsForTheComputer() {
        val sc = NetCaps.parse(snapchat).flags(cards = false)
        assertEquals(
            listOf("reply", "react", "edit", "delete", "poll", "location", "cards", "images", "videos", "audio", "voice", "files", "typing", "thread"),
            sc.keys.toList(),
        )
        assertEquals(setOf("reply", "react", "delete", "typing"), sc.filterValues { it }.keys)
        // Threads nur, wenn das Netz sie nennt – WhatsApp nicht, und ohne Fähigkeiten auch nicht (ältere Bridge).
        assertEquals(setOf("thread"), NetCaps.parse(whatsapp).flags(cards = true).filterValues { !it }.keys)
        assertEquals(setOf("thread"), NetCaps.DEFAULT.flags(cards = true).filterValues { !it }.keys)
    }

    @Test
    fun threadsOnlyWhereTheNetworkHasThem() {
        // Matrix (matrixconn) bzw. Discord melden „thread“: 2 – WhatsApp und Snapchat gar nicht.
        assertTrue(NetCaps.parse("""{"reply":2,"thread":2}""").thread)
        assertTrue(NetCaps.parse("""{"reply":2,"thread":1.0}""").thread)
        assertFalse(NetCaps.parse("""{"reply":2,"thread":0}""").thread)
        assertFalse(NetCaps.parse("""{"reply":2,"thread":-1}""").thread)
        assertFalse(NetCaps.parse(whatsapp).thread)
        assertFalse(NetCaps.parse(snapchat).thread)
        assertFalse(NetCaps.parse(null, "matrix").thread)
    }

    @Test
    fun withoutCapabilitiesTheNetworksOwnLimitsApply() {
        val min = 60_000L
        // Ohne Netz wie MeshUp selbst.
        assertEquals(15 * min, NetCaps.parse(null).editMaxAgeMs)
        assertEquals(15 * min, NetCaps.parse("", "whatsapp").editMaxAgeMs)
        assertEquals(48 * 60 * min, NetCaps.parse("{}", "whatsapp").deleteMaxAgeMs)
        assertEquals(60 * min, NetCaps.parse(null, "linkedin").editMaxAgeMs)
        assertEquals(24 * 60 * min, NetCaps.parse(null, "signal").editMaxAgeMs)
        // Telegram, Discord, Matrix: ohne Frist – auch nach einem Tag noch bearbeitbar.
        for (n in listOf("telegram", "discord", "matrix")) {
            val caps = NetCaps.parse(null, n)
            assertEquals(n, 0L, caps.editMaxAgeMs)
            assertTrue(n, caps.canEdit(sentAt = 0, now = 30L * 24 * 60 * min))
        }
    }

    @Test
    fun editBlockNamesTheReason() {
        val wa = NetCaps.parse(null, "whatsapp")
        assertNull(wa.editBlock(sentAt = 0, now = 14 * 60_000L))
        assertEquals(NetCaps.EditBlock.TOO_LATE, wa.editBlock(sentAt = 0, now = 16 * 60_000L))
        assertEquals(NetCaps.EditBlock.UNSUPPORTED, NetCaps(edit = false).editBlock(sentAt = 0, now = 0))
    }
}
