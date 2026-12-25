package eu.threedns.meshup.networks

import eu.threedns.meshup.crypto.toHex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Kopplungslink, Fähigkeiten und Zustände der Netze über eine Bridge – reine Regeln ohne Android. */
class NetRulesTest {
    // Ausgabe von `meshup-gateway pair` (meshup_node/gateway/src/gateway/pairing.js) aus dem P2-Test.
    private val link = "meshup://bridge?k=D3VchIKgHHYUNigRcowXFhwRwcbIyL2t030JFBDoEDA&s=D44ldVtEGyWFHOwaIIxkoA&a=10.0.2.2%3A47590&n=WhatsApp-Bridge&v=1"

    @Test
    fun parsesTheGatewayLink() {
        val p = BridgePairing.parse(link)
        assertNotNull(p)
        p!!
        assertEquals("0f755c8482a01c7614362811728c17161c11c1c6c8c8bdadd37d091410e81030", p.keyHex)
        assertEquals(16, p.secret.size)
        assertEquals(listOf("10.0.2.2:47590"), p.addresses)
        assertEquals("WhatsApp-Bridge", p.name)
        assertTrue(BridgePairing.looksLike(" $link "))
    }

    @Test
    fun rejectsOtherLinks() {
        assertNull(BridgePairing.parse("meshup://link?k=D3VchIKgHHYUNigRcowXFhwRwcbIyL2t030JFBDoEDA&s=D44ldVtEGyWFHOwaIIxkoA&v=1"))
        assertNull(BridgePairing.parse(link.replace("v=1", "v=2")))
        assertNull(BridgePairing.parse(link.replace("&s=D44ldVtEGyWFHOwaIIxkoA", "")))
        assertNull(BridgePairing.parse(link.replace("D44ldVtEGyWFHOwaIIxkoA", "D44ldVtE")))
        assertNull(BridgePairing.parse("meshup://bridge?k=abc&s=def"))
        assertFalse(BridgePairing.looksLike("meshup://add?k=x"))
        // Ohne Namen: Vorgabe; Leerzeichen bleiben Leerzeichen (encodeURIComponent).
        assertEquals("Bridge", BridgePairing.parse(link.replace("&n=WhatsApp-Bridge", ""))!!.name)
        assertEquals("Meine Bridge+", BridgePairing.parse(link.replace("WhatsApp-Bridge", "Meine%20Bridge%2B"))!!.name)
        assertEquals(32, BridgePairing.parse(link)!!.key.toHex().length / 2)
    }

    @Test
    fun capabilitiesFromRoomFeatures() {
        // Auszug aus den RoomFeatures von mautrix-whatsapp (capabilities.go): Sekunden, Stufen −2…2.
        val caps = NetCaps.parse("""{"edit":2,"edit_max_age":900,"delete":2,"delete_max_age":172800,"reply":2,"reaction":2,"reaction_count":1,"read_receipts":true,"typing_notifications":true,"max_text_length":65536}""")
        assertTrue(caps.edit)
        assertEquals(900_000L, caps.editMaxAgeMs)
        assertEquals(172_800_000L, caps.deleteMaxAgeMs)
        assertEquals(65536, caps.maxTextLength)
        val t0 = 1_000_000_000L
        assertTrue(caps.canEdit(t0, t0 + 899_000))
        assertFalse(caps.canEdit(t0, t0 + 901_000))
        assertTrue(caps.canDelete(t0, t0 + 47 * 3600_000L))
        assertFalse(caps.canDelete(t0, t0 + 49 * 3600_000L))
        // Nicht unterstützt bzw. abgelehnt.
        val none = NetCaps.parse("""{"edit":-2,"reaction":0,"reply":-1,"typing_notifications":false}""")
        assertFalse(none.edit)
        assertFalse(none.reaction)
        assertFalse(none.reply)
        assertFalse(none.typing)
        // P7: Standort und Umfragen laut RoomFeatures (WhatsApp: 12 Antworten à 100 Zeichen); ohne Angabe wie MeshUp.
        val wa = NetCaps.parse("""{"location_message":2,"poll":2,"poll_end":-2,"poll_max_options":12,"poll_option_max_length":100}""")
        assertTrue(wa.location && wa.poll)
        assertEquals(12, wa.pollMaxOptions)
        assertEquals(100, wa.pollOptionMaxLength)
        val noPoll = NetCaps.parse("""{"location_message":0,"poll":-1}""")
        assertFalse(noPoll.location)
        assertFalse(noPoll.poll)
        assertTrue(NetCaps.DEFAULT.location && NetCaps.DEFAULT.poll)
        assertFalse(none.canEdit(t0, t0))
        // Ohne Angaben bzw. kaputt: was MeshUp selbst kann.
        assertEquals(NetCaps.DEFAULT, NetCaps.parse(null))
        assertEquals(NetCaps.DEFAULT, NetCaps.parse("kein json"))
        assertEquals(15 * 60_000L, NetCaps.parse("{}").editMaxAgeMs)
    }

    @Test
    fun loginStates() {
        val now = 2_000_000_000_000L
        assertEquals(NetStatus.Kind.CONNECTED, NetStatus.of("CONNECTED", null, 0, now).kind)
        assertEquals(NetStatus.Kind.CONNECTING, NetStatus.of("CONNECTING", null, 0, now).kind)
        assertEquals(NetStatus.Kind.INTERRUPTED, NetStatus.of("TRANSIENT_DISCONNECT", "wa-transient-disconnect", 0, now).kind)
        assertEquals(NetStatus.Kind.LOGGED_OUT, NetStatus.of("BAD_CREDENTIALS", "wa-logged-out", 0, now).kind)
        assertEquals(NetStatus.Kind.LOGGED_OUT, NetStatus.of("LOGGED_OUT", null, 0, now).kind)
        assertEquals(NetStatus.Kind.BANNED, NetStatus.of("BAD_CREDENTIALS", "wa-temporary-ban", 0, now).kind)
        assertEquals(NetStatus.Kind.OUTDATED, NetStatus.of("UNKNOWN_ERROR", "wa-client-outdated", 0, now).kind)
        assertEquals(NetStatus.Kind.ERROR, NetStatus.of("UNKNOWN_ERROR", "wa-stream-error", 0, now).kind)
        // Handy offline: Die Bridge meldet es nach 12 Tagen ohne Zeitpunkt – geschätzt ab der Meldung.
        val at = now - 3 * 86_400_000L
        val seen = NetStatus.phoneLastSeenFor("wa-phone-offline", at, 0)
        assertEquals(at - NetStatus.PHONE_OFFLINE_WARNING_MS, seen)
        assertEquals(seen, NetStatus.phoneLastSeenFor("wa-phone-offline", now, seen))
        assertEquals(0L, NetStatus.phoneLastSeenFor(null, now, seen))
        val offline = NetStatus.of("TRANSIENT_DISCONNECT", "wa-phone-offline", seen, now)
        assertEquals(NetStatus.Kind.PHONE_OFFLINE, offline.kind)
        assertEquals(15, offline.offlineDays)
        assertEquals(12, NetStatus.offlineDays(0, now))
    }

    @Test
    fun outdatedBridge() {
        val sep30 = NetStatus.releaseDate("v0.2609.1-0.20260930163414-a0325e76df33")!!
        assertEquals(java.time.LocalDate.of(2026, 9, 30).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli(), sep30)
        assertEquals(java.time.LocalDate.of(2026, 9, 16).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli(), NetStatus.releaseDate("v0.2609.0"))
        assertNull(NetStatus.releaseDate("0de6932-dirty"))
        val upstream = mapOf("go.mau.fi/mautrix-whatsapp" to "v0.2609.1-0.20260930163414-a0325e76df33", "go.mau.fi/whatsmeow" to "v0.0.0-20260929112325-8b41cfe6d9c4")
        assertFalse(NetStatus.outdated(upstream, sep30 + 30 * 86_400_000L))
        assertTrue(NetStatus.outdated(upstream, sep30 + 60 * 86_400_000L))
        assertFalse(NetStatus.outdated(mapOf("x" to "y"), sep30 + 365 * 86_400_000L))
    }
}
