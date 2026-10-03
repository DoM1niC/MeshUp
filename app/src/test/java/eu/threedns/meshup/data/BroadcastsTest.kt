package eu.threedns.meshup.data

import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.data.db.MessageStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import java.util.UUID
import javax.xml.parsers.DocumentBuilderFactory

/** Broadcast-Listen: Verteilung an die Empfänger (Kopien und ihre Verbindung zum Original) und Sammelstatus. */
class BroadcastsTest {
    private val me = "a".repeat(64)
    private val anna = "1".repeat(64)
    private val ben = "2".repeat(64)
    private val carl = "3".repeat(64)
    private val day = 24 * 3600_000L

    /** Wie IncomingHandler.MESSAGE_ID – das nimmt jede Version an. */
    private val messageId = Regex("^[A-Za-z0-9-]{1,64}$")

    /** So sieht die ID jeder selbst geschriebenen Nachricht aus. */
    private val ordinaryId = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")

    private fun master(id: String = UUID.randomUUID().toString(), replyTo: String? = null) = MessageEntity(
        id = id,
        broadcastId = id,
        conversationId = UUID.randomUUID().toString(),
        senderKey = me,
        outgoing = true,
        kind = MessageKind.IMAGE,
        text = "Hallo zusammen",
        mediaPath = "/data/media/x.jpg",
        mediaWidth = 800,
        mediaHeight = 600,
        replyToId = replyTo,
        timestamp = 1_000L,
        sentAt = 1_000L,
        status = MessageStatus.PENDING,
        linkImagePath = "/data/media/x_link.jpg",
        albumId = "album-1",
        albumIndex = 2,
        starredAt = 5L,
    )

    @Test
    fun copiesHaveOrdinaryIdsAndLeadBackToTheOriginal() {
        val m = master()
        val copies = listOf(anna, ben, carl).map { Broadcasts.copyOf(m, it, 0, null) }
        copies.forEach {
            // Eine zufällige ID wie jede andere Nachricht – beim Empfänger fällt nichts auf.
            assertTrue("${it.id} ist keine gewöhnliche Nachrichten-ID", ordinaryId.matches(it.id))
            assertTrue(messageId.matches(it.id))
            assertFalse(it.id.startsWith(m.id))
            // Nur in der eigenen Datenbank: die Verbindung zum Original.
            assertEquals(m.id, it.broadcastId)
            assertEquals(m.id, Broadcasts.masterIdOf(it))
        }
        assertEquals(3, copies.map { it.id }.toSet().size)
        // Das Original selbst ist keine Kopie.
        assertNull(Broadcasts.masterIdOf(m))
        assertEquals("fest", Broadcasts.copyOf(m, anna, 0, null, id = "fest").id)
    }

    @Test
    fun ordinaryMessagesBelongToNoBroadcast() {
        val plain = master().copy(broadcastId = null)
        assertFalse(Broadcasts.isCopy(plain))
        assertNull(Broadcasts.masterIdOf(plain))
        assertFalse(Broadcasts.isCopy(plain.copy(id = "x", conversationId = anna)))
    }

    @Test
    fun megaphoneOnlyOnOwnCopyInItsDirectChat() {
        val m = master()
        val copy = Broadcasts.copyOf(m, anna, 0, null)
        assertTrue(Broadcasts.isCopy(copy))
        // Beim Empfänger ist es eine ganz normale eingehende Nachricht (ohne Verbindung zu irgendwas).
        assertFalse(Broadcasts.isCopy(copy.copy(outgoing = false)))
        assertFalse(Broadcasts.isCopy(m))
    }

    @Test
    fun quotesPointToTheRecipientsOwnCopy() {
        val quoted = master()
        val copies = listOf(anna, ben).map { Broadcasts.copyOf(quoted, it, 0, null) }
        val gone = Broadcasts.copyOf(quoted, carl, 0, null).copy(deleted = true)
        val byRecipient = Broadcasts.copiesByRecipient(listOf(quoted) + copies + gone)
        assertEquals(mapOf(anna to copies[0].id, ben to copies[1].id), byRecipient)
        // Die Antwort auf das Original zitiert bei Anna ihre Kopie, bei Carl (gelöscht) nichts.
        val reply = master(replyTo = quoted.id)
        assertEquals(copies[0].id, Broadcasts.copyOf(reply, anna, 0, byRecipient[anna]).replyToId)
        assertNull(Broadcasts.copyOf(reply, carl, 0, byRecipient[carl]).replyToId)
    }

    @Test
    fun targetsSkipBlockedOwnDuplicateAndInvalidKeys() {
        val blocked = setOf(ben)
        val list = listOf(carl, anna, ben, me, anna, "kein-schlüssel", carl)
        assertEquals(listOf(carl, anna), Broadcasts.targets(list, blocked) { it == me })
        assertEquals(emptyList<String>(), Broadcasts.targets(listOf(ben), blocked) { false })
    }

    @Test
    fun atMost256Recipients() {
        val many = (0 until 300).map { i -> i.toString(16).padStart(64, '0') }
        val targets = Broadcasts.targets(many, emptySet()) { false }
        assertEquals(Broadcasts.MAX_RECIPIENTS, targets.size)
        assertEquals(many.take(256), targets)
    }

    @Test
    fun copyIsAnOrdinaryDirectMessage() {
        val m = master(replyTo = UUID.randomUUID().toString())
        val quote = UUID.randomUUID().toString()
        val copy = Broadcasts.copyOf(m, anna, 7 * day, quote)
        assertNotEquals(m.id, copy.id)
        // Der Einzelchat hat den Schlüssel des Empfängers als ID.
        assertEquals(anna, copy.conversationId)
        assertEquals(quote, copy.replyToId)
        // Selbstlöschend nach der Einstellung des Einzelchats, nicht der Liste.
        assertEquals(m.sentAt + 7 * day, copy.expiresAt)
        assertEquals(0L, Broadcasts.copyOf(m, anna, 0, null).expiresAt)
        assertEquals(MessageStatus.PENDING, copy.status)
        // Gleicher Inhalt, gleiche Zeit – und dieselben Dateien (sie liegen nur einmal auf der Platte).
        assertEquals(m.text, copy.text)
        assertEquals(m.kind, copy.kind)
        assertEquals(m.timestamp, copy.timestamp)
        assertEquals(m.sentAt, copy.sentAt)
        assertEquals(m.albumId, copy.albumId)
        assertEquals(m.albumIndex, copy.albumIndex)
        assertTrue(copy.outgoing)
        assertEquals(m.mediaPath, copy.mediaPath)
        assertEquals(m.linkImagePath, copy.linkImagePath)
        assertEquals(0L, copy.starredAt)
    }

    @Test
    fun distributionGivesEachRecipientItsOwnTraceableCopy() {
        val m = master()
        val recipients = Broadcasts.targets(listOf(anna, ben, carl, me), blocked = setOf(carl)) { it == me }
        val copies = recipients.map { Broadcasts.copyOf(m, it, 0, null) }
        assertEquals(listOf(anna, ben), copies.map { it.conversationId })
        assertEquals(copies.size, copies.map { it.id }.toSet().size)
        copies.forEach {
            assertEquals(m.id, it.broadcastId)
            assertTrue(Broadcasts.isCopy(it))
        }
        assertEquals(mapOf(anna to copies[0].id, ben to copies[1].id), Broadcasts.copiesByRecipient(copies + m))
    }

    @Test
    fun aggregateIsTheWeakestState() {
        val s = MessageStatus
        assertNull(Broadcasts.aggregate(emptyList()))
        assertEquals(s.PENDING, Broadcasts.aggregate(listOf(s.PENDING, s.PENDING)))
        assertEquals(s.PENDING, Broadcasts.aggregate(listOf(s.READ, s.PENDING)))
        assertEquals(s.SENT, Broadcasts.aggregate(listOf(s.SENT, s.DELIVERED, s.READ)))
        assertEquals(s.DELIVERED, Broadcasts.aggregate(listOf(s.DELIVERED, s.READ)))
        assertEquals(s.READ, Broadcasts.aggregate(listOf(s.READ, s.READ, s.READ)))
        assertEquals(s.READ, Broadcasts.aggregate(listOf(s.READ)))
    }

    @Test
    fun aFailedCopyShowsOnTheOriginal() {
        val s = MessageStatus
        assertEquals(s.FAILED, Broadcasts.aggregate(listOf(s.READ, s.FAILED)))
        assertEquals(s.FAILED, Broadcasts.aggregate(listOf(s.FAILED)))
        // Nach dem erneuten Senden wartet die Kopie wieder – das Original auch.
        assertEquals(s.PENDING, Broadcasts.aggregate(listOf(s.READ, s.PENDING)))
    }

    @Test
    fun receiptsOfTheCopiesDriveTheOriginal() {
        // Ablauf wie im Mesh: unterwegs → bei allen angekommen → einer liest → alle haben gelesen.
        val s = MessageStatus
        val steps = listOf(
            listOf(s.PENDING, s.PENDING, s.PENDING) to s.PENDING,
            listOf(s.SENT, s.SENT, s.PENDING) to s.PENDING,
            listOf(s.SENT, s.SENT, s.SENT) to s.SENT,
            listOf(s.DELIVERED, s.DELIVERED, s.SENT) to s.SENT,
            listOf(s.DELIVERED, s.DELIVERED, s.DELIVERED) to s.DELIVERED,
            listOf(s.READ, s.DELIVERED, s.DELIVERED) to s.DELIVERED,
            listOf(s.READ, s.READ, s.READ) to s.READ,
        )
        steps.forEach { (copies, expected) -> assertEquals(copies.toString(), expected, Broadcasts.aggregate(copies)) }
    }

    @Test
    fun automaticNameCountsRecipients() {
        val de = ResourceTexts.GERMAN
        val en = ResourceTexts.ENGLISH
        assertEquals("3\u00A0Empfänger", Broadcasts.title(null, 3, de))
        assertEquals("1\u00A0Empfänger", Broadcasts.title("  ", 1, de))
        assertEquals("1\u00A0recipient", Broadcasts.title(null, 1, en))
        assertEquals("256\u00A0recipients", Broadcasts.title(null, 256, en))
        assertEquals("Familie", Broadcasts.title(" Familie ", 3, de))
        assertEquals("Anna, ben, Carl", Broadcasts.recipientLine(listOf("Carl", "ben", "Anna")))
    }

    @Test
    fun systemTextsInBothLanguages() {
        assertEquals("Du hast eine Broadcast-Liste mit 3 Empfängern erstellt", ResourceTexts.GERMAN.plural(eu.threedns.meshup.R.plurals.bc_sys_created, 3, 3))
        assertEquals("You created a broadcast list with 1 recipient", ResourceTexts.ENGLISH.plural(eu.threedns.meshup.R.plurals.bc_sys_created, 1, 1))
        assertEquals("Du hast Anna hinzugefügt", ResourceTexts.GERMAN.get(eu.threedns.meshup.R.string.bc_sys_added, "Anna"))
    }

    @Test
    fun stringsMatchInBothLanguages() {
        val en = strings("values")
        val de = strings("values-de")
        assertEquals(en.keys, de.keys)
        en.keys.forEach { assertTrue("$it ohne Präfix bc_", it.startsWith("bc_")) }
        en.forEach { (name, text) -> assertEquals(name, placeholders(text), placeholders(de.getValue(name))) }
        for ((lang, texts) in listOf("en" to en, "de" to de)) {
            texts.forEach { (name, text) -> assertFalse("$lang/$name: ' nicht maskiert", Regex("""(?<!\\)'""").containsMatchIn(text)) }
        }
    }

    private fun placeholders(text: String) = Regex("""%(\d+\$)?[a-z]""").findAll(text).map { it.value }.sorted().toList()

    /** Name → Text aus strings_broadcast.xml; Pluralformen als „name/quantity“. */
    private fun strings(folder: String): Map<String, String> {
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File("src/main/res/$folder/strings_broadcast.xml")).documentElement
        val plain = root.elements("string").associate { it.getAttribute("name") to it.textContent.trim() }
        val plurals = root.elements("plurals").flatMap { p ->
            p.elements("item").map { "${p.getAttribute("name")}/${it.getAttribute("quantity")}" to it.textContent.trim() }
        }
        return plain + plurals
    }

    private fun Element.elements(tag: String): List<Element> {
        val nodes = getElementsByTagName(tag)
        return (0 until nodes.length).map { nodes.item(it) as Element }
    }
}
