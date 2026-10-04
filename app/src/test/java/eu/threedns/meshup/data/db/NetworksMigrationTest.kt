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
 * Migration für Netze über eine Bridge: drei neue Tabellen (bridges, net_logins, ext_contacts), neue Spalten ohne Wert in
 * conversations, messages und stories und ein Index auf messages.netTxn. Was sie an der Datenbank ändert, muss genau den
 * Unterschied zwischen den exportierten Schemata ergeben – sonst lehnt Room die migrierte Datenbank beim Öffnen ab. Die
 * Versionen kommen aus der Migration selbst, so bleibt der Test beim Umnummerieren gültig.
 */
class NetworksMigrationTest {
    private val migration = MIGRATION_NETWORKS

    private data class Column(val name: String, val affinity: String, val notNull: Boolean, val defaultValue: String?)

    private class Table(val createSql: String, val indexSql: List<String>, val columns: List<Column>)

    @Test
    fun stepsOneVersion() {
        assertEquals(migration.startVersion + 1, migration.endVersion)
        assertTrue(migration.endVersion <= DB_VERSION)
    }

    @Test
    fun matchesTheSchemaExactly() {
        val before = tables(migration.startVersion)
        val after = tables(migration.endVersion)
        val statements = run(migration).map { it.trim() }

        // Neue Tabellen: genau so angelegt, wie Room sie für das Schema erzeugt.
        val added = after.keys - before.keys
        assertEquals(setOf("bridges", "net_logins", "ext_contacts"), added)
        val expectedCreate = added.flatMap { name ->
            val t = after.getValue(name)
            (listOf(t.createSql) + t.indexSql).map { it.replace("`\${TABLE_NAME}`", "`$name`") }
        }
        // Neuer Index einer bestehenden Tabelle (messages.netTxn) – ebenfalls genau wie im Schema.
        val newIndexes = before.keys.flatMap { name ->
            (after.getValue(name).indexSql.toSet() - before.getValue(name).indexSql.toSet()).map { it.replace("`\${TABLE_NAME}`", "`$name`") }
        }
        assertEquals(listOf("CREATE INDEX IF NOT EXISTS `index_messages_netTxn` ON `messages` (`netTxn`)"), newIndexes)
        val creates = statements.filter { it.startsWith("CREATE ") }
        assertEquals((expectedCreate + newIndexes).toSet(), creates.toSet())

        // Neue Spalten: angehängt wie mit ALTER TABLE – danach gleichen die Tabellen dem neuen Schema.
        val migrated = before.mapValues { (_, t) -> t.columns.toMutableList() }
        val alters = statements - creates.toSet()
        for (sql in alters) {
            val m = ADD_COLUMN.matchEntire(sql) ?: error("Unerwartete Anweisung: $sql")
            val (table, name, type, rest) = m.destructured
            migrated.getValue(table) += Column(name, type, rest.contains("NOT NULL"), DEFAULT.find(rest)?.groupValues?.get(1))
        }
        assertEquals(9, alters.size)
        before.keys.forEach { name -> assertEquals(name, after.getValue(name).columns.toSet(), migrated.getValue(name).toSet()) }
        val conv = after.getValue("conversations").columns.toSet() - before.getValue("conversations").columns.toSet()
        assertEquals(
            listOf("network", "bridgeKey", "remoteChatId", "netKind", "parentId", "capabilities").map { Column(it, "TEXT", false, null) }.toSet(),
            conv,
        )
        assertEquals(
            setOf(Column("netTxn", "TEXT", false, null), Column("netError", "TEXT", false, null)),
            after.getValue("messages").columns.toSet() - before.getValue("messages").columns.toSet(),
        )
        assertEquals(setOf(Column("network", "TEXT", false, null)), after.getValue("stories").columns.toSet() - before.getValue("stories").columns.toSet())
        // Übrige Indizes bestehender Tabellen bleiben, vorhandene Daten fasst die Migration nicht an.
        before.forEach { (name, t) -> assertTrue(name, after.getValue(name).indexSql.containsAll(t.indexSql)) }
        assertTrue(statements.none { it.startsWith("DROP") || it.startsWith("DELETE") || it.startsWith("UPDATE") })
    }

    /** Tabellen aus dem exportierten Schema (Gradle führt Unit-Tests im Modulordner app/ aus). */
    private fun tables(version: Int): Map<String, Table> {
        val json = Json.parseToJsonElement(File("schemas/eu.threedns.meshup.data.db.AppDatabase/$version.json").readText())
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
        val ADD_COLUMN = Regex("ALTER TABLE `(\\w+)` ADD COLUMN `(\\w+)` (\\w+)(.*)")
        val DEFAULT = Regex("DEFAULT (\\S+)")
    }
}
