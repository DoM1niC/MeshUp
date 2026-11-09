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
 * Netz-Chips (WhatsApp, Signal …) in der gemeinsamen Reihenfolge der Filter-Chips ([ChatFilterOrder], fester Schlüssel
 * `@net:<Netz>`): sortierbar zwischen allen anderen, ausblendbar (nur der Chip), abgeglichen wie die eingebauten über die
 * Konto-Einstellungen (data.AccountSync `chatFilterPos:@net:…`, `chatFilterHidden:@net:…`).
 */
class ChatFilterNetworksTest {
    private val family = "0b8a9c1e-1111-4222-8333-944445555666"
    private val work = "1b8a9c1e-1111-4222-8333-944445555666"
    private val unread = ChatFilterOrder.UNREAD
    private val favorites = ChatFilterOrder.FAVORITES
    private val groups = ChatFilterOrder.GROUPS
    private val wa = ChatFilterOrder.netKey("whatsapp")
    private val sig = ChatFilterOrder.netKey("signal")
    private val tg = ChatFilterOrder.netKey("telegram")
    private val nets = listOf("whatsapp", "signal")

    /** Listen wie in der Datenbank: angelegt zur Uhrzeit (Zahl = Zeitpunkt). */
    private val lists = listOf(family to 1_700_000_000_000L, work to 1_700_000_100_000L)

    /** Reihenfolge nach dem Anwenden von [moves] (Netze [networks]). */
    private fun after(lists: List<Pair<String, Long>>, stored: Map<String, Long>, moves: ChatFilterOrder.Moves, networks: List<String> = nets): List<String> {
        val l = lists.map { (id, p) -> id to (moves.lists[id] ?: p) }
        return ChatFilterOrder.order(l, stored + moves.fixed, networks)
    }

    @Test
    fun keysOfNetworkChips() {
        assertEquals("@net:whatsapp", wa)
        assertEquals("whatsapp", ChatFilterOrder.networkOf(wa))
        assertTrue(ChatFilterOrder.isNetwork(wa) && ChatFilterOrder.isFixed(wa) && ChatFilterOrder.validKey(wa))
        assertFalse(ChatFilterOrder.isBuiltin(wa))
        // Nur Kennungen wie an den Chats (networks.NetIds): klein, Buchstaben und Ziffern.
        for (bad in listOf("@net:", "@net:WhatsApp", "@net:what sapp", "@net:a:b", "net:whatsapp", "@whatsapp")) {
            assertNull(bad, ChatFilterOrder.networkOf(bad))
            assertFalse(bad, ChatFilterOrder.validKey(bad))
        }
    }

    @Test
    fun withoutStoredNumbersNetworksStayBehindTheListsAsBefore() {
        assertEquals(listOf(unread, favorites, groups, family, work, wa, sig), ChatFilterOrder.order(lists, emptyMap(), nets))
        // In der Reihenfolge, in der die Chatliste die Netze nennt; doppelte und kaputte fallen weg.
        assertEquals(
            listOf(unread, favorites, groups, family, work, sig, wa),
            ChatFilterOrder.order(lists, emptyMap(), listOf("signal", "whatsapp", "signal", "Bad!", "")),
        )
        // Ohne Netze wie bisher; ohne Listen direkt hinter den eingebauten.
        assertEquals(listOf(unread, favorites, groups, family, work), ChatFilterOrder.order(lists, emptyMap()))
        assertEquals(listOf(unread, favorites, groups, wa), ChatFilterOrder.order(emptyList(), emptyMap(), listOf("whatsapp")))
        // Auch hinter einem eingebauten, den jemand ans Ende geschoben hat.
        val far = mapOf(unread to 1_700_000_500_000L)
        assertEquals(listOf(favorites, groups, family, work, unread, wa, sig), ChatFilterOrder.order(lists, far, nets))
    }

    @Test
    fun aNetworkMovesBeforeUnreadAndOnlyItGetsANumber() {
        val wanted = listOf(wa, unread, favorites, groups, family, work, sig)
        val moves = ChatFilterOrder.reorder(lists, emptyMap(), wanted, nets)
        assertEquals(setOf(wa), moves.fixed.keys)
        assertTrue(moves.lists.isEmpty())
        assertTrue(moves.fixed.getValue(wa) < ChatFilterOrder.defaultPosition(unread))
        assertEquals(wanted, after(lists, emptyMap(), moves))
        // Ein Netz, das neu Chats bekommt, steht hinten – auch hinter Signal ohne Zahl.
        assertEquals(wanted + tg, after(lists, emptyMap(), moves, nets + "telegram"))
    }

    @Test
    fun networksBetweenListsAndBuiltins() {
        val wanted = listOf(unread, sig, favorites, family, wa, groups, work)
        val moves = ChatFilterOrder.reorder(lists, emptyMap(), wanted, nets)
        assertEquals(wanted, after(lists, emptyMap(), moves))
        // Schon so: nichts.
        val stored = moves.fixed
        val l = lists.map { (id, p) -> id to (moves.lists[id] ?: p) }
        assertTrue(ChatFilterOrder.reorder(l, stored, wanted, nets).isEmpty())
    }

    @Test
    fun listsMovingAmongThemselvesLeaveNetworksWithoutNumber() {
        val wanted = listOf(unread, favorites, groups, work, family, wa, sig)
        val moves = ChatFilterOrder.reorder(lists, emptyMap(), wanted, nets)
        assertTrue(moves.fixed.isEmpty())
        assertEquals(setOf(family), moves.lists.keys)
        assertEquals(wanted, after(lists, emptyMap(), moves))
    }

    @Test
    fun somethingBehindTheNetworksGivesThemTheirNumbersSoTheyStay() {
        // Liste „Arbeit“ ganz ans Ende: Die Netze ohne Zahl bekommen ihre (sonst rückten sie wieder dahinter).
        val wanted = listOf(unread, favorites, groups, family, wa, sig, work)
        val moves = ChatFilterOrder.reorder(lists, emptyMap(), wanted, nets)
        assertEquals(setOf(wa, sig), moves.fixed.keys)
        assertEquals(setOf(work), moves.lists.keys)
        assertEquals(wanted, after(lists, emptyMap(), moves))
        // Eine neue Liste kommt hinter alle Chips.
        val stored = moves.fixed
        val l = lists.map { (id, p) -> id to (moves.lists[id] ?: p) }
        val now = 1_700_000_200_000L
        val fresh = "2b8a9c1e-1111-4222-8333-944445555666" to ChatFilterOrder.newPosition(now, l.map { it.second }, stored)
        assertEquals(wanted + fresh.first, ChatFilterOrder.order(l + fresh, stored, nets))
        // Die beiden Netze ohne Zahl tauschen: richtig, egal welches die Zahl bekommt.
        val swapped = listOf(unread, favorites, groups, family, work, sig, wa)
        assertEquals(swapped, after(lists, emptyMap(), ChatFilterOrder.reorder(lists, emptyMap(), swapped, nets)))
    }

    @Test
    fun aLevel54ComputerOrdersWithoutNetworksAndTheyKeepTheirPlace() {
        // WhatsApp steht vorn, Signal (ohne Zahl) hinten; der Computer kennt keine Netz-Chips und schiebt „Familie“ vor „Ungelesen“.
        val stored = mapOf(wa to ChatFilterOrder.DEFAULT_BASE - 4096)
        assertEquals(listOf(wa, unread, favorites, groups, family, work, sig), ChatFilterOrder.order(lists, stored, nets))
        val moves = ChatFilterOrder.reorder(lists, stored, listOf(family, unread, favorites, groups, work), nets)
        assertTrue(moves.fixed.isEmpty())
        assertEquals(setOf(family), moves.lists.keys)
        assertEquals(listOf(wa, family, unread, favorites, groups, work, sig), after(lists, stored, moves))
        // Ältere Geräte ordnen nur die Listen (ChatListSync.reorder) – die Netze bleiben, wo sie sind.
        val listMoves = ChatListSync.reorder(lists, listOf(work, family))
        val l = lists.map { (id, p) -> id to (listMoves[id] ?: p) }
        assertEquals(listOf(wa, unread, favorites, groups, work, family, sig), ChatFilterOrder.order(l, stored, nets))
    }

    @Test
    fun networksWithoutChatsHaveNoChipButKeepTheirNumber() {
        val stored = mapOf(tg to 5L)
        assertEquals(listOf(unread, favorites, groups, family, work, wa, sig), ChatFilterOrder.order(lists, stored, nets))
        // Netze ohne Chats in der Reihenfolge fallen weg.
        val moves = ChatFilterOrder.reorder(lists, stored, listOf(tg, sig, unread, favorites, groups, family, work, wa), nets)
        assertFalse(tg in moves.fixed)
        assertEquals(listOf(sig, unread, favorites, groups, family, work, wa), after(lists, stored, moves))
        // Bekommt Telegram wieder Chats, steht es an seinem alten Platz.
        assertEquals(tg, ChatFilterOrder.order(lists, stored, nets + "telegram")[3])
    }

    @Test
    fun hiddenNetworkChipsAndASelectedOneFallsBackToAll() {
        val order = ChatFilterOrder.order(lists, emptyMap(), nets)
        assertEquals(listOf(unread, favorites, family, work, sig), ChatFilterOrder.visible(order, setOf(wa, groups)))
        assertNull(ChatFilterOrder.effective(wa, setOf(wa)))
        assertEquals(sig, ChatFilterOrder.effective(sig, setOf(wa)))
        // Gespeichert werden nur eingebaute und gültige Netze.
        assertEquals(setOf(groups, wa), ChatFilterOrder.cleanHidden(setOf(wa, "@net:Bad", "@net:", family, groups, "@archiv")))
    }

    @Test
    fun storedTextCarriesNetworksAndStaysBounded() {
        val positions = mapOf(unread to -5L, wa to 7L, sig to 1_700_000_050_000L)
        assertEquals(positions, ChatFilterOrder.decodePositions(ChatFilterOrder.encodePositions(positions)))
        assertEquals(mapOf(wa to 3L), ChatFilterOrder.decodePositions(setOf("@net:whatsapp=3", "@net:Bad=4", "@net:=5", "@net:x=y")))
        val many = (0 until ChatFilterOrder.MAX_NETWORKS + 10).associate { ChatFilterOrder.netKey("n$it") to it.toLong() } + (groups to 1L)
        val decoded = ChatFilterOrder.decodePositions(ChatFilterOrder.encodePositions(many))
        assertEquals(ChatFilterOrder.MAX_NETWORKS, decoded.keys.count { ChatFilterOrder.isNetwork(it) })
        assertEquals(1L, decoded[groups])
        assertEquals(ChatFilterOrder.MAX_NETWORKS + 1, ChatFilterOrder.cleanHidden(many.keys).size)
    }

    @Test
    fun newListsGoBehindAMovedNetwork() {
        val now = 1_700_000_200_000L
        assertEquals(now + 11, ChatFilterOrder.newPosition(now, lists.map { it.second }, mapOf(wa to now + 10)))
        assertEquals(now, ChatFilterOrder.newPosition(now, lists.map { it.second }, mapOf(wa to -5L)))
    }

    // ------------------------------------------------------------ Abgleich über die Konto-Einstellungen

    @Test
    fun orderAndHiddenOfANetworkAreAccountSettings() {
        assertTrue(AccountSync.isSynced("chatFilterPos:@net:whatsapp"))
        assertTrue(AccountSync.isSynced("chatFilterHidden:@net:signal"))
        assertFalse(AccountSync.isSynced("chatFilterPos:@net:"))
        assertFalse(AccountSync.isSynced("chatFilterHidden:@net:Bad"))
        // Ohne gespeicherte Zahl geht nichts mit – das Netz steht überall hinten.
        assertNull(AccountSync.encode(AppSettings(), AccountSync.filterPosKey(wa)))
        assertEquals("0", AccountSync.encode(AppSettings(), AccountSync.filterHiddenKey(wa)))
        val changed = AppSettings(chatFilterPositions = mapOf(wa to -42L), chatFiltersHidden = setOf(sig))
        val keys = listOf(AccountSync.filterPosKey(wa), AccountSync.filterHiddenKey(wa), AccountSync.filterHiddenKey(sig))
        var target = AppSettings()
        for (key in keys) target = AccountSync.decode(target, key, AccountSync.encode(changed, key)!!)!!
        assertEquals(changed.chatFilterPositions, target.chatFilterPositions)
        assertEquals(changed.chatFiltersHidden, target.chatFiltersHidden)
        assertNull(AccountSync.decode(AppSettings(), AccountSync.filterPosKey(wa), "vorn"))
    }

    @Test
    fun theLaterChangeWinsPerNetworkAndUnknownNamesAreIgnored() {
        // Handy A blendet WhatsApp aus, Handy B schiebt zugleich Signal nach vorn – beides gilt überall.
        val fromA = OwnSettingInfo(AccountSync.filterHiddenKey(wa), "1", 10)
        val fromB = OwnSettingInfo(AccountSync.filterPosKey(sig), "-99", 10)
        val onA = AccountSync.apply(AppSettings(chatFiltersHidden = setOf(wa)), listOf(fromB), clock = { null }).settings
        val onB = AccountSync.apply(AppSettings(chatFilterPositions = mapOf(sig to -99L)), listOf(fromA), clock = { null }).settings
        assertEquals(onA.chatFiltersHidden, onB.chatFiltersHidden)
        assertEquals(onA.chatFilterPositions, onB.chatFilterPositions)
        // Eine ältere Änderung holt WhatsApp nicht zurück.
        val clocks = mapOf(AccountSync.filterHiddenKey(wa) to 10L)
        assertTrue(AccountSync.apply(onA, listOf(OwnSettingInfo(AccountSync.filterHiddenKey(wa), "0", 9)), clock = { clocks[it] }).won.isEmpty())
        // Kaputte Netz-Namen (etwa von einer späteren Version) werden überlesen.
        val applied = AccountSync.apply(AppSettings(), listOf(OwnSettingInfo("chatFilterPos:@net:Neu!", "5", 5)), clock = { null })
        assertTrue(applied.won.isEmpty())
        assertEquals(AppSettings(), applied.settings)
    }

    @Test
    fun pairingCarriesNetworkChips() {
        val json = Json { ignoreUnknownKeys = true }
        val a = AccountSettings(chatFilterPositions = mapOf(unread to 5L, wa to -3L), chatFiltersHidden = setOf(groups, sig))
        assertEquals(a, json.decodeFromString<AccountSettings>(json.encodeToString(a)))
        // Ein älteres Gerät liest die Netze wie unbekannte Schlüssel und lässt sie weg (es kennt nur eingebaute) – hier die
        // umgekehrte Richtung: Gespeichertes ohne Netze bleibt gültig.
        assertEquals(mapOf(unread to 5L), ChatFilterOrder.decodePositions(setOf("@unread=5")))
    }
}
