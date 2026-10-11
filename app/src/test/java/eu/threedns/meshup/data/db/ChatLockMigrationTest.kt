package eu.threedns.meshup.data.db

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy

/**
 * Migration für „Chats sperren“ und „Hintergrund je Chat“: eine neue Spalte conversations.locked und eine neue, leere Tabelle
 * chat_wallpapers – sonst nichts. Was sie ändert, muss genau den Unterschied zwischen den exportierten Schemata ergeben, sonst
 * lehnt Room die migrierte Datenbank beim Öffnen ab. Die Versionen kommen aus der Migration selbst (38 → 41, weil 39 und 40 für
 * parallele Zweige reserviert sind) – so bleibt der Test beim Umnummerieren gültig; fehlt die Schema-Datei der Ausgangsversion
 * (vor dem Zusammenführen), vergleicht er mit der letzten vorhandenen davor.
 */
class ChatLockMigrationTest {
    private val migration = MIGRATION_CHAT_LOCK

    private data class Column(val name: String, val affinity: String, val notNull: Boolean, val defaultValue: String?)

    private class Table(val createSql: String, val indexSql: List<String>, val columns: Set<Column>)

    @Test
    fun stepsForward() {
        assertTrue(migration.startVersion < migration.endVersion)
        assertTrue(migration.endVersion <= DB_VERSION)
    }

    @Test
    fun matchesTheSchemaExactly() {
        val before = tables(startSchema())
        val after = tables(migration.endVersion)
        val statements = run(migration).map { it.trim() }
        // Neue Tabelle: genau so, wie Room sie anlegt.
        assertEquals(setOf("chat_wallpapers"), after.keys - before.keys)
        val wallpapers = after.getValue("chat_wallpapers")
        assertTrue(statements.contains(wallpapers.createSql.replace("`\${TABLE_NAME}`", "`chat_wallpapers`")))
        assertTrue(wallpapers.indexSql.isEmpty())
        // Neue Spalte: nicht gesperrt als Standard.
        assertEquals(
            setOf(Column("locked", "INTEGER", true, "0")),
            after.getValue("conversations").columns - before.getValue("conversations").columns,
        )
        assertTrue(statements.contains("ALTER TABLE `conversations` ADD COLUMN `locked` INTEGER NOT NULL DEFAULT 0"))
        // Alles andere bleibt, wie es ist; Daten fasst die Migration nicht an.
        before.filterKeys { it != "conversations" }.forEach { (name, t) ->
            assertEquals(name, t.columns, after.getValue(name).columns)
            assertEquals(name, t.indexSql.toSet(), after.getValue(name).indexSql.toSet())
        }
        assertEquals(before.getValue("conversations").indexSql.toSet(), after.getValue("conversations").indexSql.toSet())
        assertEquals(2, statements.size)
    }

    /** Schema vor der Migration: die Ausgangsversion, sonst (vor dem Zusammenführen) die letzte vorhandene davor. */
    private fun startSchema(): Int = (migration.startVersion downTo 1).first { File(DIR, "$it.json").exists() }

    /** Tabellen aus dem exportierten Schema (Gradle führt Unit-Tests im Modulordner app/ aus). */
    private fun tables(version: Int): Map<String, Table> {
        val json = Json.parseToJsonElement(File(DIR, "$version.json").readText())
        val entities = json.jsonObject.getValue("database").jsonObject.getValue("entities").jsonArray.map { it.jsonObject }
        return entities.associate { e ->
            e.string("tableName") to Table(
                e.string("createSql"),
                e["indices"]?.jsonArray.orEmpty().map { it.jsonObject.string("createSql") },
                e.getValue("fields").jsonArray.map { it.jsonObject.column() }.toSet(),
            )
        }
    }

    private fun JsonObject.string(key: String) = getValue(key).jsonPrimitive.content

    private fun JsonObject.column() = Column(
        name = string("columnName"),
        affinity = string("affinity"),
        notNull = this["notNull"]?.jsonPrimitive?.boolean ?: false,
        defaultValue = this["defaultValue"]?.jsonPrimitive?.content,
    )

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

    private companion object {
        val DIR = File("schemas/eu.threedns.meshup.data.db.AppDatabase")
    }
}
