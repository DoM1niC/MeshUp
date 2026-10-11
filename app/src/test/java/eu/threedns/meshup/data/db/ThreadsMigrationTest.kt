package eu.threedns.meshup.data.db

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy

/**
 * Migration für Threads (data.Threads): zwei neue Spalten an messages (threadRootId, replyFallback) samt Index für Haupt-Timeline,
 * Thread und Zusammenfassungen, eine an scheduled_messages (threadRootId). Was sie ändert, muss genau den Unterschied zwischen den
 * exportierten Schemata ergeben – sonst lehnt Room die migrierte Datenbank beim Öffnen ab. Die Versionen kommen aus der Migration selbst, so bleibt der Test beim Umnummerieren
 * gültig; fehlt die Schema-Datei der Ausgangsversion (sie kommt beim Zusammenführen aus einem anderen Zweig), vergleicht er mit
 * der letzten vorhandenen davor.
 */
class ThreadsMigrationTest {
    private val migration = MIGRATION_THREADS

    private class Table(val createSql: String, val indexSql: List<String>, val columns: Set<String>)

    @Test
    fun stepsOneVersion() {
        assertEquals(migration.startVersion + 1, migration.endVersion)
        assertTrue(migration.endVersion <= DB_VERSION)
    }

    @Test
    fun matchesTheSchemaExactly() {
        val before = tables(startSchema())
        val after = tables(migration.endVersion)
        val statements = run(migration).map { it.trim() }
        // Keine neuen Tabellen.
        assertEquals(before.keys, after.keys)
        assertEquals(
            listOf(
                "ALTER TABLE `messages` ADD COLUMN `threadRootId` TEXT",
                "ALTER TABLE `messages` ADD COLUMN `replyFallback` INTEGER NOT NULL DEFAULT 0",
                "ALTER TABLE `scheduled_messages` ADD COLUMN `threadRootId` TEXT",
            ),
            statements.filter { it.startsWith("ALTER ") },
        )
        // Neue Spalten genau wie im Schema.
        val messageColumns = after.getValue("messages").columns - before.getValue("messages").columns
        assertEquals(2, messageColumns.size)
        assertTrue(messageColumns.any { it.contains("\"columnName\":\"threadRootId\"") && !it.contains("notNull\":true") })
        assertTrue(messageColumns.any { it.contains("\"columnName\":\"replyFallback\"") && it.contains("\"defaultValue\":\"0\"") })
        val scheduledColumns = after.getValue("scheduled_messages").columns - before.getValue("scheduled_messages").columns
        assertEquals(1, scheduledColumns.size)
        assertTrue(scheduledColumns.single().contains("\"columnName\":\"threadRootId\""))
        // Der neue Index wie Room ihn anlegt, die übrigen unverändert.
        val newIndexes = after.getValue("messages").indexSql.toSet() - before.getValue("messages").indexSql.toSet()
        assertEquals(newIndexes.map { it.replace("`\${TABLE_NAME}`", "`messages`") }.toSet(), statements.filter { it.startsWith("CREATE ") }.toSet())
        assertEquals(1, newIndexes.size)
        assertTrue(newIndexes.single().contains("`conversationId`, `threadRootId`, `timestamp`"))
        assertEquals(before.getValue("messages").indexSql.toSet(), after.getValue("messages").indexSql.toSet() - newIndexes)
        before.filterKeys { it != "messages" && it != "scheduled_messages" }.forEach { (name, t) ->
            assertEquals(name, t.columns, after.getValue(name).columns)
            assertEquals(name, t.indexSql.toSet(), after.getValue(name).indexSql.toSet())
        }
        assertEquals(before.getValue("scheduled_messages").indexSql.toSet(), after.getValue("scheduled_messages").indexSql.toSet())
    }

    private fun startSchema(): Int = (migration.startVersion downTo 1).first { File(DIR, "$it.json").exists() }

    private fun tables(version: Int): Map<String, Table> {
        val json = Json.parseToJsonElement(File(DIR, "$version.json").readText())
        val entities = json.jsonObject.getValue("database").jsonObject.getValue("entities").jsonArray.map { it.jsonObject }
        return entities.associate { e ->
            e.string("tableName") to Table(
                e.string("createSql"),
                e["indices"]?.jsonArray.orEmpty().map { it.jsonObject.string("createSql") },
                e.getValue("fields").jsonArray.map { it.jsonObject.toString() }.toSet(),
            )
        }
    }

    private fun JsonObject.string(key: String) = getValue(key).jsonPrimitive.content

    private fun run(migration: androidx.room3.migration.Migration): List<String> {
        val statements = mutableListOf<String>()
        val statement = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SQLiteStatement::class.java)) { _, method, _ ->
            when (method.name) {
                "step" -> false
                else -> null
            }
        } as SQLiteStatement
        val connection = object : SQLiteConnection {
            override fun prepare(sql: String): SQLiteStatement {
                statements += sql
                return statement
            }

            override fun close() = Unit
        }
        runBlocking { migration.migrate(connection) }
        return statements
    }

    private companion object {
        val DIR = File("schemas/eu.threedns.meshup.data.db.AppDatabase")
    }
}
