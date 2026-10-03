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
 * Migration für die Mehrgeräte (Gerätelisten): Sie muss genau die neuen Tabellen und Indizes anlegen, wie Room sie
 * für das exportierte Schema erzeugt (createSql in der Schema-Datei) – sonst lehnt Room die migrierte Datenbank
 * beim Öffnen ab. Alle bisherigen Tabellen bleiben, wie sie sind; vorhandene Daten fasst die Migration nicht an.
 */
class DeviceListsMigrationTest {
    private val migration = MIGRATION_DEVICE_LISTS

    private class Table(val createSql: String, val indexSql: List<String>)

    @Test
    fun stepsOneVersion() {
        assertEquals(migration.startVersion + 1, migration.endVersion)
        assertTrue(migration.endVersion <= DB_VERSION)
    }

    @Test
    fun createsExactlyTheNewTablesOfTheSchema() {
        val before = tables(migration.startVersion)
        val after = tables(migration.endVersion)
        // Nichts Bestehendes ändert sich.
        before.forEach { (name, table) ->
            assertEquals(name, table.createSql, after.getValue(name).createSql)
            assertEquals(name, table.indexSql.toSet(), after.getValue(name).indexSql.toSet())
        }
        val added = after.keys - before.keys
        assertEquals(setOf("device_lists", "devices", "revoked_devices", "device_list_shares", "receipt_envelopes"), added)

        val expected = added.flatMap { name ->
            val t = after.getValue(name)
            (listOf(t.createSql) + t.indexSql).map { it.replace("`\${TABLE_NAME}`", "`$name`") }
        }
        val statements = run(migration).map { it.trim() }
        assertEquals(expected.size, statements.size)
        assertEquals(expected.toSet(), statements.toSet())
        // Nur Neues anlegen – kein ALTER, DROP, DELETE oder UPDATE an vorhandenen Daten.
        assertTrue(statements.all { it.startsWith("CREATE TABLE IF NOT EXISTS") || it.startsWith("CREATE INDEX IF NOT EXISTS") })
    }

    /** Tabellen mit createSql und Indizes aus dem exportierten Schema (Gradle führt Unit-Tests im Modulordner app/ aus). */
    private fun tables(version: Int): Map<String, Table> {
        val json = Json.parseToJsonElement(File("schemas/eu.threedns.meshup.data.db.AppDatabase/$version.json").readText())
        val entities = json.jsonObject.getValue("database").jsonObject.getValue("entities").jsonArray.map { it.jsonObject }
        return entities.associate { e ->
            e.string("tableName") to Table(
                e.string("createSql"),
                e["indices"]?.jsonArray.orEmpty().map { it.jsonObject.string("createSql") },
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
