package eu.threedns.meshup.devices

import eu.threedns.meshup.data.AccountSettings
import eu.threedns.meshup.data.AccountSync
import eu.threedns.meshup.data.AppSettings
import eu.threedns.meshup.mesh.protocol.OwnSettingInfo
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Alle Filter-Chips sortierbar wie bei WhatsApp ([ChatFilterOrder]): „Ungelesen“, „Favoriten“, „Gruppen“ und die eigenen Listen
 * in einer Reihenfolge nach „Alle“, eingebaute ausblendbar, abgeglichen über die Konto-Einstellungen (data.AccountSync).
 */
class ChatFilterOrderTest {
    private val family = "0b8a9c1e-1111-4222-8333-944445555666"
    private val work = "1b8a9c1e-1111-4222-8333-944445555666"
    private val unread = ChatFilterOrder.UNREAD
    private val favorites = ChatFilterOrder.FAVORITES
    private val groups = ChatFilterOrder.GROUPS

    /** Listen wie in der Datenbank: angelegt zur Uhrzeit (Zahl = Zeitpunkt). */
    private val lists = listOf(family to 1_700_000_000_000L, work to 1_700_000_100_000L)

    /** Reihenfolge nach dem Anwenden von [moves]. */
    private fun after(lists: List<Pair<String, Long>>, stored: Map<String, Long>, moves: ChatFilterOrder.Moves): List<String> {
        val l = lists.map { (id, p) -> id to (moves.lists[id] ?: p) }
        return ChatFilterOrder.order(l, stored + moves.builtin)
    }

    @Test
    fun withoutAnyChangeTheBuiltinFiltersComeFirstAsBefore() {
        assertEquals(listOf(unread, favorites, groups, family, work), ChatFilterOrder.order(lists, emptyMap()))
        // Auch Listen, die nach einer Neunummerierung kleine Zahlen tragen, stehen hinter den eingebauten.
        assertEquals(listOf(unread, favorites, groups, "a", "b"), ChatFilterOrder.order(listOf("a" to 1024L, "b" to 2048L), emptyMap()))
        assertEquals(listOf(unread, favorites, groups), ChatFilterOrder.order(emptyList(), emptyMap()))
    }

    @Test
    fun aSingleListCanMoveBeforeUnreadAndOnlyItGetsANewNumber() {
        // Der Fall vom Testhandy: eine eigene Liste vor „Ungelesen“.
        val one = listOf(family to 1_700_000_000_000L)
        val moves = ChatFilterOrder.reorder(one, emptyMap(), listOf(family, unread, favorites, groups))
        assertEquals(setOf(family), moves.lists.keys)
        assertTrue(moves.builtin.isEmpty())
        assertTrue(moves.lists.getValue(family) < ChatFilterOrder.defaultPosition(unread))
        assertEquals(listOf(family, unread, favorites, groups), after(one, emptyMap(), moves))
    }

    @Test
    fun builtinFiltersMoveBetweenListsAndOnlyTheyGetANewNumber() {
        val moves = ChatFilterOrder.reorder(lists, emptyMap(), listOf(favorites, family, unread, work, groups))
        assertEquals(listOf(favorites, family, unread, work, groups), after(lists, emptyMap(), moves))
        // Die Listen bleiben, wo sie sind (ältere Geräte sehen dieselbe Reihenfolge der Listen).
        assertTrue(moves.lists.isEmpty())
        assertEquals(setOf(unread, groups), moves.builtin.keys)
        // Schon so: nichts.
        assertTrue(ChatFilterOrder.reorder(lists, emptyMap(), listOf(unread, favorites, groups, family, work)).isEmpty())
    }

    @Test
    fun storedNumbersWinOverTheDefaultAndUnknownKeysFallAway() {
        val stored = mapOf(groups to 1_700_000_050_000L)
        assertEquals(listOf(unread, favorites, family, groups, work), ChatFilterOrder.order(lists, stored))
        val moves = ChatFilterOrder.reorder(lists, stored, listOf(work, "@archiv", "kaputt"))
        assertEquals(listOf(work, unread, favorites, family, groups), after(lists, stored, moves))
    }

    @Test
    fun newListsGoBehindEverythingEvenBehindAMovedBuiltin() {
        val now = 1_700_000_200_000L
        assertEquals(now, ChatFilterOrder.newPosition(now, lists.map { it.second }, emptyMap()))
        val far = mapOf(groups to now + 5_000)
        assertEquals(now + 5_001, ChatFilterOrder.newPosition(now, lists.map { it.second }, far))
    }

    @Test
    fun hiddenFiltersAreNoChipsAndASelectedOneFallsBackToAll() {
        val order = listOf(family, unread, favorites, groups, work)
        assertEquals(listOf(family, unread, work), ChatFilterOrder.visible(order, setOf(favorites, groups)))
        // Eigene Listen lassen sich nicht ausblenden (man löscht sie).
        assertEquals(order, ChatFilterOrder.visible(order, setOf(family)))
        assertEquals(groups, ChatFilterOrder.effective(groups, setOf(unread)))
        assertNull(ChatFilterOrder.effective(groups, setOf(groups)))
        assertNull(ChatFilterOrder.effective(null, setOf(groups)))
    }

    @Test
    fun storedTextSurvivesAndBrokenEntriesFallAway() {
        val positions = mapOf(unread to -5L, groups to 1_700_000_050_000L)
        assertEquals(positions, ChatFilterOrder.decodePositions(ChatFilterOrder.encodePositions(positions + (family to 3L))))
        assertEquals(mapOf(unread to 7L), ChatFilterOrder.decodePositions(setOf("@unread=7", "@groups=x", "@archiv=3", "kaputt")))
        assertEquals(emptyMap<String, Long>(), ChatFilterOrder.decodePositions(null))
        assertEquals(setOf(groups), ChatFilterOrder.cleanHidden(setOf(groups, "@archiv", family)))
        assertTrue(ChatFilterOrder.validKey(unread) && ChatFilterOrder.validKey(family))
        assertFalse(ChatFilterOrder.validKey("@archiv") || ChatFilterOrder.validKey("list:x"))
    }

    // ------------------------------------------------------------ Abgleich über die Konto-Einstellungen

    @Test
    fun orderAndHiddenAreAccountSettingsPerFilter() {
        for (f in ChatFilterOrder.BUILTIN) {
            assertTrue(AccountSync.isSynced(AccountSync.filterPosKey(f)))
            assertTrue(AccountSync.isSynced(AccountSync.filterHiddenKey(f)))
        }
        assertFalse(AccountSync.isSynced(AccountSync.filterPosKey("@archiv")))
        assertFalse(AccountSync.isSynced(AccountSync.filterHiddenKey(family)))
        // Nie verschoben: die Standardzahl geht mit – auf jedem Gerät dieselbe.
        assertEquals(ChatFilterOrder.defaultPosition(favorites).toString(), AccountSync.encode(AppSettings(), AccountSync.filterPosKey(favorites)))
        val changed = AppSettings(chatFilterPositions = mapOf(unread to 42L, groups to -7L), chatFiltersHidden = setOf(favorites))
        var target = AppSettings()
        for (key in AccountSync.FILTER_KEYS) target = AccountSync.decode(target, key, AccountSync.encode(changed, key)!!)!!
        assertEquals(changed.chatFiltersHidden, target.chatFiltersHidden)
        assertEquals(ChatFilterOrder.positions(changed.chatFilterPositions), ChatFilterOrder.positions(target.chatFilterPositions))
        assertNull(AccountSync.decode(AppSettings(), AccountSync.filterPosKey(unread), "vorn"))
        assertNull(AccountSync.decode(AppSettings(), AccountSync.filterHiddenKey(unread), "ja"))
    }

    @Test
    fun theLaterChangeWinsPerFilterAndDifferentFiltersBothApply() {
        // Handy A blendet „Gruppen“ aus, Handy B schiebt zugleich „Ungelesen“ – beides gilt überall.
        val fromA = OwnSettingInfo(AccountSync.filterHiddenKey(groups), "1", 10)
        val fromB = OwnSettingInfo(AccountSync.filterPosKey(unread), "99", 10)
        val onA = AccountSync.apply(AppSettings(chatFiltersHidden = setOf(groups)), listOf(fromB), clock = { null }).settings
        val onB = AccountSync.apply(AppSettings(chatFilterPositions = mapOf(unread to 99L)), listOf(fromA), clock = { null }).settings
        assertEquals(onA.chatFiltersHidden, onB.chatFiltersHidden)
        assertEquals(onA.chatFilterPositions, onB.chatFilterPositions)
        // Eine ältere Änderung, die noch unterwegs war, holt „Gruppen“ nicht zurück.
        val clocks = mapOf(AccountSync.filterHiddenKey(groups) to 10L)
        val stale = AccountSync.apply(onA, listOf(OwnSettingInfo(AccountSync.filterHiddenKey(groups), "0", 9)), clock = { clocks[it] })
        assertTrue(stale.won.isEmpty())
        assertEquals(setOf(groups), stale.settings.chatFiltersHidden)
        val later = AccountSync.apply(onA, listOf(OwnSettingInfo(AccountSync.filterHiddenKey(groups), "0", 11)), clock = { clocks[it] })
        assertEquals(emptySet<String>(), later.settings.chatFiltersHidden)
    }

    @Test
    fun olderDataKeepsItsListOrderAndUnknownNamesAreIgnored() {
        // Ältere Geräte (und Computer der Stufe 53) ordnen nur die Listen (ChatListSync.reorder): Deren Reihenfolge gilt auch
        // hier, die eingebauten behalten ihre Zahl.
        val stored = mapOf(groups to 1_700_000_050_000L)
        val listMoves = ChatListSync.reorder(lists, listOf(work, family))
        val l = lists.map { (id, p) -> id to (listMoves[id] ?: p) }
        val combined = ChatFilterOrder.order(l, stored)
        assertEquals(listOf(work, family), combined.filter { !ChatFilterOrder.isBuiltin(it) })
        assertEquals(listOf(unread, favorites), combined.take(2))
        assertTrue(ChatFilterOrder.reorder(l, stored, combined).isEmpty())
        // Gar keine gespeicherten Zahlen (Daten von vor dieser Version): die eingebauten vorn, die Listen nach ihrer Zahl.
        assertEquals(listOf(unread, favorites, groups, work, family), ChatFilterOrder.order(l, emptyMap()))
        // Ein Name einer späteren Version (etwa ein neuer eingebauter Filter) wird überlesen.
        val applied = AccountSync.apply(AppSettings(), listOf(OwnSettingInfo(AccountSync.filterPosKey("@archiv"), "5", 5)), clock = { null })
        assertTrue(applied.won.isEmpty())
        assertEquals(AppSettings(), applied.settings)
    }

    @Test
    fun pairingCarriesTheFiltersAndOlderPairingFilesHaveNone() {
        val json = Json { ignoreUnknownKeys = true }
        val a = AccountSettings(chatFilterPositions = mapOf(unread to 5L), chatFiltersHidden = setOf(groups))
        assertEquals(a, json.decodeFromString<AccountSettings>(json.encodeToString(a)))
        // Kopplungsdatei eines älteren Hauptgeräts: ohne die Felder – Standard (eingebaute vorn, keiner ausgeblendet).
        val old = json.decodeFromString<AccountSettings>("""{"name":"Anna","readReceipts":false}""")
        assertTrue(old.chatFilterPositions.isEmpty() && old.chatFiltersHidden.isEmpty())
    }
}
