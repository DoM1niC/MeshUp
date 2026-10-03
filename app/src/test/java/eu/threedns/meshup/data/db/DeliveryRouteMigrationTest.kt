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
 * Migration für den Zustellweg: Was sie an der Datenbank ändert, muss genau den Unterschied zwischen den exportierten
 * Schemata ergeben – sonst lehnt Room die migrierte Datenbank beim Öffnen ab. Die Versionen kommen aus der Migration
 * selbst, so bleibt der Test beim Umnummerieren gültig (wie PollEndMigrationTest).
 */
class DeliveryRouteMigrationTest {
    private val migration = MIGRATION_DELIVERY_ROUTE

    /** Spalte wie Room sie prüft: Name, Typ, NOT NULL, Standardwert. */
    private data class Column(val name: String, val affinity: String, val notNull: Boolean, val defaultValue: String?)

    @Test
    fun stepsOneVersion() {
        assertEquals(migration.startVersion + 1, migration.endVersion)
        assertTrue(migration.endVersion <= DB_VERSION)
    }

    @Test
    fun addsExactlyTheRouteColumns() {
        val before = schema(migration.startVersion)
        val after = schema(migration.endVersion)
        val statements = run(migration)
        assertTrue(statements.isNotEmpty())

        // Die neuen Spalten von Hand an das alte Schema anhängen, wie SQLite es bei ALTER TABLE tut.
        val migrated = before.mapValues { (_, columns) -> columns.toMutableList() }
        for (sql in statements) {
            val m = ADD_COLUMN.matchEntire(sql.trim()) ?: error("Unerwartete Anweisung: $sql")
            val (table, name, type, rest) = m.destructured
            migrated.getValue(table) += Column(name, type, rest.contains("NOT NULL"), DEFAULT.find(rest)?.groupValues?.get(1))
        }

        assertEquals(after.keys, migrated.keys)
        after.forEach { (table, columns) -> assertEquals(table, columns.toSet(), migrated.getValue(table).toSet()) }
        // Betroffen sind nur receipts und receipt_envelopes; vorhandene Nachrichten haben keinen Weg (0) und keine Zahlen (-1).
        assertEquals(
            setOf(
                Column("sentPath", "INTEGER", true, "0"),
                Column("startHops", "INTEGER", true, "-1"),
                Column("routeVia", "INTEGER", true, "0"),
                Column("routeStations", "INTEGER", true, "-1"),
            ),
            after.getValue("receipts").toSet() - before.getValue("receipts").toSet(),
        )
        assertEquals(
            setOf(Column("startHops", "INTEGER", true, "-1")),
            after.getValue("receipt_envelopes").toSet() - before.getValue("receipt_envelopes").toSet(),
        )
        after.filterKeys { it != "receipts" && it != "receipt_envelopes" }
            .forEach { (table, columns) -> assertEquals(table, before.getValue(table).toSet(), columns.toSet()) }
    }

    /** Spalten je Tabelle aus dem exportierten Schema (Gradle führt Unit-Tests im Modulordner app/ aus). */
    private fun schema(version: Int): Map<String, List<Column>> {
        val json = Json.parseToJsonElement(File("schemas/eu.threedns.meshup.data.db.AppDatabase/$version.json").readText())
        return json.jsonObject.getValue("database").jsonObject.getValue("entities").jsonArray.associate { e ->
            val entity = e.jsonObject
            entity.getValue("tableName").jsonPrimitive.content to entity.getValue("fields").jsonArray.map { it.jsonObject.column() }
        }
    }

    private fun JsonObject.column() = Column(
        name = getValue("columnName").jsonPrimitive.content,
        affinity = getValue("affinity").jsonPrimitive.content,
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
        val ADD_COLUMN = Regex("""ALTER TABLE `?(\w+)`? ADD COLUMN `?(\w+)`? (\w+)(.*)""")
        val DEFAULT = Regex("""DEFAULT ('[^']*'|\S+)""")
    }
}
