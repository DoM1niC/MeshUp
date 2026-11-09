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
 * Migration „Lücken bei Communitys“ (DB 55): community_groups.avatarHash und avatarPath (Vorschaubilder der Gruppen einer
 * MeshUp-Community), sonst nichts. Was sie ändert, muss genau
 * den Unterschied zwischen den exportierten Schemata ergeben – sonst lehnt Room die migrierte Datenbank beim Öffnen ab. Die
 * Versionen kommen aus der Migration selbst (Umnummerieren beim Zusammenführen); fehlt die Schema-Datei der Ausgangsversion,
 * vergleicht der Test mit der letzten vorhandenen davor.
 */
class CommunityGapsMigrationTest {
    private val migration = MIGRATION_COMMUNITY_GAPS

    private data class Column(val name: String, val affinity: String, val notNull: Boolean, val defaultValue: String?)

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
        val statements = run(migration).map { it.trim() }
        assertEquals(2, statements.size)
        val added = statements.map { sql ->
            val m = ADD_COLUMN.matchEntire(sql) ?: error("Unerwartete Anweisung: $sql")
            val (table, name, type, rest) = m.destructured
            assertEquals("community_groups", table)
            Column(name, type, rest.contains("NOT NULL"), DEFAULT.find(rest)?.groupValues?.get(1))
        }
        assertEquals(listOf(Column("avatarHash", "TEXT", false, null), Column("avatarPath", "TEXT", false, null)), added)
        before.keys.forEach { t ->
            val want = if (t == "community_groups") before.getValue(t) + added else before.getValue(t)
            assertEquals(t, after.getValue(t).toSet(), want.toSet())
        }
    }

    private fun tables(version: Int): Map<String, List<Column>> {
        val json = Json.parseToJsonElement(File(DIR, "$version.json").readText())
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
        val DIR = File("schemas/eu.threedns.meshup.data.db.AppDatabase")
        val ADD_COLUMN = Regex("ALTER TABLE `(\\w+)` ADD COLUMN `(\\w+)` (\\w+)(.*)")
        val DEFAULT = Regex("DEFAULT (\\S+)")
    }
}
