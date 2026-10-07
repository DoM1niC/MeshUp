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
 * Migration für Erwähnungen: neue Spalten in messages (mentions, mentionsMe), conversations (draftMentions) und
 * scheduled_messages (mentions) sowie ein Index für das „@“ in der Chatliste. Was sie ändert, muss genau den Unterschied
 * zwischen den exportierten Schemata ergeben – sonst lehnt Room die migrierte Datenbank beim Öffnen ab.
 */
class MentionsMigrationTest {
    private val migration = MIGRATION_MENTIONS

    private data class Column(val name: String, val affinity: String, val notNull: Boolean, val defaultValue: String?)

    private data class IndexDef(val name: String, val columns: List<String>, val unique: Boolean)

    @Test
    fun stepsOneVersion() {
        assertEquals(29, migration.startVersion)
        assertEquals(migration.startVersion + 1, migration.endVersion)
        assertTrue(migration.endVersion <= DB_VERSION)
    }

    @Test
    fun matchesTheSchemaExactly() {
        val before = columns(migration.startVersion)
        val after = columns(migration.endVersion)
        assertEquals("keine neuen Tabellen", before.keys, after.keys)
        val statements = run(migration).map { it.trim() }
        val migrated = before.mapValues { (_, c) -> c.toMutableList() }
        val created = mutableListOf<Pair<String, IndexDef>>()
        for (sql in statements) {
            val add = ADD_COLUMN.matchEntire(sql)
            val index = CREATE_INDEX.matchEntire(sql)
            when {
                add != null -> {
                    val (table, name, type, rest) = add.destructured
                    migrated.getValue(table) += Column(name, type, rest.contains("NOT NULL"), DEFAULT.find(rest)?.groupValues?.get(1))
                }
                index != null -> {
                    val (name, table, cols) = index.destructured
                    created += table to IndexDef(name, cols.split(',').map { it.trim().trim('`') }, unique = false)
                }
                else -> error("Unerwartete Anweisung: $sql")
            }
        }
        before.keys.forEach { name -> assertEquals(name, after.getValue(name).toSet(), migrated.getValue(name).toSet()) }
        assertEquals(
            setOf(Column("mentions", "TEXT", false, null), Column("mentionsMe", "INTEGER", true, "0")),
            after.getValue("messages").toSet() - before.getValue("messages").toSet(),
        )
        assertEquals(setOf(Column("draftMentions", "TEXT", false, null)), after.getValue("conversations").toSet() - before.getValue("conversations").toSet())
        assertEquals(setOf(Column("mentions", "TEXT", false, null)), after.getValue("scheduled_messages").toSet() - before.getValue("scheduled_messages").toSet())
        // Genau die neuen Indizes, wie Room sie anlegt.
        val newIndices = indices(migration.endVersion).flatMap { (t, l) -> l.map { t to it } }.toSet() - indices(migration.startVersion).flatMap { (t, l) -> l.map { t to it } }.toSet()
        assertEquals(newIndices, created.toSet())
        assertEquals(setOf("messages" to IndexDef("index_messages_conversationId_mentionsMe", listOf("conversationId", "mentionsMe"), false)), newIndices)
        assertEquals(5, statements.size)
    }

    private fun entities(version: Int): List<JsonObject> {
        val json = Json.parseToJsonElement(File("schemas/eu.threedns.meshup.data.db.AppDatabase/$version.json").readText())
        return json.jsonObject.getValue("database").jsonObject.getValue("entities").jsonArray.map { it.jsonObject }
    }

    private fun columns(version: Int): Map<String, List<Column>> =
        entities(version).associate { e -> e.string("tableName") to e.getValue("fields").jsonArray.map { it.jsonObject.column() } }

    private fun indices(version: Int): Map<String, List<IndexDef>> = entities(version).associate { e ->
        e.string("tableName") to (e["indices"]?.jsonArray ?: emptyList()).map { i ->
            val o = i.jsonObject
            IndexDef(o.string("name"), o.getValue("columnNames").jsonArray.map { it.jsonPrimitive.content }, o["unique"]?.jsonPrimitive?.boolean ?: false)
        }
    }

    private fun JsonObject.string(key: String) = getValue(key).jsonPrimitive.content

    private fun JsonObject.column() = Column(
        name = string("columnName"),
        affinity = string("affinity"),
        notNull = this["notNull"]?.jsonPrimitive?.boolean ?: false,
        defaultValue = this["defaultValue"]?.jsonPrimitive?.content,
    )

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
        val ADD_COLUMN = Regex("ALTER TABLE `(\\w+)` ADD COLUMN `(\\w+)` (\\w+)(.*)")
        val CREATE_INDEX = Regex("CREATE INDEX IF NOT EXISTS `(\\w+)` ON `(\\w+)` \\((.*)\\)")
        val DEFAULT = Regex("DEFAULT (\\S+)")
    }
}
