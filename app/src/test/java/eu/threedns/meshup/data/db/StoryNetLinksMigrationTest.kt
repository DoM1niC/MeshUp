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
 * Migration für eigene Status über alle eigenen Nummern: eine neue Tabelle (story_net_links) und die Übernahme der bisherigen
 * Verknüpfungen. Was sie am Schema ändert, muss genau den Unterschied zwischen den exportierten Schemata ergeben – sonst
 * lehnt Room die migrierte Datenbank beim Öffnen ab. Die Versionen kommen aus der Migration selbst.
 */
class StoryNetLinksMigrationTest {
    private val migration = MIGRATION_STORY_NET_LINKS

    private class Table(val createSql: String, val indexSql: List<String>, val columns: Set<String>)

    @Test
    fun stepsOneVersion() {
        assertEquals(migration.startVersion + 1, migration.endVersion)
        assertTrue(migration.endVersion <= DB_VERSION)
    }

    @Test
    fun matchesTheSchemaExactly() {
        val before = tables(migration.startVersion)
        val after = tables(migration.endVersion)
        val statements = run(migration).map { it.trim() }
        val added = after.keys - before.keys
        assertEquals(setOf("story_net_links"), added)
        val expected = added.flatMap { name ->
            val t = after.getValue(name)
            (listOf(t.createSql) + t.indexSql).map { it.replace("`\${TABLE_NAME}`", "`$name`") }
        }
        val (creates, data) = statements.partition { it.startsWith("CREATE ") }
        assertEquals(expected.toSet(), creates.toSet())
        // Bestehende Tabellen bleiben, wie sie sind.
        before.forEach { (name, t) ->
            assertEquals(name, t.columns, after.getValue(name).columns)
            assertEquals(name, t.indexSql.toSet(), after.getValue(name).indexSql.toSet())
        }
        // Daten: nur die bisherigen Verknüpfungen eigener MeshUp-Status (Kennung war die Status-ID) kommen mit.
        assertEquals(1, data.size)
        assertTrue(data.single().startsWith("INSERT OR IGNORE INTO `story_net_links`"))
        assertTrue(data.single().contains("`network` IS NULL AND `netChatId` IS NOT NULL"))
    }

    /** Tabellen aus dem exportierten Schema (Gradle führt Unit-Tests im Modulordner app/ aus). */
    private fun tables(version: Int): Map<String, Table> {
        val json = Json.parseToJsonElement(File("schemas/eu.threedns.meshup.data.db.AppDatabase/$version.json").readText())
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

    /** Führt die Migration gegen eine Verbindung aus, die nur die SQL-Anweisungen mitschreibt. */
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
}
