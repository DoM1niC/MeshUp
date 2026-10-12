package eu.threedns.meshup.devices

import eu.threedns.meshup.data.Stickers
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.mesh.protocol.OwnStickerFavorite
import eu.threedns.meshup.mesh.protocol.OwnStickerPack
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Abgleich der eigenen Sticker-Sammlung ([StickerSyncRules]): je Wert gewinnt die letzte Änderung (Anlegen/Löschen, Name,
 * Sticker samt Reihenfolge, Reihenfolge der Pakete, Favorit), Gelöschtes bleibt gelöscht, der Erstabgleich führt zusammen statt
 * zu ersetzen, alles ist idempotent.
 */
class StickerSyncRulesTest {
    private val a = "a".repeat(64)
    private val b = "b".repeat(64)
    private val c = "c".repeat(64)

    private fun local(vararg items: String, name: String = "Katzen") = StickerSyncRules.LocalPack("p1", name, null, items.toList())

    private suspend fun MemoryClocks.apply(u: StickerSyncRules.PackUpdate?) {
        u?.clocks?.forEach { (item, at) -> set(listOf(item), at) }
    }

    @Test
    fun aNewPackIsCreatedWithItsClocks() = runBlocking {
        val clocks = MemoryClocks()
        val e = OwnStickerPack("p1", at = 10, name = " Katzen ", nameAt = 10, items = listOf(a, b.uppercase(), a, "kein"), itemsAt = 10)
        val u = StickerSyncRules.applyPack(e, null, clocks, merge = false)!!
        assertTrue(u.create)
        assertEquals("Katzen", u.name)
        assertEquals("ungültige und doppelte fallen weg", listOf(a, b), u.items)
        assertEquals(10L, u.clocks[StickerSyncRules.packItem("p1")])
        assertEquals(10L, u.clocks[StickerSyncRules.packItemsItem("p1")])
        clocks.apply(u)
        // Dasselbe noch einmal (Paket steht jetzt hier): nichts zu tun.
        assertNull(StickerSyncRules.applyPack(e, local(a, b), clocks, merge = false))
        assertNull("ungültige Paket-ID", StickerSyncRules.applyPack(e.copy(id = "a:b"), null, clocks, merge = false))
    }

    @Test
    fun renameAndItemsFollowTheLatestChange() = runBlocking {
        val clocks = MemoryClocks()
        clocks.set(listOf(StickerSyncRules.packItem("p1"), StickerSyncRules.packNameItem("p1"), StickerSyncRules.packItemsItem("p1")), 20)
        val older = OwnStickerPack("p1", at = 5, name = "Alt", nameAt = 15, items = listOf(c), itemsAt = 15)
        assertNull(StickerSyncRules.applyPack(older, local(a, b), clocks, merge = false))
        val newer = OwnStickerPack("p1", at = 5, name = "Hunde", nameAt = 25, items = listOf(b, a), itemsAt = 25)
        val u = StickerSyncRules.applyPack(newer, local(a, b), clocks, merge = false)!!
        assertTrue(u.rename)
        assertEquals("Hunde", u.name)
        assertEquals("Reihenfolge zählt", listOf(b, a), u.items)
        assertFalse(u.echo)
        clocks.apply(u)
        // Gleiche Uhr = schon bekannt.
        assertNull(StickerSyncRules.applyPack(newer, local(b, a, name = "Hunde"), clocks, merge = false))
        // Nur die Sticker neuer: Name bleibt.
        val items = StickerSyncRules.applyPack(newer.copy(name = "Vögel", nameAt = 25, items = listOf(a), itemsAt = 30), local(b, a, name = "Hunde"), clocks, merge = false)!!
        assertFalse(items.rename)
        assertEquals(listOf(a), items.items)
    }

    @Test
    fun deletedStaysDeletedUntilCreatedLaterElsewhere() = runBlocking {
        val clocks = MemoryClocks()
        val delete = OwnStickerPack("p1", at = 30, deleted = true)
        val u = StickerSyncRules.applyPack(delete, local(a), clocks, merge = false)!!
        assertTrue(u.delete)
        clocks.apply(u)
        // Ein älterer Stand von dort (angelegt vor dem Löschen) bringt es nicht zurück – das Löschen geht zurück.
        val stale = StickerSyncRules.applyPack(OwnStickerPack("p1", at = 20, name = "Katzen", items = listOf(a)), null, clocks, merge = false)!!
        assertFalse(stale.create)
        assertTrue(stale.echoDelete)
        // Ebenso im Erstabgleich.
        assertTrue(StickerSyncRules.applyPack(OwnStickerPack("p1", at = 0, name = "Katzen", items = listOf(a)), null, clocks, merge = true)!!.echoDelete)
        // Später wieder angelegt (etwa ein geteiltes Paket noch einmal hinzugefügt): gilt.
        assertTrue(StickerSyncRules.applyPack(OwnStickerPack("p1", at = 40, name = "Katzen", items = listOf(a)), null, clocks, merge = false)!!.create)
        // Ein älteres Löschen ändert nichts; im Erstabgleich gibt es kein Löschen.
        assertNull(StickerSyncRules.applyPack(delete.copy(at = 25), local(a), clocks, merge = false))
        assertNull(StickerSyncRules.applyPack(delete.copy(at = 99), local(a), clocks, merge = true))
    }

    @Test
    fun firstSyncMergesInsteadOfReplacing() = runBlocking {
        val clocks = MemoryClocks()
        // Beide Geräte haben das Paket aus der Kopplung, jedes hat seither etwas anderes hineingetan (ohne Uhren).
        val theirs = OwnStickerPack("p1", at = 0, name = "Kätzchen", items = listOf(a, c))
        val u = StickerSyncRules.applyPack(theirs, local(a, b), clocks, merge = true)!!
        assertEquals("Reihenfolge von dort, dahinter, was nur hier ist", listOf(a, c, b), u.items)
        assertFalse("im Erstabgleich bleibt der eigene Name", u.rename)
        assertTrue("hier ist mehr als dort: zurück", u.echo)
        // Hat das andere Gerät schon alles: nichts zurück.
        val same = StickerSyncRules.applyPack(theirs.copy(items = listOf(a, b, c)), local(a, b), clocks, merge = true)!!
        assertEquals(listOf(a, b, c), same.items)
        assertFalse(same.echo)
        // Hier schon alles: keine Änderung, aber zurück (dort fehlt etwas).
        val subset = StickerSyncRules.applyPack(theirs.copy(items = listOf(a)), local(a, b), clocks, merge = true)!!
        assertNull(subset.items)
        assertTrue(subset.echo)
        assertEquals(listOf(a, b), StickerSyncRules.mergeItems(listOf(a, b), listOf(b, a)))
    }

    @Test
    fun packOrderAndFavorites() = runBlocking {
        assertEquals(listOf("p3", "p1", "p2", "p4"), StickerSyncRules.applyOrder(listOf("p3", "x", "p1"), listOf("p1", "p2", "p3", "p4")))
        val clocks = MemoryClocks()
        assertEquals(50L, StickerSyncRules.applyFavorite(OwnStickerFavorite(a, 50, true), clocks))
        clocks.set(listOf(StickerSyncRules.favoriteItem(a)), 50)
        assertNull("überholt", StickerSyncRules.applyFavorite(OwnStickerFavorite(a, 40, false), clocks))
        assertEquals(0L, StickerSyncRules.applyFavorite(OwnStickerFavorite(a, 60, false), clocks))
        assertNull("ungültige ID", StickerSyncRules.applyFavorite(OwnStickerFavorite("x", 60, true), clocks))
    }

    @Test
    fun clockNamesAreRecognized() {
        assertEquals("p1", StickerSyncRules.packOf(StickerSyncRules.packItem("p1")))
        assertEquals("p1", StickerSyncRules.packOf(StickerSyncRules.packNameItem("p1")))
        assertEquals("p1", StickerSyncRules.packOf(StickerSyncRules.packItemsItem("p1")))
        assertEquals(a, StickerSyncRules.favoriteOf(StickerSyncRules.favoriteItem(a)))
        assertTrue(StickerSyncRules.isItem(StickerSyncRules.ORDER))
        assertFalse("das Merkzeichen vergleicht der Lückenfüller nicht", StickerSyncRules.isItem(StickerSyncRules.SNAPSHOT))
        assertFalse(StickerSyncRules.isItem("chat:x:pinned"))
        assertNull(StickerSyncRules.packOf("stickerpacks:order"))
        assertEquals(Stickers.MAX_PER_PACK, StickerSyncRules.cleanItems((0 until 200).map { "%064x".format(it) }).size)
    }

    @Test
    fun packMessagesWaitForADirectConnectionInTheGapFiller() {
        assertFalse(GapRules.textOnly(MessageKind.STICKER_PACK))
        assertTrue(GapRules.textOnly(MessageKind.CONTACT))
        assertEquals(PairingArchive.MediaCopy.AS_IS, PairingArchive.mediaCopy("media/m1-abc.stickers", MessageKind.STICKER_PACK))
    }
}
