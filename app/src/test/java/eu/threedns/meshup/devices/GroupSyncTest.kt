package eu.threedns.meshup.devices

import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.GroupMember
import eu.threedns.meshup.mesh.protocol.Hello
import eu.threedns.meshup.mesh.protocol.OwnClockInfo
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.mesh.protocol.PayloadBudget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Mehrgeräte Phase 7: Gruppen-Admin von jedem eigenen Gerät – Zusammenführen gleichzeitiger Admin-Aktionen mit Uhren je
 * Eintrag (Risiko R3), wer den Stand neu an die Mitglieder schickt, doppelte Aufnahme und Beitrittsanfragen.
 */
class GroupSyncTest {
    private val anna = "a".repeat(64) // Konto A (Admin), Hauptgerät A, Zweitgerät B
    private val carl = "c".repeat(64)
    private val dave = "d".repeat(64)
    private val eve = "e".repeat(64)
    private val xena = "f".repeat(64) // anderer Admin (fremdes Konto)

    private fun member(admin: Boolean = false, anonymous: Boolean = false) = GroupSync.Member("", admin, anonymous)

    private fun base() = GroupSync.State(
        name = "Wandern",
        invite = "11".repeat(16),
        members = mapOf(anna to member(admin = true), carl to member()),
    )

    /**
     * Ein eigenes Gerät im Modell: Stand, Uhren und Version – wie IncomingHandler und ChatRepository sie halten. [act] ist eine
     * Admin-Aktion hier (neue Version, Uhren der geänderten Einträge), [receive] ein Abgleich (Payload.OwnGroup) eines anderen
     * eigenen Geräts.
     */
    private class Device(val primary: Boolean, var state: GroupSync.State?, var version: Long, var clocks: Map<String, Long> = emptyMap()) {
        val sent = mutableListOf<Pair<GroupSync.State, Long>>()

        fun act(now: Long, change: (GroupSync.State) -> GroupSync.State): Triple<GroupSync.State, Map<String, Long>, Long> {
            val before = state!!
            val after = change(before)
            version = maxOf(now, version + 1)
            val at = maxOf(version, LogicalClock.next(now, GroupSync.changedItems(before, after).mapNotNull { clocks[it] }.maxOrNull()))
            clocks = clocks + GroupSync.changedItems(before, after).associateWith { at }
            state = after
            sent += after to version
            return Triple(after, clocks, version)
        }

        fun receive(remote: Triple<GroupSync.State, Map<String, Long>, Long>, now: Long): Boolean {
            val (rs, rc, rv) = remote
            val merge = GroupSync.merge(state, clocks, version, rs, rc, rv)
            val rebroadcast = GroupSync.needsRebroadcast(primary, merge.state, state, version, rs, rv)
            state = merge.state
            clocks = merge.clocks
            version = maxOf(version, rv)
            if (rebroadcast) {
                version = maxOf(now, version + 1)
                sent += merge.state to version
            }
            return rebroadcast
        }

        fun snapshot() = Triple(state!!, clocks, version)
    }

    /** Was bei den Mitgliedern gilt: der Stand mit der höchsten Version (unverändertes Gruppenformat). */
    private fun membersSee(vararg devices: Device): GroupSync.State = devices.flatMap { it.sent }.maxBy { it.second }.first

    @Test
    fun concurrentAdditionsOnBothDevicesBothSurvive() {
        val a = Device(primary = true, state = base(), version = 100)
        val b = Device(primary = false, state = base(), version = 100)
        // Gleichzeitig: A nimmt Dave auf, B nimmt Eve auf – ohne voneinander zu wissen.
        val fromA = a.act(1_000) { it.copy(members = it.members + (dave to member())) }
        val fromB = b.act(1_001) { it.copy(members = it.members + (eve to member())) }
        // Bei den Mitgliedern gilt zunächst B (höhere Version) – ohne Dave.
        assertFalse(dave in membersSee(a, b).members)
        // Abgleich in beide Richtungen: beide Geräte haben danach beide.
        assertTrue(a.receive(fromB, 2_000)) // Hauptgerät: dem geltenden Stand fehlt Dave → neu an die Mitglieder
        assertFalse(b.receive(fromA, 2_000)) // Zweitgerät schickt nie neu
        assertEquals(setOf(anna, carl, dave, eve), a.state!!.members.keys)
        assertTrue(a.state!!.sameAs(b.state!!))
        // Und die Mitglieder auch – über den neuen Stand des Hauptgeräts.
        assertEquals(setOf(anna, carl, dave, eve), membersSee(a, b).members.keys)
        // Der neue Stand des Hauptgeräts kommt auch bei B an: nichts ändert sich mehr, niemand schickt erneut.
        assertFalse(b.receive(a.snapshot(), 3_000))
        assertTrue(a.state!!.sameAs(b.state!!))
    }

    @Test
    fun theSameItemChangedOnBothDevicesTheLaterChangeWins() {
        val a = Device(primary = true, state = base(), version = 100)
        val b = Device(primary = false, state = base(), version = 100)
        val fromA = a.act(1_000) { it.copy(name = "Wandern 2026") }
        val fromB = b.act(1_500) { it.copy(name = "Bergtour") }
        a.receive(fromB, 2_000)
        b.receive(fromA, 2_000)
        assertEquals("Bergtour", a.state!!.name)
        assertEquals("Bergtour", b.state!!.name)
        assertEquals("Bergtour", membersSee(a, b).name)
    }

    @Test
    fun aWrongClockOnOneDeviceDoesNotReorderChanges() {
        // B geht eine Stunde nach. A benennt um, B sieht das und benennt danach um: Die spätere Änderung (B) gewinnt trotzdem.
        val a = Device(primary = true, state = base(), version = 100)
        val b = Device(primary = false, state = base(), version = 100)
        val fromA = a.act(10_000_000) { it.copy(name = "Erst") }
        b.receive(fromA, 6_400_000)
        val fromB = b.act(6_400_001) { it.copy(name = "Danach") }
        a.receive(fromB, 10_000_100)
        assertEquals("Danach", a.state!!.name)
        assertEquals("Danach", b.state!!.name)
    }

    @Test
    fun mergingIsIdempotentAndOrderIndependent() {
        val a = Device(primary = true, state = base(), version = 100)
        val b = Device(primary = false, state = base(), version = 100)
        val c = Device(primary = false, state = base(), version = 100)
        val fromB = b.act(1_000) { it.copy(members = it.members - carl, bans = mapOf(carl to "Carl")) }
        val fromC = c.act(1_100) { it.copy(name = "Neu", members = it.members + (dave to member())) }
        // A bekommt erst C, dann B; C bekommt erst B – und alles doppelt.
        a.receive(fromC, 2_000)
        a.receive(fromB, 2_001)
        val afterFirst = a.state
        a.receive(fromB, 2_002)
        a.receive(fromC, 2_003)
        assertEquals(afterFirst, a.state)
        c.receive(fromB, 2_000)
        c.receive(fromB, 2_001)
        assertTrue(a.state!!.sameAs(c.state!!))
        assertEquals(setOf(anna, dave), a.state!!.members.keys)
        assertEquals(setOf(carl), a.state!!.bans.keys)
        assertEquals("Neu", a.state!!.name)
    }

    @Test
    fun aDelayedOwnChangeDoesNotOverrideALaterChangeOfAnotherAdmin() {
        // B entfernt Carl (Uhr 1 000); erst danach nimmt Xena (anderes Konto, Admin) ihn wieder auf – Version 5 000. Bei A ist
        // Xenas Stand da (Uhr der geänderten Einträge = ihre Version); B's Abgleich kommt verspätet.
        val a = Device(primary = true, state = base(), version = 100)
        val b = Device(primary = false, state = base(), version = 100)
        val fromB = b.act(1_000) { it.copy(members = it.members - carl) }
        val xenas = base().copy(members = base().members + (xena to member(admin = true)))
        val changed = GroupSync.changedItems(a.state, xenas) + GroupSync.member(carl)
        a.state = xenas
        a.version = 5_000
        a.clocks = changed.associateWith { 5_000L }
        assertFalse(a.receive(fromB, 6_000))
        assertTrue(carl in a.state!!.members)
    }

    @Test
    fun aDoubleAcceptanceOfTheSameJoinRequestChangesNothing() {
        // Beide Geräte nehmen Carl zugleich auf (getrennt voneinander, etwa ohne Netz): er steht einmal drin, ohne Widerspruch.
        val start = base().copy(members = mapOf(anna to member(admin = true)))
        val a = Device(primary = true, state = start, version = 100)
        val b = Device(primary = false, state = start, version = 100)
        val fromA = a.act(1_000) { it.copy(members = it.members + (carl to GroupSync.Member("Carl", false, false))) }
        val fromB = b.act(1_002) { it.copy(members = it.members + (carl to GroupSync.Member("Carl", false, false))) }
        val mergeA = GroupSync.merge(a.state, a.clocks, a.version, fromB.first, fromB.second, fromB.third)
        assertTrue(mergeA.changed.isEmpty())
        assertTrue(mergeA.keptLocal.isEmpty())
        assertFalse(a.receive(fromB, 2_000))
        assertFalse(b.receive(fromA, 2_000))
        assertEquals(setOf(anna, carl), a.state!!.members.keys)
        assertEquals("Carl", a.state!!.members.getValue(carl).name)
    }

    @Test
    fun onlyThePrimaryResendsAndOnlyWhenSomethingIsMissing() {
        val s = base()
        val more = s.copy(name = "x")
        // Hier liegt der höhere Stand vor, und der zusammengeführte gleicht ihm: nichts zu tun.
        assertFalse(GroupSync.needsRebroadcast(true, s, s, 200, more, 100))
        // Der andere Stand ist höher, dem zusammengeführten fehlt dort etwas: Hauptgerät schickt neu, Zweitgerät nie.
        assertTrue(GroupSync.needsRebroadcast(true, s, s, 100, more, 200))
        assertFalse(GroupSync.needsRebroadcast(false, s, s, 100, more, 200))
        // Neue Gruppe hier (nur der Stand des anderen Geräts): nichts fehlt.
        assertFalse(GroupSync.needsRebroadcast(true, more, null, 0, more, 200))
    }

    @Test
    fun joinRequestsAreDecidedOnce() {
        assertEquals(GroupSync.JoinAction.NOW, GroupSync.joinAction(primary = true, bridged = false))
        // Über die Brücke heißt: Das Hauptgerät hat die Anfrage selbst – es entscheidet.
        assertEquals(GroupSync.JoinAction.PRIMARY_DECIDES, GroupSync.joinAction(primary = false, bridged = true))
        assertEquals(GroupSync.JoinAction.AFTER_DELAY, GroupSync.joinAction(primary = false, bridged = false))
        // Das Hauptgerät war aus und bekommt die Anfrage verspätet: Ein Zweitgerät hat womöglich schon entschieden – kurz warten.
        assertEquals(GroupSync.JoinAction.LATE, GroupSync.joinAction(primary = true, bridged = false, ageMs = 60_000, otherDevices = true))
        assertEquals(GroupSync.JoinAction.NOW, GroupSync.joinAction(primary = true, bridged = false, ageMs = 5_000, otherDevices = true))
        assertEquals(GroupSync.JoinAction.NOW, GroupSync.joinAction(primary = true, bridged = false, ageMs = 60_000, otherDevices = false))
        val now = 10_000_000L
        assertTrue(GroupSync.alreadyDecided(isMember = true, rejectedAt = null, now = now))
        assertTrue(GroupSync.alreadyDecided(isMember = false, rejectedAt = now - 60_000, now = now))
        assertFalse(GroupSync.alreadyDecided(isMember = false, rejectedAt = now - GroupSync.REJECTION_WINDOW_MS, now = now))
        assertFalse(GroupSync.alreadyDecided(isMember = false, rejectedAt = null, now = now))
        // Die Wartezeit des Zweitgeräts reicht für einen Abgleich, ist aber kurz genug, dass niemand lange wartet.
        assertTrue(GroupSync.SECONDARY_JOIN_DELAY_MS in 5_000..60_000)
    }

    @Test
    fun olderMembersAreReachedThroughThePrimary() {
        // Zweitgerät B verwaltet die Gruppe: Ein Mitglied mit älterer Version versteht die Absender-Hülle nicht – der neue Stand
        // (bzw. eine Absage auf eine Beitrittsanfrage) geht ans Hauptgerät, das als Konto neu versiegelt.
        assertTrue(DeviceRouting.viaPrimary(features = 0, devices = 1))
        assertFalse(DeviceRouting.viaPrimary(features = Hello.FEATURES, devices = 1))
        val update = Payload.GroupUpdate("g", "G", emptyList(), emptyList(), 2)
        assertTrue(DeviceRouting.relayable(update))
        assertTrue(DeviceRouting.relayable(Payload.JoinRejected("g", Payload.JoinRejected.BANNED)))
        // Der Abgleich mit Uhren bleibt zwischen den eigenen Geräten – nie an Mitglieder, nie über die Brücke.
        val own = Payload.OwnGroup(update)
        assertTrue(DeviceRouting.ownOnly(own))
        assertFalse(DeviceRouting.relayable(own))
        assertFalse(DeviceRouting.bridgeable(own))
        // Plan: das neue Mitglied direkt, das ältere übers Hauptgerät; der Gruppenstand selbst ist kein Chat-Abgleich.
        val plan = DeviceRouting.chatPlan(listOf(carl, dave), setOf(dave), chat = null, ownDevices = listOf("A"), primary = "A", maxRelay = 40)
        assertEquals(listOf(carl), plan.direct)
        assertEquals(listOf(listOf(dave)), plan.relay)
        assertTrue(plan.ownDevices.isEmpty())
        // Beitrittsanfragen älterer Versionen (ohne Hülle) erreichen nur das Hauptgerät – es reicht sie weiter (sie erscheinen
        // auch auf B), entscheidet aber selbst.
        val request = Payload.JoinRequest("g", ByteArray(16), "Carl", false)
        assertTrue(DeviceRouting.needsBridge(request, ownVersion = 2))
        assertTrue(DeviceRouting.bridgeable(request))
        assertEquals(GroupSync.JoinAction.PRIMARY_DECIDES, GroupSync.joinAction(primary = false, bridged = true))
    }

    @Test
    fun anUnknownGroupIsTakenAsItIs() {
        val remote = base().copy(name = "Neu")
        val merge = GroupSync.merge(null, emptyMap(), 0, remote, mapOf(GroupSync.NAME to 7L, "unsinn" to 9L), 50)
        assertEquals(remote, merge.state)
        assertEquals(mapOf(GroupSync.NAME to 7L), merge.clocks)
    }

    @Test
    fun itemNamesAreValidatedAndClocksFitIntoTheEnvelope() {
        assertTrue(GroupSync.validItem(GroupSync.member(carl)))
        assertTrue(GroupSync.validItem(GroupSync.ban(carl)))
        assertFalse(GroupSync.validItem("g.m.xyz"))
        assertFalse(GroupSync.validItem("setting:readReceipts"))
        // Große Gruppe: 256 Mitglieder, alle mit Uhr, dazu ebenso viele Sperren – passt mit Reserve in einen Umschlag.
        val keys = (0 until 256).map { "%064x".format(it) }
        val update = Payload.GroupUpdate(
            groupId = "0b8a9c1e-1111-4222-8333-944445555666",
            name = "Groß",
            members = keys.map { GroupMember(hex(it), "Mitglied $it") },
            admins = listOf(hex(keys[0])),
            version = 1,
            banned = keys.map { GroupMember(hex(it), "x") },
            invite = ByteArray(16),
        )
        val clocks = keys.flatMap { listOf(OwnClockInfo(GroupSync.member(it), 1_700_000_000_000), OwnClockInfo(GroupSync.ban(it), 1_700_000_000_000)) }
        val own = Payload.Own(chat = update.groupId, inner = Codec.encodePayload(Payload.OwnGroup(update, clocks.take(GroupSync.MAX_CLOCKS), listOf(keys[1]))))
        assertTrue(PayloadBudget.fits(own))
    }

    @Test
    fun namesTravelWithTheWinner() {
        val local = base().copy(members = base().members + (dave to GroupSync.Member("", false, false)))
        val remote = base().copy(members = base().members + (dave to GroupSync.Member("Dave", false, false)))
        val merge = GroupSync.merge(local, emptyMap(), 100, remote, emptyMap(), 100)
        assertEquals("Dave", merge.state.members.getValue(dave).name)
        assertTrue(merge.changed.isEmpty())
        assertNull(merge.state.bannerHash)
    }

    @Test
    fun format2ItemsMergeLikeTheOthers() {
        // Communitys: Beschreibung, „nur Admins senden“ und Community gehen Eintrag für Eintrag mit eigener Uhr.
        assertTrue(GroupSync.validItem(GroupSync.DESCRIPTION))
        assertTrue(GroupSync.validItem(GroupSync.ANNOUNCE))
        assertTrue(GroupSync.validItem(GroupSync.COMMUNITY))
        val a = Device(primary = true, state = base(), version = 100)
        val b = Device(primary = false, state = base(), version = 100)
        val fromA = a.act(200) { it.copy(description = "Wir wandern", announce = true) }
        val fromB = b.act(201) { it.copy(communityId = "c0ffee00-0000-8000-8000-000000000001") }
        a.receive(fromB, 300)
        b.receive(fromA, 301)
        assertEquals(a.state, b.state)
        assertEquals("Wir wandern", a.state!!.description)
        assertEquals(true, a.state!!.announce)
        assertEquals("c0ffee00-0000-8000-8000-000000000001", a.state!!.communityId)
        val round = GroupSync.stateOf(a.state!!.items()) { "" }
        assertEquals(a.state!!.description, round.description)
        assertEquals(false, GroupSync.stateOf(base().copy(announce = false).items()) { "" }.announce)
    }

    private fun hex(s: String) = ByteArray(32) { i -> s.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
}
