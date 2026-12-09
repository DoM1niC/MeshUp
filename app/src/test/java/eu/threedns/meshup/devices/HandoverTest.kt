package eu.threedns.meshup.devices

import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.mesh.protocol.DeviceKind
import eu.threedns.meshup.mesh.protocol.DeviceListCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Mehrgeräte Phase 8, Regeln ohne Android: neue Liste beim Übertragen und Übernehmen, Version der Übernahme, woran man eine
 * abgeschlossene Übertragung erkennt, Namen der Geräte danach und wie ein abgebrochener Versuch sich klärt.
 */
class HandoverTest {
    private val a = TestAccount()
    private val n = KeyPair.generate()
    private val d3 = KeyPair.generate()
    private val fresh = KeyPair.generate()
    private val old = KeyPair.generate()

    private fun current() = a.body(
        version = 5,
        devices = listOf(a.self(kind = DeviceKind.PHONE, addedAt = 1_000), a.device(n, kind = DeviceKind.TABLET, addedAt = 2_000), a.device(d3, addedAt = 3_000)),
        revoked = listOf(old.publicKey),
    )

    private fun proof(k: KeyPair) = DeviceListCodec.proof(k.privateKey, a.keys.publicKey)

    private fun verify(body: eu.threedns.meshup.mesh.protocol.DeviceListBody): VerifiedDeviceList =
        (DeviceListRules.check(a.id, DeviceListCodec.sign(a.keys.privateKey, body)) as DeviceListRules.Check.Valid).list

    @Test
    fun transferMovesAToTheTargetAndGivesTheOldPrimaryAFreshKey() {
        val body = Handover.transferBody(current(), n.publicKey, fresh.publicKey, proof(fresh), now = 9_000)!!
        val list = verify(body)
        assertEquals(6L, list.version)
        // A ist Hauptgerät – mit Art und „hinzugefügt am“ des Tablets, das es jetzt ist.
        val primary = list.devices.single { it.primary }
        assertEquals(a.id, primary.key)
        assertEquals(DeviceKind.TABLET, primary.kind)
        assertEquals(2_000L, primary.addedAt)
        // Das bisherige Hauptgerät bleibt mit frischem Schlüssel, Art und Datum bleiben beim Handy.
        val moved = list.devices.single { it.key == fresh.publicKey.toHex() }
        assertFalse(moved.primary)
        assertEquals(DeviceKind.PHONE, moved.kind)
        assertEquals(1_000L, moved.addedAt)
        // Der bisherige Schlüssel des Ziels ist widerrufen, alte Widerrufe bleiben, die übrigen Geräte auch.
        assertTrue(n.publicKey.toHex() in list.revoked)
        assertTrue(old.publicKey.toHex() in list.revoked)
        assertTrue(list.devices.any { it.key == d3.publicKey.toHex() })
        assertEquals(3, list.devices.size)
        assertTrue(Handover.confirmsTransfer(list, fresh.publicKey.toHex(), n.publicKey.toHex()))
    }

    @Test
    fun transferOnlyToASecondaryOfTheListAndWithANewKey() {
        assertNull(Handover.transferBody(current(), KeyPair.generate().publicKey, fresh.publicKey, proof(fresh), 1))
        assertNull(Handover.transferBody(current(), a.keys.publicKey, fresh.publicKey, proof(fresh), 1))
        assertNull(Handover.transferBody(current(), n.publicKey, d3.publicKey, proof(d3), 1))
        assertNull(Handover.transferBody(current(), n.publicKey, old.publicKey, proof(old), 1))
        assertNull(Handover.transferBody(current(), n.publicKey, n.publicKey, proof(n), 1))
        // Ohne A als Hauptgerät (etwa die Liste eines Zweitgeräts mit fremdem Hauptgerät) geht es nicht.
        val noPrimary = current().copy(devices = current().devices.map { it.copy(flags = 0) })
        assertNull(Handover.transferBody(noPrimary, n.publicKey, fresh.publicKey, proof(fresh), 1))
    }

    @Test
    fun takeoverMakesThisPhoneAAndRevokesItsOldKey() {
        val known = 6L
        val version = DeviceListRules.takeoverVersion(known, now = 1_790_000_000_000)
        val body = Handover.becomePrimaryBody(current(), a.keys.publicKey, DeviceKind.TABLET, addedAt = 2_000, previous = n.publicKey, version = version, now = 1_790_000_000_000)
        val list = verify(body)
        assertEquals(1_790_000_000L, list.version)
        assertEquals(listOf(a.id), list.devices.filter { it.primary }.map { it.key })
        assertEquals(DeviceKind.TABLET, list.devices.single { it.primary }.kind)
        assertTrue(n.publicKey.toHex() in list.revoked)
        assertTrue(list.devices.any { it.key == d3.publicKey.toHex() })
        assertEquals(2, list.devices.size)
        // Ohne bekannte Liste: nur A.
        val bare = verify(Handover.becomePrimaryBody(null, a.keys.publicKey, DeviceKind.PHONE, 1, null, 1, 1))
        assertEquals(listOf(a.id), bare.devices.map { it.key })
    }

    @Test
    fun takeoverVersionBeatsEverythingTheOldPrimaryCouldStillSign() {
        val now = 1_790_000_000_000L
        // Das Backup kannte Version 5, das alte Hauptgerät hat danach noch ein paar Geräte gekoppelt.
        val takeover = DeviceListRules.takeoverVersion(5, now)
        assertTrue(takeover > 5 + 1000)
        // Eine spätere Übernahme überholt die frühere, auch in derselben Sekunde.
        assertTrue(DeviceListRules.takeoverVersion(takeover, now) > takeover)
        assertTrue(DeviceListRules.takeoverVersion(takeover, now + 60_000) > takeover)
        // Bei Kontakten gilt die Übernahme, eine spätere Liste des alten Hauptgeräts mit kleiner Version nicht mehr.
        val taken = a.verified(version = takeover, devices = listOf(a.self(kind = DeviceKind.TABLET)))
        val stale = a.verified(version = 7, devices = listOf(a.self(), a.device(d3)))
        assertEquals(DeviceListRules.Decision.Outdated, DeviceListRules.decide(stale, DeviceListRules.Known(taken, emptySet())) { null })
    }

    @Test
    fun aListConfirmsTheTransferOnlyWithTheFreshKeyAndWithoutTheTarget() {
        val before = verify(current())
        assertFalse(Handover.confirmsTransfer(before, fresh.publicKey.toHex(), n.publicKey.toHex()))
        val after = verify(Handover.transferBody(current(), n.publicKey, fresh.publicKey, proof(fresh), 1)!!)
        assertTrue(Handover.confirmsTransfer(after, fresh.publicKey.toHex(), n.publicKey.toHex()))
        // Eine Übernahme auf Grundlage der Liste der Übertragung nennt den frischen Schlüssel weiter.
        val forced = verify(Handover.becomePrimaryBody(Handover.transferBody(current(), n.publicKey, fresh.publicKey, proof(fresh), 1), a.keys.publicKey, DeviceKind.TABLET, 2_000, n.publicKey, 99, 1))
        assertTrue(Handover.confirmsTransfer(forced, fresh.publicKey.toHex(), n.publicKey.toHex()))
        // Eine Liste, die das Ziel weiter nennt, bestätigt nichts.
        assertFalse(Handover.confirmsTransfer(before, d3.publicKey.toHex(), n.publicKey.toHex()))
    }

    @Test
    fun namesFollowThePhones() {
        val account = a.id
        val target = n.publicKey.toHex()
        val newKey = fresh.publicKey.toHex()
        val notes = mapOf(
            account to OwnDeviceNote(account, name = "Pixel 8", lastSeen = 10),
            target to OwnDeviceNote(target, name = "Tablet", customName = "Wohnzimmer", lastSeen = 20),
            d3.publicKey.toHex() to OwnDeviceNote(d3.publicKey.toHex(), name = "Alt"),
        )
        // Am neuen Hauptgerät: A ist jetzt das Tablet, der frische Schlüssel das Pixel.
        val renamed = Handover.renameNotes(notes, account, target, newKey, self = account, selfName = "Tablet")
        assertEquals("Wohnzimmer", renamed.getValue(account).displayName)
        assertEquals(20L, renamed.getValue(account).lastSeen)
        assertEquals("Pixel 8", renamed.getValue(newKey).displayName)
        assertNull(renamed[target])
        assertEquals("Alt", renamed.getValue(d3.publicKey.toHex()).name)
        // Am bisherigen Hauptgerät ohne eigenen Eintrag: der eigene Name für den frischen Schlüssel.
        val atOld = Handover.renameNotes(notes - account, account, target, newKey, self = newKey, selfName = "Pixel 8")
        assertEquals("Pixel 8", atOld.getValue(newKey).name)
        assertEquals("Wohnzimmer", atOld.getValue(account).displayName)
    }

    @Test
    fun anInterruptedHandoverSettlesWithoutTwoOrNoPrimary() {
        val t = PairProtocol.Type
        // Bisheriges Hauptgerät, KEY war unterwegs (PENDING): Das Ziel hat die Kopie → abschließen; hat es nichts → vergessen.
        assertEquals(Handover.Reply.COMMIT_AND_DONE, Handover.oldReply(Handover.OldPhase.PENDING, true, t.HANDOVER_STAGED))
        assertEquals(Handover.Reply.COMMIT_AND_DONE, Handover.oldReply(Handover.OldPhase.PENDING, true, t.HANDOVER_QUERY))
        assertEquals(Handover.Reply.FORGET, Handover.oldReply(Handover.OldPhase.PENDING, true, t.HANDOVER_ABORT))
        // Abgeschlossen: Wer fragt, bekommt DONE; meldet das Ziel „nichts hier“, ist die Kopie verloren.
        assertEquals(Handover.Reply.DONE, Handover.oldReply(Handover.OldPhase.COMMITTED, true, t.HANDOVER_QUERY))
        assertEquals(Handover.Reply.DONE, Handover.oldReply(Handover.OldPhase.COMMITTED, true, t.HANDOVER_STAGED))
        assertEquals(Handover.Reply.LOST, Handover.oldReply(Handover.OldPhase.COMMITTED, true, t.HANDOVER_ABORT))
        // Abgebrochen: eine verspätete Bestätigung bewirkt nichts mehr, das Ziel soll verwerfen.
        assertEquals(Handover.Reply.ABORT, Handover.oldReply(Handover.OldPhase.ABORTED, true, t.HANDOVER_STAGED))
        assertEquals(Handover.Reply.FORGET, Handover.oldReply(Handover.OldPhase.ABORTED, true, t.HANDOVER_ABORT))
        // Unbekannter Versuch oder gar kein Stand: verwerfen lassen.
        assertEquals(Handover.Reply.ABORT, Handover.oldReply(Handover.OldPhase.PENDING, false, t.HANDOVER_STAGED))
        assertEquals(Handover.Reply.ABORT, Handover.oldReply(null, false, t.HANDOVER_QUERY))
        assertEquals(Handover.Reply.NONE, Handover.oldReply(null, false, t.HANDOVER_ABORT))
        // Ziel mit Kopie: DONE schließt ab, ABORT verwirft (und quittiert), Rückfrage → „habe sie“.
        assertEquals(Handover.Reply.COMMIT, Handover.newReply(staged = true, matches = true, type = t.HANDOVER_DONE))
        assertEquals(Handover.Reply.DISCARD_AND_ABORT, Handover.newReply(true, true, t.HANDOVER_ABORT))
        assertEquals(Handover.Reply.STAGED, Handover.newReply(true, true, t.HANDOVER_QUERY))
        // Ziel ohne Kopie: nie abschließen; auf Rückfrage und Abbruch „nichts hier“.
        assertEquals(Handover.Reply.NONE, Handover.newReply(false, false, t.HANDOVER_DONE))
        assertEquals(Handover.Reply.NONE, Handover.newReply(true, false, t.HANDOVER_DONE))
        assertEquals(Handover.Reply.ABORT, Handover.newReply(false, false, t.HANDOVER_QUERY))
        assertEquals(Handover.Reply.ABORT, Handover.newReply(false, false, t.HANDOVER_ABORT))
    }

    @Test
    fun anAbortWithoutStateIsAcknowledgedOnlyOnceInAWhile() {
        // Zwei Geräte ohne Stand quittierten einander sonst jeden ABORT endlos (ABORT und Rückfrage haben sich gekreuzt).
        val acks = Handover.AbortAcks(windowMs = 1_000)
        assertTrue(acks.allow("peer", "sid", 10_000))
        assertFalse(acks.allow("peer", "sid", 10_001))
        assertFalse(acks.allow("peer", "sid", 10_999))
        // Ein anderer Versuch bzw. ein anderes Gerät ist davon unberührt.
        assertTrue(acks.allow("peer", "other", 10_001))
        assertTrue(acks.allow("peer2", "sid", 10_001))
        // Nach der Frist wieder: Wer die Quittung verpasst hat, bekommt sie beim nächsten Verbinden.
        assertTrue(acks.allow("peer", "sid", 11_000))
        // Uhr zurückgestellt: nicht für immer gesperrt.
        assertTrue(acks.allow("peer", "sid", 5_000))
    }

    @Test
    fun theTransferListIsAcceptedByContactsAndOtherSecondaries() {
        val v5 = verify(current())
        val v6 = verify(Handover.transferBody(current(), n.publicKey, fresh.publicKey, proof(fresh), 1)!!)
        val decision = DeviceListRules.decide(v6, DeviceListRules.Known(v5, setOf(old.publicKey.toHex()))) { null }
        assertTrue(decision is DeviceListRules.Decision.Accept)
        decision as DeviceListRules.Decision.Accept
        assertEquals(setOf(n.publicKey.toHex()), decision.newlyRevoked)
        assertNotNull(decision.devices.singleOrNull { it.key == fresh.publicKey.toHex() })
    }
}
