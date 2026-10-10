package eu.threedns.meshup.data.db

import eu.threedns.meshup.data.ChatRepository
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.sql.Connection
import java.sql.DriverManager

/**
 * Die Textsuche mit Vorauswahl ([TEXT_MATCH], ChatRepository.looseLikePattern) findet genau dasselbe wie vorher (Text wie
 * getippt oder ohne Markierungszeichen) – geprüft mit echtem SQLite, auch mit Umlauten, Akzenten (zusammengesetzt und
 * zerlegt), Emoji, Platzhaltern und Markierungen.
 */
class SearchSqlTest {
    private val db: Connection = DriverManager.getConnection("jdbc:sqlite::memory:")

    @After
    fun close() = db.close()

    private val texts = listOf(
        "Hallo Welt", "hallo", "HALLO", "*fett* _kursiv_", "~durch~ `code`", "Größe ändern", "*Größe*", "GRÖSSE", "größe",
        "Café au lait", "Café zerlegt", "naïve Façade", "über_all", "100% sicher", "50 \\ 50", "a_b", "a*b", "ab",
        "👍 Daumen", "Daumen 👍🏽 hoch", "Straße", "STRASSE", "f*e*t*t", "Zeile\nzwei", "", "   ", "_*~`",
        "Ärger *Ärger* Ä_rger", "çà et là", "x",
    )

    private val queries = listOf(
        "hallo", "HALLO", "fett kursiv", "*fett*", "kursiv", "durch code", "Größe", "größe", "GRÖSSE", "Café", "Café",
        "café", "naïve", "über", "überall", "100%", "%", "_", "\\", "a_b", "ab", "a*b", "👍", "👍🏽", "Straße", "fett",
        "Zeile\nzwei", "Ärger", "ärger", "rger", "çà", "  hallo  ", "*", "x", "e",
    )

    @Test
    fun sameHitsAsBefore() {
        db.createStatement().use { it.execute("CREATE TABLE messages (id INTEGER PRIMARY KEY, text TEXT)") }
        db.prepareStatement("INSERT INTO messages (text) VALUES (?)").use { ps ->
            (texts + listOf<String?>(null)).forEach { t ->
                ps.setString(1, t)
                ps.executeUpdate()
            }
        }
        var found = 0
        for (q in queries) {
            val pattern = ChatRepository.likePattern(q)
            val plain = ChatRepository.plainLikePattern(q)
            val loose = ChatRepository.looseLikePattern(q)
            val before = ids("SELECT id FROM messages m WHERE $BEFORE ORDER BY id", pattern, plain)
            val after = ids("SELECT id FROM messages m WHERE $TEXT_MATCH ORDER BY id", pattern, loose, plain)
            assertEquals("Suche „$q“", before, after)
            found += after.size
        }
        assertTrue("die Tests finden auch etwas", found > queries.size)
    }

    @Test
    fun findsWithoutMarkersAndIgnoresAsciiCase() {
        db.createStatement().use { it.execute("CREATE TABLE messages (id INTEGER PRIMARY KEY, text TEXT)") }
        db.prepareStatement("INSERT INTO messages (id, text) VALUES (?, ?)").use { ps ->
            listOf(1 to "*fett* _kursiv_", 2 to "Größe *ändern*", 3 to "HALLO", 4 to "anderes").forEach { (id, t) ->
                ps.setInt(1, id)
                ps.setString(2, t)
                ps.executeUpdate()
            }
        }
        fun hits(q: String) = ids(
            "SELECT id FROM messages m WHERE $TEXT_MATCH ORDER BY id",
            ChatRepository.likePattern(q), ChatRepository.looseLikePattern(q), ChatRepository.plainLikePattern(q),
        )
        assertEquals(listOf(1L), hits("fett kursiv"))
        assertEquals(listOf(2L), hits("Größe ändern"))
        assertEquals(listOf(3L), hits("hallo"))
        assertEquals(emptyList<Long>(), hits("fehlt"))
    }

    @Test
    fun loosePatternKeepsCharactersWhole() {
        assertEquals("%h%a%l%l%o%", ChatRepository.looseLikePattern(" hallo "))
        assertEquals("%f%e%t%t% %k%u%r%s%i%v%", ChatRepository.looseLikePattern("*fett* _kursiv_"))
        // Platzhalter maskiert, Ersatzpaare (Emoji) nie getrennt.
        assertEquals("%1%0%0%\\%%", ChatRepository.looseLikePattern("100%"))
        assertEquals("%a%\\\\%b%", ChatRepository.looseLikePattern("a\\b"))
        assertEquals("%👍%x%", ChatRepository.looseLikePattern("👍x"))
        assertEquals("%G%r%ö%ß%e%", ChatRepository.looseLikePattern("Größe"))
    }

    private fun ids(sql: String, vararg args: String): List<Long> = db.prepareStatement(sql).use { ps ->
        args.forEachIndexed { i, a -> ps.setString(i + 1, a) }
        ps.executeQuery().use { rs -> buildList { while (rs.next()) add(rs.getLong(1)) } }
    }

    private companion object {
        /** Die Bedingung vor der Vorauswahl (MessageDao.searchAll bis Schema 34). */
        const val BEFORE = "(m.text LIKE :pattern ESCAPE '\\' " +
            "OR REPLACE(REPLACE(REPLACE(REPLACE(m.text, '*', ''), '_', ''), '~', ''), '`', '') LIKE :plain ESCAPE '\\')"
    }
}
