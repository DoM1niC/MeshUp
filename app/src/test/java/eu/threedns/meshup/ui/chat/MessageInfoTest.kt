package eu.threedns.meshup.ui.chat

import eu.threedns.meshup.data.db.ReceiptEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import java.util.Calendar
import javax.xml.parsers.DocumentBuilderFactory

/** Nachrichteninfo: Stand je Empfänger, Zeitangaben und die Texte dazu. */
class MessageInfoTest {
    private fun receipt(sent: Long? = null, delivered: Long? = null, read: Long? = null, opened: Long? = null) =
        ReceiptEntity("m1", "k1", null, sentAt = sent, deliveredAt = delivered, readAt = read, openedAt = opened)

    @Test
    fun highestStageCounts() {
        assertEquals(InfoStage.PENDING, infoStage(receipt(), extra = false))
        assertEquals(InfoStage.PENDING, infoStage(receipt(sent = 1), extra = false))
        assertEquals(InfoStage.DELIVERED, infoStage(receipt(sent = 1, delivered = 2), extra = false))
        assertEquals(InfoStage.READ, infoStage(receipt(sent = 1, delivered = 2, read = 3), extra = false))
        // Abgespielt bzw. geöffnet zählt nur bei Sprachnachrichten und „Einmal ansehen“ eigens.
        assertEquals(InfoStage.OPENED, infoStage(receipt(delivered = 2, read = 3, opened = 4), extra = true))
        assertEquals(InfoStage.READ, infoStage(receipt(delivered = 2, read = 3, opened = 4), extra = false))
        assertEquals(InfoStage.READ, infoStage(receipt(delivered = 2, read = 3), extra = true))
    }

    @Test
    fun relativeInTheFirstHourThenDayAndTime() {
        val now = Calendar.getInstance().apply { set(2026, Calendar.OCTOBER, 3, 15, 30, 0) }.timeInMillis
        val minute = 60_000L
        assertEquals(InfoTime.JustNow, infoTimeOf(now - 20_000, now))
        // Uhren gehen nicht überall gleich: ein Zeitpunkt knapp in der Zukunft ist „gerade eben“.
        assertEquals(InfoTime.JustNow, infoTimeOf(now + 5_000, now))
        assertEquals(InfoTime.MinutesAgo(1), infoTimeOf(now - minute, now))
        assertEquals(InfoTime.MinutesAgo(53), infoTimeOf(now - 53 * minute - 10_000, now))
        assertEquals(InfoTime.Today, infoTimeOf(now - 61 * minute, now))
        assertEquals(InfoTime.Yesterday, infoTimeOf(now - 20 * 60 * minute, now))
        assertEquals(InfoTime.Earlier(withYear = false), infoTimeOf(now - 3 * 24 * 60 * minute, now))
        assertEquals(InfoTime.Earlier(withYear = true), infoTimeOf(now - 300L * 24 * 60 * minute, now))
    }

    @Test
    fun englishAndGermanTextsMatch() {
        val en = load("values")
        val de = load("values-de")
        assertEquals(en.keys, de.keys)
        en.keys.forEach { assertTrue("$it ohne Präfix", it.startsWith("msginfo_")) }
        en.forEach { (name, text) -> assertEquals(name, placeholders(text), placeholders(de.getValue(name))) }
        assertTrue(en.containsKey("msginfo_minutes_ago#one") && en.containsKey("msginfo_minutes_ago#other"))
    }

    private fun placeholders(text: String) = Regex("""%(\d+\$)?[a-z]""").findAll(text).map { it.value }.sorted().toList()

    /** Texte aus strings_msginfo.xml nach Name, Pluralformen als „name#one“ usw. */
    private fun load(folder: String): Map<String, String> {
        // Gradle führt Unit-Tests im Modulordner (app/) aus.
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File("src/main/res/$folder/strings_msginfo.xml")).documentElement
        fun Element.children(tag: String) = getElementsByTagName(tag).let { nodes -> (0 until nodes.length).map { nodes.item(it) as Element } }
        val strings = root.children("string").associate { it.getAttribute("name") to it.textContent.trim() }
        val plurals = root.children("plurals").flatMap { p ->
            p.children("item").map { "${p.getAttribute("name")}#${it.getAttribute("quantity")}" to it.textContent.trim() }
        }
        return strings + plurals
    }
}
