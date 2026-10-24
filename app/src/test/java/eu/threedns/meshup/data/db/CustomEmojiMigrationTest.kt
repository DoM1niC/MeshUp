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
 * Migration für eigene Emoji der Netze (data.CustomEmojis): je eine neue Spalte ohne Wert an messages (emojis) und reactions
 * (emojiImage), sonst nichts. Was sie ändert, muss genau den Unterschied zwischen den exportierten Schemata ergeben – sonst lehnt
 * Room die migrierte Datenbank beim Öffnen ab. Die Versionen kommen aus der Migration selbst (Umnummerieren beim Zusammenführen);
 * fehlt die Schema-Datei der Ausgangsversion, vergleicht der Test mit der letzten vorhandenen davor.
 */
class CustomEmojiMigrationTest {
    private val migration = MIGRATION_CUSTOM_EMOJI

    private class Table(val createSql: String, val indexSql: List<String>, val columns: Set<String>)

    @Test
    fun stepsOneVersion() {
        assertEquals(migration.startVersion + 1, migration.endVersion)
        assertTrue(migration.endVersion <= DB_VERSION)
    }

    @Test
    fun matchesTheSchemaExactly() {
        val before = tables((migration.startVersion downTo 1).first { File(DIR, "$it.json").exists() })
        val after = tables(migration.endVersion)
        assertEquals(before.keys, after.keys)
        assertEquals(
            listOf("ALTER TABLE `messages` ADD COLUMN `emojis` TEXT", "ALTER TABLE `reactions` ADD COLUMN `emojiImage` TEXT"),
            run(migration).map { it.trim() },
        )
        val messages = after.getValue("messages").columns - before.getValue("messages").columns
        assertEquals(1, messages.size)
        assertTrue(messages.single().contains("\"columnName\":\"emojis\"") && !messages.single().contains("notNull\":true"))
        val reactions = after.getValue("reactions").columns - before.getValue("reactions").columns
        assertEquals(1, reactions.size)
        assertTrue(reactions.single().contains("\"columnName\":\"emojiImage\"") && !reactions.single().contains("notNull\":true"))
        // Indizes überall gleich, die übrigen Tabellen unverändert.
        before.forEach { (name, t) -> assertEquals(name, t.indexSql.toSet(), after.getValue(name).indexSql.toSet()) }
        before.filterKeys { it != "messages" && it != "reactions" }.forEach { (name, t) ->
            assertEquals(name, t.createSql, after.getValue(name).createSql)
            assertEquals(name, t.columns, after.getValue(name).columns)
        }
        assertEquals(before.getValue("messages").columns, after.getValue("messages").columns - messages)
        assertEquals(before.getValue("reactions").columns, after.getValue("reactions").columns - reactions)
    }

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
