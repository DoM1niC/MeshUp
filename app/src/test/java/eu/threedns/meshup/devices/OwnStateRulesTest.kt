package eu.threedns.meshup.devices

import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.AccountSync
import eu.threedns.meshup.data.AppSettings
import eu.threedns.meshup.data.LocalIdentity
import eu.threedns.meshup.data.ThemeMode
import eu.threedns.meshup.data.db.ContactEntity
import eu.threedns.meshup.mesh.protocol.DeviceKind
import eu.threedns.meshup.mesh.protocol.DeviceListCodec
import eu.threedns.meshup.mesh.protocol.Payload
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Uhren im RAM – wie own_clocks. */
class MemoryClocks : OwnClocks {
    val map = HashMap<String, Long>()
    var writes = 0
    override suspend fun get(item: String): Long? = map[item]
    override suspend fun set(items: Collection<String>, at: Long) {
        writes++
        items.forEach { map[it] = at }
    }
}

/**
 * Mehrgeräte Phase 4: Zustandsabgleich der eigenen Geräte – je Wert gewinnt die letzte Änderung nach der logischen Uhr,
 * auch bei falsch gehenden Geräteuhren; derselbe Abgleich zweimal ändert nichts; ohne weitere Geräte entsteht nichts.
 */
class OwnStateRulesTest {
    private val key = KeyPair.generate().publicKey.toHex()
    private fun contact(saved: Boolean = false) = ContactEntity(key = key, name = "Max", saved = saved, createdAt = 1)

    // ---------------------------------------------------------------- Kontakte

    @Test
    fun aContactSavedOnOneDeviceIsSavedOnTheOther() = runBlocking {
        val clocks = MemoryClocks()
        val e = Payload.OwnContact(key, at = 100, saved = true, name = "Max Muster")
        // Unbekannt: neu mit dem Namen aus dem Abgleich, gespeichert.
        val update = OwnStateRules.applyContact(key, null, e, clocks, now = 5, maxName = 64)!!
        assertTrue(update.contact.saved)
        assertEquals("Max Muster", update.contact.name)
        assertEquals(setOf(OwnStateRules.contactItem(key, OwnStateRules.SAVED)), update.items)
        // Bekannt („Nicht in deinen Kontakten“): gespeichert, der eigene Name bleibt.
        val known = OwnStateRules.applyContact(key, contact(), e, clocks, now = 5, maxName = 64)!!
        assertTrue(known.contact.saved)
        assertEquals("Max", known.contact.name)
    }

    @Test
    fun theSameContactEventTwiceChangesNothing() = runBlocking {
        val clocks = MemoryClocks()
        val e = Payload.OwnContact(key, at = 100, alias = "Chef", blocked = true)
        val first = OwnStateRules.applyContact(key, contact(saved = true), e, clocks, 5, 64)!!
        clocks.set(first.items, e.at)
        assertEquals("Chef", first.contact.alias)
        assertTrue(first.contact.blocked)
        assertNull(OwnStateRules.applyContact(key, first.contact, e, clocks, 5, 64))
    }

    @Test
    fun anOlderChangeNeverOvertakesANewerOne() = runBlocking {
        val clocks = MemoryClocks()
        val newer = Payload.OwnContact(key, at = 200, alias = "Neu")
        val applied = OwnStateRules.applyContact(key, contact(true), newer, clocks, 5, 64)!!
        clocks.set(applied.items, newer.at)
        // Kommt die ältere Umbenennung danach an, bleibt die neuere.
        assertNull(OwnStateRules.applyContact(key, applied.contact, Payload.OwnContact(key, at = 150, alias = "Alt"), clocks, 5, 64))
        // Gleichzeitige Änderungen an verschiedenen Feldern gelten beide.
        val blocked = OwnStateRules.applyContact(key, applied.contact, Payload.OwnContact(key, at = 150, blocked = true), clocks, 5, 64)!!
        assertTrue(blocked.contact.blocked)
        assertEquals("Neu", blocked.contact.alias)
        // Alias "" = entfernt.
        val cleared = OwnStateRules.applyContact(key, blocked.contact, Payload.OwnContact(key, at = 300, alias = ""), clocks, 5, 64)!!
        assertNull(cleared.contact.alias)
    }

    @Test
    fun aDeviceWhoseClockIsBehindStillWinsWithItsLaterChange() = runBlocking {
        // A (Uhr richtig) benennt um um 1000; B (Uhr eine Stunde nach) hat das übernommen und benennt danach um.
        val a = MemoryClocks()
        val b = MemoryClocks()
        val eventsA = OwnEvents(a, hasOthers = { true }, now = { 1_000_000 })
        val eventsB = OwnEvents(b, hasOthers = { true }, now = { 1_000_000 - 3_600_000 })
        val first = eventsA.contact(key, "Max", alias = "Erst")!!
        OwnStateRules.applyContact(key, contact(true), first, b, 0, 64)!!.let { b.set(it.items, first.at) }
        val second = eventsB.contact(key, "Max", alias = "Danach")!!
        // B kennt A's Zeitstempel und gibt seiner Änderung einen späteren – A übernimmt sie.
        assertTrue(second.at > first.at)
        val onA = OwnStateRules.applyContact(key, contact(true).copy(alias = "Erst"), second, a, 0, 64)
        assertEquals("Danach", onA!!.contact.alias)
    }

    // ---------------------------------------------------------------- Chats

    @Test
    fun chatSwitchesFollowTheLatestChange() = runBlocking {
        val clocks = MemoryClocks()
        val chat = key
        val muted = Payload.OwnChat(chat, at = 10, muted = true, pinned = true)
        val u = OwnStateRules.chatUpdate(muted, clocks)!!
        assertEquals(true, u.muted)
        assertEquals(true, u.pinned)
        assertNull(u.favorite)
        assertFalse(u.clear)
        clocks.set(u.items, muted.at)
        // Doppelt: nichts. Älteres „nicht stumm“: nichts. Neueres: gilt.
        assertNull(OwnStateRules.chatUpdate(muted, clocks))
        assertNull(OwnStateRules.chatUpdate(Payload.OwnChat(chat, at = 9, muted = false), clocks))
        assertEquals(false, OwnStateRules.chatUpdate(Payload.OwnChat(chat, at = 11, muted = false), clocks)!!.muted)
    }

    @Test
    fun clearingIsAppliedOnceAndKeepsWhatCameLater() = runBlocking {
        val clocks = MemoryClocks()
        val clear = Payload.OwnChat(key, at = 50, cleared = 50, upTo = "m9")
        val u = OwnStateRules.chatUpdate(clear, clocks)!!
        assertTrue(u.clear)
        assertFalse(u.delete)
        clocks.set(u.items, clear.at)
        assertNull(OwnStateRules.chatUpdate(clear, clocks))
        // Gelöscht heißt zugleich geleert.
        assertTrue(OwnStateRules.chatUpdate(Payload.OwnChat(key, at = 60, cleared = 60, deleted = true), clocks)!!.delete)
        // Bis zur letzten Nachricht, wie sie hier steht – sonst bis zum Zeitpunkt des Leerens, nie in die Zukunft.
        assertEquals(700L, OwnStateRules.clearCutoff(700, cleared = 900, now = 1000))
        assertEquals(900L, OwnStateRules.clearCutoff(null, cleared = 900, now = 1000))
        assertEquals(1000L, OwnStateRules.clearCutoff(null, cleared = 5000, now = 1000))
    }

    // ---------------------------------------------------------------- Reihenfolge: Abgleich vor der Nachricht

    @Test
    fun readBeforeTheMessageArrivedMeansNoNotification() {
        assertEquals(OwnPending.NONE, OwnPending.arrival(emptyList()))
        val read = OwnPending.arrival(listOf(OwnPending.READ))
        assertTrue(read.read)
        assertFalse(read.drop)
        assertFalse(read.opened)
        // Abgespielt bzw. geöffnet heißt auch gelesen.
        val opened = OwnPending.arrival(listOf(OwnPending.OPENED))
        assertTrue(opened.read && opened.opened)
        // Für mich gelöscht: kommt gar nicht erst dazu.
        assertTrue(OwnPending.arrival(listOf(OwnPending.READ, OwnPending.DELETED)).drop)
    }

    // ---------------------------------------------------------------- Häkchen

    @Test
    fun deliveryReceiptsAreCollectedPerRecipient() {
        val batch = OwnReceiptBatch(maxIds = 2, maxRecipients = 2)
        val anna = KeyPair.generate().publicKey.toHex()
        val ben = KeyPair.generate().publicKey.toHex()
        val carl = KeyPair.generate().publicKey.toHex()
        assertTrue(batch.add("m1", anna))
        assertFalse(batch.add("m1", ben))
        batch.add("m2", anna)
        batch.add("m3", anna)
        batch.add("m1", carl)
        batch.add("m1", anna) // doppelt
        val first = batch.drain(at = 7)
        // Höchstens zwei Empfänger mit je zwei Nachrichten je Umschlag – der Rest kommt mit dem nächsten.
        assertEquals(listOf(anna, ben), first.map { it.recipient })
        assertEquals(listOf("m1", "m2"), first[0].ids)
        assertTrue(first.all { it.delivered == 7L && it.read == 0L })
        assertFalse(batch.isEmpty())
        val second = batch.drain(at = 8)
        assertEquals(setOf(anna to listOf("m3"), carl to listOf("m1")), second.map { it.recipient to it.ids }.toSet())
        assertTrue(batch.isEmpty())
        assertTrue(batch.add("m4", ben))
    }

    // ---------------------------------------------------------------- Ein Gerät: kein Verkehr

    @Test
    fun singleDeviceUsersSendNothingAndStoreNoClock() = runBlocking {
        val account = KeyPair.generate()
        val lists = DeviceLists(MemoryDeviceListStore(), LocalIdentity.primary(account), DeviceKind.PHONE, CoroutineScope(Dispatchers.Unconfined), send = { _, _, _ -> true })
        lists.ensureOwn()
        val clocks = MemoryClocks()
        val events = OwnEvents(clocks, hasOthers = { lists.otherOwnDevices().isNotEmpty() })
        assertNull(events.contact(key, "Max", saved = true))
        assertNull(events.chat(key, muted = true))
        assertNull(events.cleared(key, "m1", deleted = false))
        assertNull(events.settings(AppSettings(), listOf(AccountSync.READ_RECEIPTS)))
        assertNull(events.profile())
        // Nachrichtendauer: dieselben Bytes wie bisher (at = 0).
        assertEquals(0L, events.timer(key))
        assertEquals(0, clocks.writes)

        // Mit einem zweiten Gerät gehen die Ereignisse raus.
        val tablet = KeyPair.generate()
        lists.addDevice(tablet.publicKey.toHex(), DeviceKind.TABLET, DeviceListCodec.proof(tablet.privateKey, account.publicKey))
        assertNotNull(events.contact(key, "Max", saved = true))
        assertTrue(clocks.writes > 0)
    }

    @Test
    fun eventsCarryAClockThatNeverGoesBack() = runBlocking {
        val clocks = MemoryClocks()
        var now = 1000L
        val events = OwnEvents(clocks, hasOthers = { true }, now = { now })
        val first = events.chat(key, pinned = true)!!
        assertEquals(1000L, first.at)
        // Die Uhr springt zurück: trotzdem ein späterer Zeitstempel.
        now = 500
        val second = events.chat(key, pinned = false)!!
        assertEquals(1001L, second.at)
        // Felder ohne Wert ändern nichts.
        assertNull(events.chat(key))
        assertNull(events.contact(key, "Max"))
        // Leeren und Löschen: eine Uhr, mit der letzten Nachricht.
        val cleared = events.cleared(key, "m7", deleted = true)!!
        assertEquals("m7", cleared.upTo)
        assertTrue(cleared.deleted)
        assertEquals(cleared.at, cleared.cleared)
    }

    @Test
    fun ownStoriesAreMirroredWithoutAChat() {
        val tablet = KeyPair.generate().publicKey.toHex()
        val contacts = List(3) { KeyPair.generate().publicKey.toHex() }
        // Status: kein Chat, aber abgleichen – die anderen eigenen Geräte zeigen ihn als eigenen.
        val story = DeviceRouting.chatPlan(contacts, emptySet(), chat = null, ownDevices = listOf(tablet), primary = key, maxRelay = 40, mirror = true)
        assertEquals(listOf(tablet), story.ownDevices)
        assertEquals(contacts, story.direct)
        // Ohne Abgleich (wie bisher ohne Chat): nichts an die eigenen Geräte.
        assertTrue(DeviceRouting.chatPlan(contacts, emptySet(), chat = null, ownDevices = listOf(tablet), primary = key, maxRelay = 40).ownDevices.isEmpty())
    }

    @Test
    fun deviceOnlySettingsAreNeverSent() = runBlocking {
        val events = OwnEvents(MemoryClocks(), hasOthers = { true })
        val s = AppSettings(theme = ThemeMode.DARK, readReceipts = false)
        // Design, Transporte, Push, App-Sperre, Medienqualität: kein Abgleich.
        assertNull(events.settings(s, listOf("theme", "lanEnabled", "pushEnabled", "appLock", "mediaQuality", "wallpaperPath", "notifications")))
        val sent = events.settings(s, listOf("theme", AccountSync.READ_RECEIPTS))!!
        assertEquals(listOf(AccountSync.READ_RECEIPTS), sent.entries.map { it.key })
        assertEquals("0", sent.entries.single().value)
    }
}
