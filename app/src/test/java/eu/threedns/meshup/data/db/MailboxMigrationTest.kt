package eu.threedns.meshup.data.db

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.DriverManager

/**
 * Migration für das Postfach (envelopes.mailbox samt Index, peer_nodes.mailboxes): Auf einer echten SQLite-Datenbank im Stand
 * vor der Migration ausgeführt, muss genau das Schema danach herauskommen (Spalten, Standardwerte, Indizes) – sonst lehnt Room
 * die migrierte Datenbank beim Öffnen ab. Vorhandene Zeilen bleiben und gelten als „noch nicht abgelegt“. Die Versionen kommen
 * aus der Migration (beim Zusammenführen umnummeriert, dann 39 → 40).
 */
class MailboxMigrationTest {
    private val migration = MIGRATION_MAILBOX

    @Test
    fun staysWithinTheCurrentVersion() {
        assertTrue(migration.startVersion < migration.endVersion)
        // Spätere Migrationen (Sticker) bauen darauf auf – wie bei ChatLockMigrationTest nur „nicht über DB_VERSION“.
        assertTrue(migration.endVersion <= DB_VERSION)
    }

    @Test
    fun migratedSchemaEqualsTheNewOne() {
        val migrated = database(migration.startVersion)
        migrated.createStatement().use { st ->
            st.execute(
                "INSERT INTO envelopes (id, tag, ackHash, createdAt, expiresAt, hops, size, data, own, storedAt, transmitted) " +
                    "VALUES ('e1', 't', 'a', 1, 2, 0, 3, x'00', 1, 1, 0)",
            )
            st.execute("INSERT INTO peer_nodes (`key`, nodes, source, version, updatedAt) VALUES ('k', 'n:1', 3, 1, 1)")
            statements().forEach { st.execute(it) }
        }
        val fresh = database(migration.endVersion)
        for (table in tables(fresh)) {
            assertEquals(table, columns(fresh, table), columns(migrated, table))
            assertEquals(table, indexes(fresh, table), indexes(migrated, table))
        }
        migrated.createStatement().use { st ->
            st.executeQuery("SELECT mailbox FROM envelopes WHERE id = 'e1'").use { rs ->
                assertTrue(rs.next())
                assertEquals(0, rs.getInt(1))
            }
            st.executeQuery("SELECT mailboxes FROM peer_nodes WHERE `key` = 'k'").use { rs ->
                assertTrue(rs.next())
                assertEquals(null, rs.getString(1))
            }
        }
    }

    @Test
    fun onlyColumnsAndTheReplacedIndex() {
        val statements = statements()
        assertEquals(4, statements.size)
        assertTrue(statements.count { it.startsWith("ALTER TABLE") } == 2)
        assertTrue(statements.any { it.startsWith("DROP INDEX IF EXISTS `index_envelopes_own_recipientKey") })
        assertTrue(statements.any { it.startsWith("CREATE INDEX IF NOT EXISTS `index_envelopes_own_recipientKey") && it.contains("`mailbox`, `id`)") })
    }

    private fun statements(): List<String> {
        val out = mutableListOf<String>()
        val statement = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SQLiteStatement::class.java)) { _, method, _ ->
            when (method.name) {
                "step" -> false
                else -> null
            }
        } as SQLiteStatement
        val connection = object : SQLiteConnection {
            override fun prepare(sql: String): SQLiteStatement {
                out += sql.trim()
                return statement
            }

            override fun close() = Unit
        }
        runBlocking { migration.migrate(connection) }
        return out
    }

    /** Tabellen und Indizes wie Room sie für [version] anlegt (aus der exportierten Schema-Datei). */
    private fun database(version: Int): Connection {
        val db = DriverManager.getConnection("jdbc:sqlite::memory:")
        val json = Json.parseToJsonElement(File("schemas/eu.threedns.meshup.data.db.AppDatabase/$version.json").readText())
        val entities = json.jsonObject.getValue("database").jsonObject.getValue("entities").jsonArray.map { it.jsonObject }
        db.createStatement().use { st ->
            for (e in entities) {
                val table = e.getValue("tableName").jsonPrimitive.content
                st.execute(e.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table))
                e["indices"]?.jsonArray?.forEach { i ->
                    st.execute(i.jsonObject.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table))
                }
            }
        }
        return db
    }

    private fun tables(db: Connection): List<String> = db.createStatement().use { st ->
        st.executeQuery("SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%'").use { rs ->
            buildList { while (rs.next()) add(rs.getString(1)) }
        }
    }

    private fun columns(db: Connection, table: String): Set<List<String?>> = db.createStatement().use { st ->
        st.executeQuery("PRAGMA table_info(`$table`)").use { rs ->
            buildSet { while (rs.next()) add(listOf(rs.getString("name"), rs.getString("type"), rs.getString("notnull"), rs.getString("dflt_value"))) }
        }
    }

    private fun indexes(db: Connection, table: String): Set<Pair<String, List<String>>> = db.createStatement().use { st ->
        val names = st.executeQuery("PRAGMA index_list(`$table`)").use { rs ->
            buildList { while (rs.next()) if (!rs.getString("name").startsWith("sqlite_autoindex")) add(rs.getString("name")) }
        }
        names.map { name ->
            name to st.executeQuery("PRAGMA index_info(`$name`)").use { rs -> buildList { while (rs.next()) add(rs.getString("name")) } }
        }.toSet()
    }
}
