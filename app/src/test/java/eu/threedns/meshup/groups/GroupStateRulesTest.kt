package eu.threedns.meshup.groups

import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.XEdDSA
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.devices.TestAccount
import eu.threedns.meshup.mesh.protocol.AdminCert
import eu.threedns.meshup.mesh.protocol.GroupAuthInfo
import eu.threedns.meshup.mesh.protocol.GroupMember
import eu.threedns.meshup.mesh.protocol.GroupStateCodec
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.mesh.protocol.SignedDeviceList
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * Signierte Gruppenstände: wer einen Stand fälschen kann und wer nicht. Anna gründet die Gruppe (die ID bindet sie), Bea und
 * Carl sind Mitglieder, Nele kommt neu dazu und kennt die Gruppe noch nicht; Mallory ist Mitglied ohne Admin-Rechte und will
 * Nele eine falsche Gruppe unterschieben (mit Spion Sam).
 */
class GroupStateRulesTest {
    private class Person(val keys: KeyPair = KeyPair.generate()) {
        val key: ByteArray get() = keys.publicKey
        val hex: String = keys.publicKey.toHex()
    }

    private val now = 1_800_000_000_000L
    private val anna = Person()
    private val bea = Person()
    private val carl = Person()
    private val nele = Person()
    private val mallory = Person()
    private val sam = Person()
    private val nonce = ByteArray(16) { 7 }
    private val groupId = GroupStateCodec.groupId(anna.key, nonce)

    private fun state(
        version: Long,
        members: List<Person>,
        admins: List<Person>,
        anonymous: List<Person> = emptyList(),
        id: String = groupId,
        name: String = "Wandern",
    ) = Payload.GroupUpdate(
        groupId = id,
        name = name,
        members = members.map { GroupMember(it.key, it.hex.take(6)) },
        admins = admins.map { it.key },
        version = version,
        anonymous = anonymous.map { it.key },
    )

    /** Signiert wie ChatRepository: als [by] (mit [keys] – by selbst oder ein Gerät von by) und den Ernennungen, die es kennt. */
    private fun sign(
        u: Payload.GroupUpdate,
        by: Person,
        known: List<AdminCert> = emptyList(),
        keys: KeyPair = by.keys,
        list: SignedDeviceList? = null,
        lists: List<SignedDeviceList> = emptyList(),
    ): GroupAuth.Signed = GroupAuth.sign(u, anna.key, nonce, GroupAuth.Signer(by.key, keys, list), known, lists)
        ?: error("nicht signiert")

    /** Was ein Gerät nach dem Stand [u] über die Ernennungen weiß (GroupTrust, wie IncomingHandler es speichert). */
    private fun trustAfter(u: Payload.GroupUpdate, before: GroupTrust = GroupTrust()): GroupTrust =
        before.adopt(u.groupId, u.auth, u.admins.map { it.toHex() }.toSet())

    private fun newcomer(u: Payload.GroupUpdate, sender: Person, self: Person = nele, mayAdd: Boolean = true, revoked: (String) -> Boolean = { false }) =
        GroupStateRules.decide(u, sender.hex, self.hex, known = null, own = false, mayAdd = mayAdd, now = now, isRevokedDevice = revoked)

    private fun member(u: Payload.GroupUpdate, sender: Person, known: GroupStateRules.Known, self: Person = carl) =
        GroupStateRules.decide(u, sender.hex, self.hex, known, own = false, mayAdd = false, now = now)

    private fun known(version: Long, admins: List<Person>, lastBy: Person? = null, warned: List<Person> = emptyList()) =
        GroupStateRules.Known(version, admins.map { it.hex }.toSet(), lastBy = lastBy?.hex, warned = warned.map { it.hex }.toSet())

    private fun accepted(d: GroupStateRules.Decision) = assertTrue("$d", d is GroupStateRules.Decision.Accept)

    private fun rejected(d: GroupStateRules.Decision, conflict: Boolean = false): GroupStateRules.Decision.Reject {
        assertTrue("$d", d is GroupStateRules.Decision.Reject)
        assertEquals("$d", conflict, (d as GroupStateRules.Decision.Reject).conflict)
        return d
    }

    // ---------------------------------------------------------------- Neuling, gefälschter erster Stand

    @Test
    fun foundersStateIsAccepted() {
        val u = sign(state(1, listOf(anna, bea, nele), listOf(anna)), anna).update
        assertEquals(GroupStateRules.Decision.Accept(first = true), newcomer(u, anna))
        // Der Gründer braucht keine Ernennung.
        assertTrue(u.auth!!.certs.isEmpty())
        assertEquals(GroupAuth.Check.Valid(anna.hex, chained = true), GroupAuth.verify(u, chain = true))
    }

    @Test
    fun memberWithoutAdminRightsCannotForgeTheFirstState() {
        // Mallory gibt sich im eigenen Stand als Admin aus und nimmt Spion Sam auf – signiert, aber ohne Ernennung.
        val forged = state(5, listOf(anna, mallory, nele, sam), listOf(mallory))
        val unchained = GroupAuth.sign(forged, anna.key, nonce, GroupAuth.Signer(mallory.key, mallory.keys), emptyList(), emptyList())!!
        assertEquals(listOf(mallory.hex), unchained.unchained)
        assertTrue(rejected(newcomer(unchained.update, mallory)).suspicious)

        // Eine selbst ausgestellte Ernennung „Anna ernennt Mallory“ – mit Mallorys statt Annas Schlüssel.
        val fakeCert = AdminCert(mallory.key, anna.key, null, XEdDSA.sign(mallory.keys.privateKey, GroupStateCodec.certMessage(groupId, mallory.key, anna.key)))
        rejected(newcomer(withCerts(unchained.update, mallory, listOf(fakeCert)), mallory))
        // Als „Gerät von Anna“ ausgegeben – ohne Annas Geräteliste.
        val asDevice = fakeCert.copy(signer = mallory.key)
        rejected(newcomer(withCerts(unchained.update, mallory, listOf(asDevice)), mallory))
        // Mallory ernennt sich selbst, bzw. zwei Komplizen einander: keine Kette zum Gründer.
        val self = GroupStateCodec.cert(groupId, mallory.key, mallory.key, mallory.keys)
        val loopA = GroupStateCodec.cert(groupId, mallory.key, sam.key, sam.keys)
        val loopB = GroupStateCodec.cert(groupId, sam.key, mallory.key, mallory.keys)
        rejected(newcomer(withCerts(unchained.update, mallory, listOf(self, loopA, loopB)), mallory))
        // Eine echte Ernennung aus einer anderen Gruppe (andere ID) zählt nicht.
        val otherGroup = GroupStateCodec.groupId(anna.key, ByteArray(16) { 9 })
        val foreign = GroupStateCodec.cert(otherGroup, mallory.key, anna.key, anna.keys)
        rejected(newcomer(withCerts(unchained.update, mallory, listOf(foreign)), mallory))
    }

    @Test
    fun forgedFounderUnsignedStateOrTamperedStateIsRejected() {
        // Eigener Gründer mit eigenem Zufall: Die ID gehört zu Anna, nicht zu Mallory.
        val forged = state(5, listOf(anna, mallory, nele, sam), listOf(mallory))
        val ownFounder = GroupAuth.sign(
            forged.copy(groupId = GroupStateCodec.groupId(mallory.key, nonce)), mallory.key, nonce, GroupAuth.Signer(mallory.key, mallory.keys), emptyList(), emptyList(),
        )!!.update.copy(groupId = groupId)
        assertEquals("Gründer passt nicht zur Gruppen-ID", rejected(newcomer(ownFounder, mallory)).reason)
        // Ohne Signatur: In einer Gruppe mit signierter ID gibt es kein Zurück zu unsignierten Ständen.
        assertEquals("unsigniert", rejected(newcomer(forged, mallory)).reason)
        rejected(member(forged, mallory, known(4, listOf(anna, mallory))))
        // Nur die Vertrauensdaten ohne Signatur (wie an eigene Geräte) gelten ebenso wenig.
        rejected(newcomer(forged.copy(auth = GroupAuthInfo(anna.key, nonce)), mallory))

        // Echter Stand von Anna, Mitglieder nachträglich geändert: Die Signatur passt nicht mehr.
        val genuine = sign(state(5, listOf(anna, bea, nele), listOf(anna)), anna).update
        val tampered = genuine.copy(members = genuine.members + GroupMember(sam.key, "Sam"))
        assertEquals("Signatur ungültig", rejected(newcomer(tampered, anna)).reason)
        rejected(newcomer(genuine.copy(name = "Andere"), anna))
        rejected(newcomer(genuine.copy(version = 6), anna))
        // Anderer Admin eingetragen als der, der signiert hat.
        rejected(newcomer(genuine.copy(auth = genuine.auth!!.copy(by = bea.key)), anna))
        // Kaputte Längen.
        rejected(newcomer(genuine.copy(auth = genuine.auth!!.copy(sig = genuine.auth!!.sig!!.copyOf(63))), anna))
        rejected(newcomer(genuine.copy(auth = genuine.auth!!.copy(nonce = nonce.copyOf(15))), anna))
    }

    @Test
    fun signedStatesMustComeFromTheirAdmin() {
        val both = sign(state(2, listOf(anna, bea, carl), listOf(anna, bea)), anna)
        val u = sign(state(3, listOf(anna, bea, carl, nele), listOf(anna, bea)), anna, both.certs).update
        // Bea ist selbst Admin, reicht aber Annas Stand weiter: Er gilt nur von Anna (Umschlag = Unterzeichner).
        assertEquals("nicht vom Admin selbst zugestellt", rejected(newcomer(u, bea)).reason)
        accepted(newcomer(u, anna))
        // Ein Mitglied ohne Admin-Rechte reicht ihn weiter: Es ist nicht einmal laut Stand Admin.
        rejected(newcomer(u, carl))
    }

    // ---------------------------------------------------------------- Ernennungen

    @Test
    fun appointedAdminSignsValidly() {
        val s2 = sign(state(2, listOf(anna, bea, carl), listOf(anna, bea)), anna)
        // Anna hat Bea ernannt – die Ernennung steht im Stand.
        assertEquals(1, s2.update.auth!!.certs.size)
        assertArrayEquals(bea.key, s2.update.auth!!.certs.single().admin)
        val beas = trustAfter(s2.update)
        val s3 = sign(state(3, listOf(anna, bea, carl, nele), listOf(anna, bea)), bea, beas.certs).update
        assertTrue(s3.auth!!.certs.isNotEmpty())
        accepted(newcomer(s3, bea))
        // Carl kennt die Gruppe: Bea ist laut seinem Stand Admin.
        accepted(member(s3, bea, known(2, listOf(anna, bea), lastBy = anna)))
    }

    @Test
    fun adminAppointedByAnAdminSignsValidly() {
        val s2 = sign(state(2, listOf(anna, bea, carl), listOf(anna, bea)), anna)
        val beas = trustAfter(s2.update)
        // Bea ernennt Carl.
        val s3 = sign(state(3, listOf(anna, bea, carl), listOf(anna, bea, carl)), bea, beas.certs)
        val carls = trustAfter(s3.update)
        val s4 = sign(state(4, listOf(anna, bea, carl, nele), listOf(anna, bea, carl)), carl, carls.certs).update
        accepted(newcomer(s4, carl))
        val chain = GroupAuth.chainOf(groupId, carl.key, anna.key, s4.auth!!.certs, s4.auth!!.lists)!!
        assertEquals(listOf(carl.hex to bea.hex, bea.hex to anna.hex), chain.map { it.admin.toHex() to it.by.toHex() })

        // Anna setzt Bea ab: Carls Ernennung durch Bea bleibt gültig – Bea war damals Admin.
        val annas = trustAfter(s3.update, trustAfter(s2.update))
        val s5 = sign(state(5, listOf(anna, bea, carl), listOf(anna, carl)), anna, annas.certs)
        assertTrue(s5.unchained.isEmpty())
        val s6 = sign(state(6, listOf(anna, bea, carl, nele), listOf(anna, carl)), carl, trustAfter(s5.update, carls).certs).update
        accepted(newcomer(s6, carl))
    }

    @Test
    fun signingGivesEveryAdminAChain() {
        // Etwa wenn der letzte Admin geht und vorher alle zu Admins macht (ChatRepository.handOverAdmin).
        val everyone = listOf(anna, bea, carl, mallory)
        val s = sign(state(2, everyone, everyone), anna)
        assertTrue(s.unchained.isEmpty())
        for (p in everyone) assertNotNull(p.hex, GroupAuth.chainOf(groupId, p.key, anna.key, s.update.auth!!.certs, emptyList()))
        // Ohne eigene Kette ernennt niemand andere: Mallory (laut eigenem Stand Admin, ohne Ernennung) bringt nichts mit.
        val forged = GroupAuth.sign(state(3, everyone, listOf(mallory)), anna.key, nonce, GroupAuth.Signer(mallory.key, mallory.keys), emptyList(), emptyList())!!
        assertEquals(listOf(mallory.hex), forged.unchained)
        assertTrue(forged.update.auth!!.certs.isEmpty())
        // Ein Admin, der im Stand kein Admin ist, signiert nicht.
        assertNull(GroupAuth.sign(state(3, everyone, listOf(anna)), anna.key, nonce, GroupAuth.Signer(bea.key, bea.keys), s.certs, emptyList()))
    }

    @Test
    fun lastAdminHandsOverEvenIfTheLeaveArrivesFirst() {
        // Anna (einziger Admin) geht und macht vorher alle zu Admins (ChatRepository.handOverAdmin) …
        val handover = sign(state(3, listOf(anna, bea, carl), listOf(anna, bea, carl)), anna).update
        // … bei Carl kommt ihr Weggang zuerst an: Er hat alle Übrigen schon selbst zu Admins gemacht (onGroupLeave), Anna
        // ist keiner mehr. Den Stand übernimmt er nicht, aber die Ernennungen taugen für seine Admins.
        val carlKnows = known(2, listOf(bea, carl), lastBy = anna)
        val d = rejected(member(handover, anna, carlKnows))
        assertTrue(d.chained)
        val carls = GroupTrust(anna.key, nonce).adopt(groupId, handover.auth, carlKnows.admins)
        val byCarl = sign(state(4, listOf(bea, carl, nele), listOf(bea, carl)), carl, carls.certs)
        assertTrue(byCarl.unchained.isEmpty())
        accepted(newcomer(byCarl.update, carl))
        // Unsigniert oder ohne Kette steuert ein abgelehnter Stand nichts bei.
        assertFalse(rejected(member(state(4, listOf(bea, carl, sam), listOf(bea, carl, sam)), sam, carlKnows)).chained)
        val unchained = GroupAuth.sign(state(4, listOf(bea, carl, sam), listOf(sam)), anna.key, nonce, GroupAuth.Signer(sam.key, sam.keys), emptyList(), emptyList())!!
        assertFalse(rejected(member(unchained.update, sam, carlKnows)).chained)
    }

    // ---------------------------------------------------------------- Abgesetzte Admins, Wiederholungen, Widersprüche

    @Test
    fun removedAdminCannotSignAnymore() {
        val s2 = sign(state(2, listOf(anna, bea, carl), listOf(anna, bea)), anna)
        val beas = trustAfter(s2.update)
        // Anna setzt Bea ab (Version 3); Carl hat den Stand.
        val carlKnows = known(3, listOf(anna), lastBy = anna)
        // Bea signiert mit ihrer alten Ernennung weiter und setzt Anna ab: Carl nimmt es nicht an und wird gewarnt.
        val coup = sign(state(4, listOf(anna, bea, carl, sam), listOf(bea)), bea, beas.certs).update
        assertEquals(GroupAuth.Check.Valid(bea.hex, chained = true), GroupAuth.verify(coup, chain = true))
        rejected(member(coup, bea, carlKnows), conflict = true)
        // Schon gewarnt: kein zweites Mal.
        rejected(member(coup, bea, known(3, listOf(anna), lastBy = anna, warned = listOf(bea))), conflict = false)
        // Lässt sie Anna Admin, ist es kein Widerspruch – aber übernommen wird es trotzdem nicht.
        val quiet = sign(state(4, listOf(anna, bea, carl, sam), listOf(anna, bea)), bea, beas.certs).update
        rejected(member(quiet, bea, carlKnows), conflict = false)
        // Ein älterer Stand von Bea aus ihrer Zeit als Admin, verspätet zugestellt: kein Widerspruch.
        rejected(member(sign(state(2, listOf(anna, bea), listOf(bea)), bea, beas.certs).update, bea, carlKnows), conflict = false)
        // Bea ist im eigenen neuen Stand nicht Admin: Dann signiert sie gar nicht erst.
        assertNull(GroupAuth.sign(state(4, listOf(anna, bea, carl), listOf(anna)), anna.key, nonce, GroupAuth.Signer(bea.key, bea.keys), beas.certs, emptyList()))
    }

    @Test
    fun capturedNewcomerIsWarnedByTheRealState() {
        // Restgrenze (docs/grenzen.md): Ein abgesetzter Admin mit alter Ernennung könnte einen Neuling als Erster erreichen …
        val s2 = sign(state(2, listOf(anna, bea, carl), listOf(anna, bea)), anna)
        val fork = sign(state(4, listOf(bea, nele, sam), listOf(bea)), bea, trustAfter(s2.update).certs).update
        accepted(newcomer(fork, bea))
        // … sobald ein neuerer echter Stand kommt, warnt Nele: Bea ist darin kein Admin, Anna in Beas keiner.
        val real = sign(state(5, listOf(anna, carl, nele), listOf(anna)), anna).update
        rejected(member(real, anna, known(4, listOf(bea), lastBy = bea), self = nele), conflict = true)
    }

    @Test
    fun replayedOlderStatesAreRejected() {
        val v4 = sign(state(4, listOf(anna, bea, carl), listOf(anna)), anna).update
        val v5 = sign(state(5, listOf(anna, carl), listOf(anna)), anna).update
        val v6 = sign(state(6, listOf(anna, carl, nele), listOf(anna)), anna).update
        val carlKnows = known(5, listOf(anna), lastBy = anna)
        assertEquals("nicht neuer", rejected(member(v4, anna, carlKnows)).reason)
        assertEquals("nicht neuer", rejected(member(v5, anna, carlKnows)).reason)
        accepted(member(v6, anna, carlKnows))
        // Auch eigene Geräte nehmen nur Neueres.
        rejected(GroupStateRules.decide(v4, anna.hex, anna.hex, known(5, listOf(anna)), own = true, mayAdd = false, now = now))
        // Und keine Versionen weit in der Zukunft (sie blockierten alles Spätere).
        val future = sign(state(now + GroupStateRules.MAX_VERSION_SKEW_MS + 1, listOf(anna, carl), listOf(anna)), anna).update
        assertEquals("Version in der Zukunft", rejected(member(future, anna, carlKnows)).reason)
    }

    // ---------------------------------------------------------------- Mehrgeräte

    @Test
    fun secondaryDeviceOfAnAdminSignsValidly() {
        val annaAccount = TestAccount(anna.keys)
        val tablet = KeyPair.generate()
        val list = annaAccount.signed(version = 2, devices = listOf(annaAccount.self(), annaAccount.device(tablet)))
        // Annas Tablet setzt den Stand – mit Geräteschlüssel und Annas Liste.
        val s = sign(state(2, listOf(anna, bea, nele), listOf(anna, bea)), anna, keys = tablet, list = list).update
        assertArrayEquals(tablet.publicKey, s.auth!!.signer)
        assertEquals(1, s.auth!!.lists.size)
        accepted(newcomer(s, anna))
        // Die Ernennung von Bea hat ebenfalls das Tablet signiert; Bea signiert danach selbst – die Liste geht mit.
        assertArrayEquals(tablet.publicKey, s.auth!!.certs.single().signer)
        val beas = trustAfter(s)
        assertEquals(1, beas.lists.size)
        val byBea = sign(state(3, listOf(anna, bea, nele, carl), listOf(anna, bea)), bea, beas.certs, lists = beas.lists).update
        assertEquals(1, byBea.auth!!.lists.size)
        accepted(newcomer(byBea, bea, self = carl))

        // Signiert Anna später als Konto (Hauptgerät), ersetzt sie die Ernennungen ihres Tablets durch eigene.
        val annas = trustAfter(s)
        val byAnna = sign(state(4, listOf(anna, bea, nele, carl), listOf(anna, bea)), anna, annas.certs, lists = annas.lists)
        assertNull(byAnna.update.auth!!.certs.single().signer)
        assertTrue(byAnna.update.auth!!.lists.isEmpty())
        accepted(newcomer(byAnna.update, anna, self = carl))
    }

    @Test
    fun devicesOutsideTheAdminsListAreRejected() {
        val annaAccount = TestAccount(anna.keys)
        val tablet = KeyPair.generate()
        val u = state(2, listOf(anna, bea, nele), listOf(anna))
        // Liste ohne das Gerät.
        val without = annaAccount.signed(version = 2)
        assertEquals("Gerät gehört nicht zum Admin", rejected(newcomer(sign(u, anna, keys = tablet, list = without).update, anna)).reason)
        // Liste eines anderen Kontos, die das Gerät nennt (Mallory gibt ihr Gerät als Annas aus).
        val malloryAccount = TestAccount(mallory.keys)
        val malloryList = malloryAccount.signed(devices = listOf(malloryAccount.self(), malloryAccount.device(tablet)))
        rejected(newcomer(sign(u, anna, keys = tablet, list = malloryList).update, anna))
        // Gültige Liste, aber hier ist das Gerät inzwischen als widerrufen bekannt.
        val list = annaAccount.signed(version = 2, devices = listOf(annaAccount.self(), annaAccount.device(tablet)))
        val byTablet = sign(u, anna, keys = tablet, list = list).update
        accepted(newcomer(byTablet, anna))
        rejected(newcomer(byTablet, anna, revoked = { it == tablet.publicKey.toHex() }))
        // Liste mit verfälschter Signatur.
        rejected(newcomer(byTablet.copy(auth = byTablet.auth!!.copy(lists = listOf(SignedDeviceList(list.body, ByteArray(64))))), anna))
    }

    // ---------------------------------------------------------------- Anonyme Gruppen, alte Gruppen, eigene Geräte

    @Test
    fun pseudonymAdminInAnonymousGroup() {
        val pseudonym = Person()
        // Anna ernennt das Pseudonym P (anonymes Mitglied) zum Admin; P nimmt Nele auf.
        val s2 = sign(state(2, listOf(anna, pseudonym, carl), listOf(anna, pseudonym), anonymous = listOf(pseudonym)), anna)
        val ps = trustAfter(s2.update)
        val s3 = sign(state(3, listOf(anna, pseudonym, carl, nele), listOf(anna, pseudonym), anonymous = listOf(pseudonym)), pseudonym, ps.certs).update
        accepted(newcomer(s3, pseudonym))
        // P signiert mit seinem eigenen Schlüssel – kein Gerät, keine Geräteliste, nichts verbindet es mit einem Konto.
        assertNull(s3.auth!!.signer)
        assertTrue(s3.auth!!.lists.isEmpty())
        accepted(member(s3, pseudonym, known(2, listOf(anna, pseudonym), lastBy = anna)))
    }

    @Test
    fun olderUnsignedGroupsWorkAsBefore() {
        val old = UUID.randomUUID().toString()
        val u = state(2, listOf(anna, bea, nele), listOf(anna), id = old)
        assertFalse(GroupStateCodec.isSignedId(old))
        accepted(newcomer(u, anna))
        accepted(member(u.copy(version = 3), anna, known(2, listOf(anna), lastBy = anna)))
        // Wie bisher: nur von Admins laut eigenem Stand, nur Neueres, nur wer einen hinzufügen darf.
        rejected(member(u.copy(version = 3), bea, known(2, listOf(anna))))
        rejected(member(u, anna, known(2, listOf(anna))))
        rejected(newcomer(u, anna, mayAdd = false))
        rejected(newcomer(u, anna, self = sam))
        // Vertrauen beim ersten Mal (Restgrenze): Mallory erreicht Nele als Erste …
        val forged = state(3, listOf(mallory, nele, sam), listOf(mallory), id = old)
        accepted(newcomer(forged, mallory))
        // … der echte, neuere Stand von Anna zeigt dann den Widerspruch.
        rejected(member(u.copy(version = 4), anna, known(3, listOf(mallory), lastBy = mallory), self = nele), conflict = true)
        // Eine Signatur ändert in alten Gruppen nichts (sie bindet dort keinen Gründer).
        accepted(newcomer(u.copy(auth = GroupAuthInfo(anna.key, nonce, by = anna.key, sig = ByteArray(64))), anna))
    }

    @Test
    fun ownDevicesNeedNoSignature() {
        // Abgleich der eigenen Geräte: ein zusammengeführter Stand hat keine Signatur über genau diesen Inhalt.
        val merged = state(3, listOf(anna, bea, carl), listOf(anna))
        accepted(GroupStateRules.decide(merged, anna.hex, anna.hex, known(2, listOf(anna)), own = true, mayAdd = false, now = now))
        accepted(GroupStateRules.decide(merged, anna.hex, anna.hex, null, own = true, mayAdd = false, now = now))
    }

    // ---------------------------------------------------------------- Grenzen

    @Test
    fun chainsAreBoundedAndChecked() {
        // Kette Anna → a1 → … → aN, jede Ernennung echt.
        fun chain(n: Int): Pair<List<Person>, List<AdminCert>> {
            val people = List(n) { Person() }
            var by = anna
            val certs = people.map { p -> GroupStateCodec.cert(groupId, p.key, by.key, by.keys).also { by = p } }
            return people to certs
        }
        val (long, longCerts) = chain(GroupAuth.MAX_CHAIN + 1)
        val last = long.last()
        val tooLong = sign(state(9, listOf(anna, last, nele), listOf(anna, last)), last, longCerts)
        // Die Kette ist echt, aber zu lang: Neulinge nehmen nicht an, beim Signieren gilt last als ohne Kette.
        assertEquals(listOf(last.hex), tooLong.unchained)
        rejected(newcomer(tooLong.update, last))
        val (ok, okCerts) = chain(GroupAuth.MAX_CHAIN)
        accepted(newcomer(sign(state(9, listOf(anna, ok.last(), nele), listOf(anna, ok.last())), ok.last(), okCerts).update, ok.last()))
        // Zu viele Ernennungen im Stand.
        val u = sign(state(9, listOf(anna, nele), listOf(anna)), anna).update
        val junk = List(GroupAuth.MAX_CERTS + 1) { GroupStateCodec.cert(groupId, sam.key, mallory.key, mallory.keys, ByteArray(64) { _ -> it.toByte() }) }
        rejected(newcomer(u.copy(auth = u.auth!!.copy(certs = junk)), anna))
    }

    @Test
    fun malformedSignedStatesAreRejected() {
        fun signedState(u: Payload.GroupUpdate) = sign(u, anna).update
        val duplicate = state(2, listOf(anna, bea, nele), listOf(anna)).let { it.copy(members = it.members + GroupMember(bea.key, "Bea2")) }
        assertEquals("Mitglied doppelt", rejected(newcomer(signedState(duplicate), anna)).reason)
        val adminOutside = state(2, listOf(anna, nele), listOf(anna, sam))
        assertEquals("Admin ohne Mitgliedschaft", rejected(newcomer(signedState(adminOutside), anna)).reason)
        val shortKey = state(2, listOf(anna, nele), listOf(anna)).let { it.copy(members = it.members + GroupMember(ByteArray(31), "x")) }
        assertEquals("Schlüssellänge", rejected(newcomer(signedState(shortKey), anna)).reason)
    }

    /** [u] mit anderen Ernennungen, neu signiert von [by] – so prüft der Test nur die Kette, nicht die Signatur des Stands. */
    private fun withCerts(u: Payload.GroupUpdate, by: Person, certs: List<AdminCert>): Payload.GroupUpdate {
        val plain = u.copy(auth = null)
        val sig = GroupStateCodec.signState(plain, by.key, by.keys)
        return plain.copy(auth = GroupAuthInfo(anna.key, nonce, by = by.key, sig = sig, certs = certs))
    }
}
