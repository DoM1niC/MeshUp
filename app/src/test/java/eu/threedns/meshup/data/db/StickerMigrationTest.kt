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
 * Migration für Sticker: eine neue Spalte an messages (sticker) und drei neue Tabellen (stickers, sticker_packs,
 * sticker_pack_items). Was sie ändert, muss genau den Unterschied zwischen den exportierten Schemata ergeben – sonst lehnt Room
 * die migrierte Datenbank beim Öffnen ab. Die Versionen kommen aus der Migration selbst, so bleibt der Test beim Umnummerieren
 * gültig; fehlt die Schema-Datei der Ausgangsversion (sie kommt beim Zusammenführen aus einem anderen Zweig), vergleicht er mit
 * der letzten vorhandenen davor.
 */
class StickerMigrationTest {
    private val migration = MIGRATION_STICKERS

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
        val added = after.keys - before.keys
        assertEquals(setOf("stickers", "sticker_packs", "sticker_pack_items"), added)
        val created = added.flatMap { name ->
            val t = after.getValue(name)
            (listOf(t.createSql) + t.indexSql).map { it.replace("`\${TABLE_NAME}`", "`$name`") }
        }
        assertEquals(created.toSet(), statements.filter { it.startsWith("CREATE ") }.toSet())
        // Einzige Änderung an bestehenden Tabellen: messages.sticker (TEXT, ohne Wert).
        assertEquals(listOf("ALTER TABLE `messages` ADD COLUMN `sticker` TEXT"), statements.filter { it.startsWith("ALTER ") })
        val newColumns = after.getValue("messages").columns - before.getValue("messages").columns
        assertEquals(1, newColumns.size)
        assertTrue(newColumns.single().contains("\"columnName\":\"sticker\""))
        before.filterKeys { it != "messages" }.forEach { (name, t) ->
            assertEquals(name, t.columns, after.getValue(name).columns)
            assertEquals(name, t.indexSql.toSet(), after.getValue(name).indexSql.toSet())
        }
        assertEquals(before.getValue("messages").indexSql.toSet(), after.getValue("messages").indexSql.toSet())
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
