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
 * Migration für Kontakte in Netzen (P5): sechs neue Spalten in ext_contacts (Profilbild hier, About samt Datum, Unternehmen,
 * zuletzt online, Zeit der Abfrage) und conversations.netArchived. Was sie ändert, muss genau den Unterschied zwischen den
 * exportierten Schemata ergeben – sonst lehnt Room die migrierte Datenbank beim Öffnen ab.
 */
class NetInfoMigrationTest {
    private val migration = MIGRATION_NET_INFO

    private data class Column(val name: String, val affinity: String, val notNull: Boolean, val defaultValue: String?)

    @Test
    fun stepsOneVersion() {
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
        for (sql in statements) {
            val m = ADD_COLUMN.matchEntire(sql) ?: error("Unerwartete Anweisung: $sql")
            val (table, name, type, rest) = m.destructured
            migrated.getValue(table) += Column(name, type, rest.contains("NOT NULL"), DEFAULT.find(rest)?.groupValues?.get(1))
        }
        before.keys.forEach { name -> assertEquals(name, after.getValue(name).toSet(), migrated.getValue(name).toSet()) }
        assertEquals(
            setOf(
                Column("avatarPath", "TEXT", false, null),
                Column("about", "TEXT", false, null),
                Column("aboutAt", "INTEGER", true, "0"),
                Column("business", "TEXT", false, null),
                Column("lastSeen", "INTEGER", true, "0"),
                Column("infoAt", "INTEGER", true, "0"),
            ),
            after.getValue("ext_contacts").toSet() - before.getValue("ext_contacts").toSet(),
        )
        assertEquals(
            setOf(Column("netArchived", "INTEGER", true, "0")),
            after.getValue("conversations").toSet() - before.getValue("conversations").toSet(),
        )
        assertEquals(7, statements.size)
    }

    private fun columns(version: Int): Map<String, List<Column>> {
        val json = Json.parseToJsonElement(File("schemas/eu.threedns.meshup.data.db.AppDatabase/$version.json").readText())
        val entities = json.jsonObject.getValue("database").jsonObject.getValue("entities").jsonArray.map { it.jsonObject }
        return entities.associate { e -> e.string("tableName") to e.getValue("fields").jsonArray.map { it.jsonObject.column() } }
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
        val DEFAULT = Regex("DEFAULT (\\S+)")
    }
}
