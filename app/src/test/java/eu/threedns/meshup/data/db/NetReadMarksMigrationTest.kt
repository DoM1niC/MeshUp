package eu.threedns.meshup.data.db

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy

/**
 * Migration für den Lesestand je Mitglied (net_read_marks): genau eine neue Tabelle, so wie Room sie im exportierten Schema anlegt, sonst
 * nichts – sonst lehnt Room die migrierte Datenbank beim Öffnen ab. Die Versionen kommen aus der Migration selbst (Umnummerieren
 * beim Zusammenführen); fehlt die Schema-Datei der Ausgangsversion, vergleicht der Test mit der letzten vorhandenen davor.
 */
class NetReadMarksMigrationTest {
    private val migration = MIGRATION_NET_READ_MARKS

    @Test
    fun stepsOneVersion() {
        assertEquals(migration.startVersion + 1, migration.endVersion)
        assertTrue(migration.endVersion <= DB_VERSION)
    }

    @Test
    fun matchesTheSchemaExactly() {
        val before = tables((migration.startVersion downTo 1).first { File(DIR, "$it.json").exists() })
        val after = tables(migration.endVersion)
        assertEquals(setOf("net_read_marks"), after.keys - before.keys)
        assertEquals(emptySet<String>(), before.keys - after.keys)
        before.forEach { (name, sql) -> assertEquals(name, sql, after.getValue(name)) }
        val expected = after.getValue("net_read_marks").replace("`\${TABLE_NAME}`", "`net_read_marks`")
        assertEquals(listOf(expected), run(migration).map { it.trim() })
    }

    /** Tabelle → CREATE wie im Schema (samt Indizes, damit auch andere Änderungen auffallen). */
    private fun tables(version: Int): Map<String, String> {
        val json = Json.parseToJsonElement(File(DIR, "$version.json").readText())
        val entities = json.jsonObject.getValue("database").jsonObject.getValue("entities").jsonArray.map { it.jsonObject }
        return entities.associate { e ->
            val indexes = e["indices"]?.jsonArray.orEmpty().map { it.jsonObject.getValue("createSql").jsonPrimitive.content }
            e.getValue("tableName").jsonPrimitive.content to
                (listOf(e.getValue("createSql").jsonPrimitive.content) + indexes.sorted()).joinToString("\n")
        }
    }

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
