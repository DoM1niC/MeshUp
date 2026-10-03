package eu.threedns.meshup.devices

import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.ResourceTexts
import eu.threedns.meshup.mesh.protocol.DeviceEntry
import eu.threedns.meshup.mesh.protocol.DeviceKind
import eu.threedns.meshup.mesh.protocol.DeviceListCodec
import eu.threedns.meshup.mesh.protocol.SignedDeviceList
import eu.threedns.meshup.devices.DeviceListRules.Check
import eu.threedns.meshup.devices.DeviceListRules.Decision
import eu.threedns.meshup.devices.DeviceListRules.Known
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Prüf- und Übernahmeregeln für Gerätelisten (Mehrgeräte Phase 1). */
class DeviceListRulesTest {
    private val anna = TestAccount()

    private fun invalid(account: String, signed: SignedDeviceList): String =
        (DeviceListRules.check(account, signed) as? Check.Invalid)?.reason ?: error("hätte abgelehnt werden müssen")

    private fun valid(account: String, signed: SignedDeviceList): VerifiedDeviceList =
        (DeviceListRules.check(account, signed) as? Check.Valid)?.list ?: error("abgelehnt: ${DeviceListRules.check(account, signed)}")

    private val nobody: (String) -> String? = { null }

    // ---------------------------------------------------------------- Prüfen

    @Test
    fun singleDeviceListIsJustTheAccountAsPrimary() {
        val list = valid(anna.id, anna.signed())
        assertEquals(anna.id, list.account)
        assertEquals(1L, list.version)
        assertEquals(listOf(anna.id), list.devices.map { it.key })
        assertTrue(list.devices.single().primary)
        assertTrue(list.revoked.isEmpty())
    }

    @Test
    fun signatureMustMatchTheAccount() {
        val ben = TestAccount()
        // Annas Liste, als Bens ausgegeben: Signatur passt nicht zu Ben.
        assertTrue(invalid(ben.id, anna.signed()).contains("Signatur"))
        // Ben signiert eine Liste, in der Anna als Konto steht.
        val forged = DeviceListCodec.sign(ben.keys.privateKey, anna.body())
        assertTrue(invalid(anna.id, forged).contains("Signatur"))
        assertTrue(invalid(ben.id, forged).contains("anderen Kontos"))
    }

    @Test
    fun tamperedBodyOrSignatureIsRejected() {
        val signed = anna.signed()
        val body = signed.body.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }
        assertTrue(invalid(anna.id, SignedDeviceList(body, signed.sig)).contains("Signatur"))
        val sig = signed.sig.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
        assertTrue(invalid(anna.id, SignedDeviceList(signed.body, sig)).contains("Signatur"))
        assertTrue(invalid(anna.id, SignedDeviceList(signed.body, ByteArray(0))).contains("Signatur"))
        assertTrue(invalid("zz", signed).contains("Konto"))
    }

    @Test
    fun formatVersionAndPrimaryAreChecked() {
        val wrongFormat = DeviceListCodec.sign(anna.keys.privateKey, anna.body().copy(format = 2))
        assertTrue(invalid(anna.id, wrongFormat).contains("Format"))
        assertTrue(invalid(anna.id, anna.signed(version = 0)).contains("Version"))
        assertTrue(invalid(anna.id, anna.signed(devices = emptyList())).contains("keine Geräte"))
        assertTrue(invalid(anna.id, anna.signed(devices = listOf(anna.self(flags = 0)))).contains("Hauptgerät"))
        val second = KeyPair.generate()
        val twoPrimaries = listOf(anna.self(), anna.device(second, flags = DeviceEntry.PRIMARY))
        assertTrue(invalid(anna.id, anna.signed(devices = twoPrimaries)).contains("Hauptgerät"))
        // Das Hauptgerät muss nicht A sein (später: Rolle übertragen).
        valid(anna.id, anna.signed(devices = listOf(anna.self(flags = 0), anna.device(second, flags = DeviceEntry.PRIMARY))))
    }

    @Test
    fun atMostFourHandheldsAndTwoComputers() {
        val phones = List(3) { anna.device(KeyPair.generate()) }
        val tablet = anna.device(KeyPair.generate(), kind = DeviceKind.TABLET)
        val computers = List(2) { anna.device(KeyPair.generate(), kind = DeviceKind.DESKTOP) }
        // A + 3 Handys = 4 Handys/Tablets, dazu 2 Computer: genau die Obergrenze.
        valid(anna.id, anna.signed(devices = listOf(anna.self()) + phones + computers))
        assertTrue(invalid(anna.id, anna.signed(devices = listOf(anna.self()) + phones + tablet)).contains("Handys/Tablets"))
        val third = anna.device(KeyPair.generate(), kind = DeviceKind.DESKTOP)
        assertTrue(invalid(anna.id, anna.signed(devices = listOf(anna.self()) + computers + third)).contains("Computer"))
        // Unbekannte Arten zählen wie Handys.
        val unknown = anna.device(KeyPair.generate(), kind = 99)
        assertTrue(invalid(anna.id, anna.signed(devices = listOf(anna.self()) + phones + unknown)).contains("Handys/Tablets"))
    }

    @Test
    fun atMost32Revocations() {
        val revoked = List(32) { KeyPair.generate().publicKey }
        assertEquals(32, valid(anna.id, anna.signed(revoked = revoked)).revoked.size)
        assertTrue(invalid(anna.id, anna.signed(revoked = revoked + KeyPair.generate().publicKey)).contains("Widerrufe"))
    }

    @Test
    fun keysAreUniqueAndWellFormed() {
        val d = KeyPair.generate()
        assertTrue(invalid(anna.id, anna.signed(devices = listOf(anna.self(), anna.device(d), anna.device(d)))).contains("doppelt"))
        assertTrue(invalid(anna.id, anna.signed(revoked = listOf(d.publicKey, d.publicKey))).contains("doppelt"))
        assertTrue(invalid(anna.id, anna.signed(devices = listOf(anna.self(), anna.device(d)), revoked = listOf(d.publicKey))).contains("zugleich"))
        val primary = anna.device(KeyPair.generate(), flags = DeviceEntry.PRIMARY)
        assertTrue(invalid(anna.id, anna.signed(devices = listOf(primary), revoked = listOf(anna.keys.publicKey))).contains("Konto widerrufen"))
        val short = DeviceEntry(ByteArray(31), DeviceKind.PHONE, 0, 1)
        assertTrue(invalid(anna.id, anna.signed(devices = listOf(anna.self(), short))).contains("Schlüssellänge"))
    }

    @Test
    fun everyOtherDeviceMustHaveAgreed() {
        val d = KeyPair.generate()
        // Ohne Zustimmung: Anna könnte sonst fremde Geräteschlüssel als ihre ausgeben.
        val withoutProof = DeviceEntry(d.publicKey, DeviceKind.PHONE, 0, 1)
        assertTrue(invalid(anna.id, anna.signed(devices = listOf(anna.self(), withoutProof))).contains("Zustimmung"))
        // Zustimmung für ein anderes Konto gilt nicht.
        val ben = TestAccount()
        val forBen = ben.device(d)
        assertTrue(invalid(anna.id, anna.signed(devices = listOf(anna.self(), forBen))).contains("Zustimmung"))
        // Zustimmung, aber nicht vom Gerät selbst signiert.
        val fake = DeviceEntry(d.publicKey, DeviceKind.PHONE, 0, 1, DeviceListCodec.proof(KeyPair.generate().privateKey, anna.keys.publicKey))
        assertTrue(invalid(anna.id, anna.signed(devices = listOf(anna.self(), fake))).contains("Zustimmung"))
        valid(anna.id, anna.signed(devices = listOf(anna.self(), anna.device(d))))
    }

    // ---------------------------------------------------------------- Übernehmen

    @Test
    fun firstListIsAccepted() {
        val decision = DeviceListRules.decide(anna.verified(), Known(null, emptySet()), nobody) as Decision.Accept
        assertEquals(listOf(anna.id), decision.devices.map { it.key })
        assertTrue(decision.newlyRevoked.isEmpty())
        assertTrue(decision.ignored.isEmpty())
    }

    @Test
    fun higherVersionReplacesLowerIsIgnored() {
        val d = KeyPair.generate()
        val v1 = anna.verified(version = 1)
        val v2 = anna.verified(version = 2, devices = listOf(anna.self(), anna.device(d)))
        val accepted = DeviceListRules.decide(v2, Known(v1, emptySet()), nobody) as Decision.Accept
        assertEquals(setOf(anna.id, d.publicKey.toHex()), accepted.devices.map { it.key }.toSet())
        assertEquals(Decision.Outdated, DeviceListRules.decide(v1, Known(v2, emptySet()), nobody))
    }

    @Test
    fun sameVersionIsUnchangedOrAConflict() {
        val v1 = anna.verified(version = 1)
        // Dieselbe Liste noch einmal (auch neu signiert: XEdDSA ist zufällig, der Body gleich).
        assertEquals(Decision.Unchanged, DeviceListRules.decide(anna.verified(version = 1), Known(v1, emptySet()), nobody))
        val other = anna.verified(version = 1, devices = listOf(anna.self(kind = DeviceKind.TABLET)))
        assertTrue(DeviceListRules.decide(other, Known(v1, emptySet()), nobody) is Decision.Conflict)
    }

    @Test
    fun revokedKeysStayBlockedForever() {
        val d = KeyPair.generate()
        val dKey = d.publicKey.toHex()
        val v1 = anna.verified(version = 1, devices = listOf(anna.self(), anna.device(d)))
        val v2 = anna.verified(version = 2, revoked = listOf(d.publicKey))
        val revoke = DeviceListRules.decide(v2, Known(v1, emptySet()), nobody) as Decision.Accept
        assertEquals(setOf(dKey), revoke.newlyRevoked)
        assertEquals(listOf(anna.id), revoke.devices.map { it.key })
        // v3 hat den Widerruf nicht mehr (aus den letzten 32 gefallen) und führt d wieder auf: bleibt gesperrt.
        val v3 = anna.verified(version = 3, devices = listOf(anna.self(), anna.device(d)))
        val again = DeviceListRules.decide(v3, Known(v2, setOf(dKey)), nobody) as Decision.Accept
        assertEquals(listOf(anna.id), again.devices.map { it.key })
        assertEquals(setOf(dKey), again.ignored)
        assertTrue(again.newlyRevoked.isEmpty())
    }

    @Test
    fun aDeviceThatDisappearsCountsAsRevoked() {
        val d = KeyPair.generate()
        val v1 = anna.verified(version = 1, devices = listOf(anna.self(), anna.device(d)))
        val v2 = anna.verified(version = 2)
        val decision = DeviceListRules.decide(v2, Known(v1, emptySet()), nobody) as Decision.Accept
        assertEquals(setOf(d.publicKey.toHex()), decision.newlyRevoked)
    }

    @Test
    fun theAccountItselfIsNeverBlocked() {
        val d = KeyPair.generate()
        // A gibt die Hauptrolle an d ab und steht selbst nicht mehr in der Liste – gesperrt wird A dadurch nicht.
        val v1 = anna.verified(version = 1)
        val v2 = anna.verified(version = 2, devices = listOf(anna.device(d, flags = DeviceEntry.PRIMARY)))
        val decision = DeviceListRules.decide(v2, Known(v1, emptySet()), nobody) as Decision.Accept
        assertFalse(anna.id in decision.newlyRevoked)
        // Selbst wenn A (fälschlich) als gesperrt bekannt wäre, bleibt es als Gerät gültig.
        val v3 = anna.verified(version = 3)
        val back = DeviceListRules.decide(v3, Known(v2, setOf(anna.id)), nobody) as Decision.Accept
        assertEquals(listOf(anna.id), back.devices.map { it.key })
    }

    @Test
    fun aDeviceKeyBelongsToAtMostOneAccount() {
        val ben = TestAccount()
        val d = KeyPair.generate()
        val dKey = d.publicKey.toHex()
        // d gehört schon Ben (Gerät, Widerruf oder selbst ein Konto): Annas Liste übernimmt es nicht.
        val owners = mapOf(dKey to ben.id, ben.id to ben.id)
        val list = anna.verified(devices = listOf(anna.self(), anna.device(d)), revoked = listOf(ben.keys.publicKey))
        val decision = DeviceListRules.decide(list, Known(null, emptySet()), owners::get) as Decision.Accept
        assertEquals(listOf(anna.id), decision.devices.map { it.key })
        assertEquals(setOf(dKey), decision.ignored)
        // Bens Konto „widerrufen“ ändert für Ben nichts.
        assertTrue(decision.newlyRevoked.isEmpty())
        // Gehört d schon Anna, bleibt es ihres.
        val mine = DeviceListRules.decide(list, Known(null, emptySet()), mapOf(dKey to anna.id)::get) as Decision.Accept
        assertEquals(2, mine.devices.size)
    }

    @Test
    fun aListWithoutAnyEffectiveDeviceIsNotTaken() {
        val ben = TestAccount()
        val d = KeyPair.generate()
        val onlyForeign = anna.verified(devices = listOf(anna.device(d, flags = DeviceEntry.PRIMARY)))
        val decision = DeviceListRules.decide(onlyForeign, Known(null, emptySet()), mapOf(d.publicKey.toHex() to ben.id)::get)
        assertTrue(decision is Decision.Conflict)
    }

    // ---------------------------------------------------------------- Zustellung

    @Test
    fun withoutAListOrWithOneDeviceItIsOneEnvelopeToTheAccount() {
        assertTrue(DeliveryTargets.single(anna.id).single)
        assertTrue(DeliveryTargets.of(anna.id, null, 0).single)
        assertTrue(DeliveryTargets.of(anna.id, emptyList(), 3).single)
        val one = DeliveryTargets.of(anna.id, anna.verified().devices, 1)
        assertTrue(one.single)
        assertEquals(listOf(anna.id), one.keys)
    }

    @Test
    fun withSeveralDevicesEachGetsItsOwnEnvelope() {
        val d1 = KeyPair.generate()
        val d2 = KeyPair.generate()
        val list = anna.verified(version = 4, devices = listOf(anna.device(d2), anna.self(), anna.device(d1, kind = DeviceKind.DESKTOP)))
        val targets = DeliveryTargets.of(anna.id, list.devices, list.version)
        assertFalse(targets.single)
        assertEquals(4L, targets.listVersion)
        assertEquals(anna.id, targets.keys.first())
        assertEquals(setOf(anna.id, d1.publicKey.toHex(), d2.publicKey.toHex()), targets.keys.toSet())
        // A nicht (mehr) dabei: trotzdem je Gerät ein Umschlag.
        val without = DeliveryTargets.of(anna.id, list.devices.filter { it.key != anna.id }, 5)
        assertFalse(without.single)
        assertEquals(2, without.keys.size)
    }

    // ---------------------------------------------------------------- Anzeige

    @Test
    fun summaryTexts() {
        val de = ResourceTexts.GERMAN
        val en = ResourceTexts.ENGLISH
        val phone = ListedDevice("a", DeviceKind.PHONE, DeviceEntry.PRIMARY, 0)
        assertEquals("1 Handy", DeviceTexts.summary(listOf(phone), de))
        assertEquals("1 phone", DeviceTexts.summary(listOf(phone), en))
        val many = listOf(
            phone,
            ListedDevice("b", DeviceKind.PHONE, 0, 0),
            ListedDevice("c", DeviceKind.DESKTOP, 0, 0),
            ListedDevice("d", DeviceKind.TABLET, 0, 0),
            ListedDevice("e", 42, 0, 0),
        )
        assertEquals("3 Handys, 1 Tablet, 1 Computer", DeviceTexts.summary(many, de))
        assertEquals("3 phones, 1 tablet, 1 computer", DeviceTexts.summary(many, en))
        assertEquals("2 Computer", DeviceTexts.summary(listOf(ListedDevice("c", DeviceKind.DESKTOP, 0, 0), ListedDevice("f", DeviceKind.DESKTOP, 0, 0)), de))
        assertEquals("", DeviceTexts.summary(emptyList(), de))
    }
}
