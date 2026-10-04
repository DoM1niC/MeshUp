package eu.threedns.meshup.networks

import eu.threedns.meshup.data.db.NetLoginEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * Blaue Haken in Netz-Gruppen erst, wenn alle gelesen haben ([NetReceipts.joinedAt], [NetReceipts.newestReadByAll], eigene
 * weitere Nummern). Die Prüfung je Nachricht macht in der App eine Abfrage (ReceiptDao.netGroupUnread); hier steht [Group]
 * für sie – mit derselben Regel: Es zählt, wer beim Senden schon dabei war und nicht man selbst ist, und gelesen hat, wer
 * diese oder eine spätere eigene Nachricht gelesen hat.
 */
class NetGroupReadsTest {
    private val bridge = "ac8bed5d4f00aa11ac8bed5d4f00aa11ac8bed5d4f00aa11ac8bed5d4f00aa11"
    private val me = "11".repeat(32)
    private val anna = "x:ac8bed5d:whatsapp:lid-111"
    private val ben = "x:ac8bed5d:whatsapp:lid-222"
    private val carl = "x:ac8bed5d:whatsapp:lid-333"
    private val dora = "x:ac8bed5d:whatsapp:lid-444"
    private val t0 = 1_760_000_000_000L
    private val min = 60_000L

    /** Gruppe wie in der Datenbank: Mitglied → joinedAt, ausgenommene Schlüssel, je Mitglied die neueste gelesene eigene Nachricht. */
    private class Group(val members: Map<String, Long>, val excluded: Set<String>) {
        val reads = mutableMapOf<String, Long>()
        var checks = 0

        fun read(key: String, upTo: Long) {
            reads[key] = maxOf(reads[key] ?: Long.MIN_VALUE, upTo)
        }

        fun readByAll(t: Long): Boolean {
            checks++
            return members.filter { (key, joined) -> key !in excluded && joined < t }.keys.all { (reads[it] ?: Long.MIN_VALUE) >= t }
        }
    }

    private fun Group.blueUpTo(pending: List<Long>): Long? = runBlocking { NetReceipts.newestReadByAll(pending) { readByAll(it) } }

    // ------------------------------------------------------------ Wer zählt

    @Test
    fun blueOnlyAfterTheLastOtherMemberRead() {
        val g = Group(mapOf(me to 0L, anna to 0L, ben to 0L, carl to 0L), excluded = setOf(me))
        val pending = listOf(t0, t0 + min)
        g.read(anna, t0 + min)
        assertNull(g.blueUpTo(pending))
        g.read(ben, t0 + min)
        assertNull(g.blueUpTo(pending))
        // Carl hat erst die ältere gelesen: die ist blau, die neuere noch nicht.
        g.read(carl, t0)
        assertEquals(t0, g.blueUpTo(pending))
        g.read(carl, t0 + min)
        assertEquals(t0 + min, g.blueUpTo(pending))
    }

    @Test
    fun memberWithoutReadReceiptsKeepsItGreyForever() {
        // Wie bei WhatsApp: Wer Lesebestätigungen ausgeschaltet hat, meldet nie etwas – dann wird es nie blau.
        val g = Group(mapOf(me to 0L, anna to 0L, ben to 0L), excluded = setOf(me))
        g.read(anna, t0 + 10 * min)
        assertNull(g.blueUpTo(listOf(t0, t0 + min, t0 + 2 * min)))
    }

    @Test
    fun readingALaterMessageCoversTheEarlierOnes() {
        val g = Group(mapOf(me to 0L, anna to 0L, ben to 0L), excluded = setOf(me))
        g.read(anna, t0 + 5 * min)
        g.read(ben, t0 + 5 * min)
        assertEquals(t0 + 5 * min, g.blueUpTo(listOf(t0, t0 + 2 * min, t0 + 5 * min)))
    }

    @Test
    fun membersWhoJoinedAfterSendingDoNotCount() {
        // Dora kam dazu, als t0 + 1 min die neueste Nachricht war: Für t0 und t0 + 1 min zählt sie nicht, für später schon.
        val g = Group(mapOf(me to 0L, anna to 0L, dora to t0 + min), excluded = setOf(me))
        val pending = listOf(t0, t0 + min, t0 + 2 * min)
        g.read(anna, t0 + 2 * min)
        assertEquals(t0 + min, g.blueUpTo(pending))
        g.read(dora, t0 + 2 * min)
        assertEquals(t0 + 2 * min, g.blueUpTo(pending))
    }

    @Test
    fun ownFurtherNumbersDoNotCount() {
        // Ein zweites eigenes WhatsApp in derselben Gruppe liest nicht „für die anderen“ – es zählt gar nicht.
        val second = NetIds.ghost(bridge, "whatsapp", "@whatsapp_4915112345678:${NetIds.SERVER}")
        val g = Group(mapOf(me to 0L, anna to 0L, second to 0L), excluded = setOf(me, second))
        g.read(anna, t0)
        assertEquals(t0, g.blueUpTo(listOf(t0)))
    }

    @Test
    fun nothingPendingNothingToDo() {
        val g = Group(mapOf(me to 0L, anna to 0L), excluded = setOf(me))
        assertNull(g.blueUpTo(emptyList()))
        assertEquals(0, g.checks)
    }

    // ------------------------------------------------------------ Suche

    @Test
    fun searchHalvesAndAgreesWithCheckingEveryMessage() {
        val random = Random(4711)
        repeat(300) {
            val others = (1..random.nextInt(1, 40)).map { "x:ac8bed5d:whatsapp:lid-$it" }
            val pending = (0 until random.nextInt(0, NetReceipts.MAX_MESSAGES + 1)).map { t0 + it * min }
            val joined = others.associateWith { if (random.nextInt(4) == 0) t0 + random.nextInt(0, pending.size + 1) * min else 0L }
            val g = Group(joined + (me to 0L), excluded = setOf(me))
            for (key in others) if (random.nextInt(10) > 0) g.read(key, t0 + random.nextInt(0, pending.size + 1) * min)
            val expected = pending.sortedDescending().firstOrNull { g.readByAll(it) }
            g.checks = 0
            assertEquals(expected, g.blueUpTo(pending.shuffled(random)))
            assertTrue("${g.checks} Prüfungen", g.checks <= 8)
        }
    }

    // ------------------------------------------------------------ Seit wann jemand zählt

    @Test
    fun firstMemberListCountsEveryoneFromTheStart() {
        assertEquals(mapOf(anna to 0L, ben to 0L), NetReceipts.joinedAt(emptyMap(), listOf(anna, ben), mark = t0))
    }

    @Test
    fun newMembersCountFromTheNewestMessageOnOthersKeepTheirTime() {
        val previous = mapOf(me to 0L, anna to 0L, ben to t0 - min)
        // Carl kommt dazu, Ben bleibt mit seinem Wert, Anna ist gegangen (fällt weg).
        assertEquals(mapOf(me to 0L, ben to t0 - min, carl to t0), NetReceipts.joinedAt(previous, listOf(me, ben, carl), mark = t0))
        // Wer geht und wiederkommt, zählt ab dem neuen Beitritt.
        assertEquals(mapOf(me to 0L, anna to t0 + min), NetReceipts.joinedAt(mapOf(me to 0L), listOf(me, anna), mark = t0 + min))
    }

    // ------------------------------------------------------------ Eigene weitere Nummern

    private fun login(id: String, network: String = "whatsapp", profile: String? = null) =
        NetLoginEntity(bridgeKey = bridge, loginId = id, network = network, remoteProfile = profile, state = "CONNECTED", updatedAt = t0)

    @Test
    fun ownLoginsAsGhostsAndPhoneNumbers() {
        val logins = listOf(login("4915112345678", profile = "+49 151 12345678"), login("dominic", network = "telegram", profile = "@dominic"))
        val ghosts = NetReceipts.ownLoginGhosts(logins)
        assertEquals(
            listOf("whatsapp" to "@whatsapp_4915112345678:${NetIds.SERVER}", "telegram" to "@telegram_dominic:${NetIds.SERVER}"),
            ghosts,
        )
        // Als x:-ID wie die Mitglieder der Gruppe (Networks.onChat).
        assertEquals("x:ac8bed5d:whatsapp:4915112345678", NetIds.ghost(bridge, ghosts[0].first, ghosts[0].second))
        // Nummer des Logins und Login-ID aus Ziffern ergeben dieselbe Kennung; ein Benutzername ist keine Nummer.
        assertEquals(listOf("tel:+4915112345678"), NetReceipts.ownPhoneIdentifiers(logins))
        assertEquals(emptyList<String>(), NetReceipts.ownLoginGhosts(listOf(login(""))))
    }
}
