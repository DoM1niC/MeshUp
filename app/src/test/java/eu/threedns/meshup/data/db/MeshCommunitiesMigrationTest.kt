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
 * Migration „MeshUp-Communitys“: zwei neue Spalten in conversations (description, announce) und die neue Tabelle
 * community_groups samt Index. Was sie ändert, muss genau den Unterschied zwischen den exportierten Schemata ergeben – sonst lehnt
 * Room die migrierte Datenbank beim Öffnen ab. Die Versionen kommen aus der Migration selbst (Umnummerieren beim
 * Zusammenführen); fehlt die Schema-Datei der Ausgangsversion, vergleicht der Test mit der letzten vorhandenen davor.
 */
class MeshCommunitiesMigrationTest {
    private val migration = MIGRATION_MESH_COMMUNITIES

    private data class Column(val name: String, val affinity: String, val notNull: Boolean, val defaultValue: String?)

    private class Table(val createSql: String, val indexSql: List<String>, val columns: List<Column>)

    @Test
    fun stepsOneVersion() {
        assertEquals(migration.startVersion + 1, migration.endVersion)
        assertTrue(migration.endVersion <= DB_VERSION)
    }

    @Test
    fun matchesTheSchemaExactly() {
        val before = tables((migration.startVersion downTo 1).first { File(DIR, "$it.json").exists() })
        val after = tables(migration.endVersion)
        assertEquals(setOf("community_groups"), after.keys - before.keys)
        assertEquals(emptySet<String>(), before.keys - after.keys)
        val statements = run(migration).map { it.trim() }
        val created = after.getValue("community_groups").let { t ->
            (listOf(t.createSql) + t.indexSql).map { it.replace("`\${TABLE_NAME}`", "`community_groups`") }
        }
        val migrated = before.mapValues { (_, t) -> t.columns.toMutableList() }
        for (sql in statements - created.toSet()) {
            val m = ADD_COLUMN.matchEntire(sql) ?: error("Unerwartete Anweisung: $sql")
            val (table, name, type, rest) = m.destructured
            migrated.getValue(table) += Column(name, type, rest.contains("NOT NULL"), DEFAULT.find(rest)?.groupValues?.get(1))
        }
        assertTrue("Tabelle und Index angelegt", statements.containsAll(created))
        before.keys.forEach { name ->
            assertEquals(name, after.getValue(name).columns.toSet(), migrated.getValue(name).toSet())
            assertEquals(name, before.getValue(name).indexSql.toSet(), after.getValue(name).indexSql.toSet())
        }
        assertEquals(
            setOf(Column("description", "TEXT", false, null), Column("announce", "INTEGER", true, "0")),
            after.getValue("conversations").columns.toSet() - before.getValue("conversations").columns.toSet(),
        )
        assertEquals(4, statements.size)
    }

    private fun tables(version: Int): Map<String, Table> {
        val json = Json.parseToJsonElement(File(DIR, "$version.json").readText())
        val entities = json.jsonObject.getValue("database").jsonObject.getValue("entities").jsonArray.map { it.jsonObject }
        return entities.associate { e ->
            e.string("tableName") to Table(
                e.string("createSql"),
                e["indices"]?.jsonArray.orEmpty().map { it.jsonObject.string("createSql") },
                e.getValue("fields").jsonArray.map { it.jsonObject.column() },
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
