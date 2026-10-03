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
 * Migration für die Broadcast-Listen: Spalte und Index müssen genau den Unterschied zwischen den exportierten
 * Schemata ergeben – sonst lehnt Room die migrierte Datenbank beim Öffnen ab. Die Versionen kommen aus der
 * Migration selbst, so bleibt der Test beim Umnummerieren gültig.
 */
class BroadcastMigrationTest {
    private val migration = MIGRATION_BROADCASTS

    /** Spalte wie Room sie prüft: Name, Typ, NOT NULL, Standardwert. */
    private data class Column(val name: String, val affinity: String, val notNull: Boolean, val defaultValue: String?)

    /** Index wie Room ihn prüft: Name, eindeutig, Spalten. */
    private data class Index(val name: String, val unique: Boolean, val columns: List<String>)

    private class Schema(val columns: Map<String, List<Column>>, val indices: Map<String, List<Index>>)

    @Test
    fun stepsOneVersion() {
        assertEquals(migration.startVersion + 1, migration.endVersion)
        assertTrue(migration.endVersion <= DB_VERSION)
    }

    @Test
    fun addsExactlyTheBroadcastColumnAndIndex() {
        val before = schema(migration.startVersion)
        val after = schema(migration.endVersion)
        val statements = run(migration)

        // Spalten und Indizes von Hand an das alte Schema anhängen, wie SQLite es tut.
        val columns = before.columns.mapValues { (_, list) -> list.toMutableList() }
        val indices = before.indices.mapValues { (_, list) -> list.toMutableList() }
        for (sql in statements) {
            val add = ADD_COLUMN.matchEntire(sql.trim())
            val index = CREATE_INDEX.matchEntire(sql.trim())
            when {
                add != null -> {
                    val (table, name, type, rest) = add.destructured
                    columns.getValue(table) += Column(name, type, rest.contains("NOT NULL"), DEFAULT.find(rest)?.groupValues?.get(1))
                }
                index != null -> {
                    val (unique, name, table, list) = index.destructured
                    indices.getValue(table) += Index(name, unique.isNotBlank(), list.split(',').map { it.trim().trim('`') })
                }
                else -> error("Unerwartete Anweisung: $sql")
            }
        }

        assertEquals(after.columns.keys, columns.keys)
        after.columns.forEach { (table, list) -> assertEquals(table, list.toSet(), columns.getValue(table).toSet()) }
        after.indices.forEach { (table, list) -> assertEquals(table, list.toSet(), indices.getValue(table).toSet()) }
        // Betroffen ist nur messages: eine Spalte ohne Wert (alte Nachrichten gehören zu keiner Liste) und ihr Index.
        assertEquals(
            setOf(Column("broadcastId", "TEXT", false, null)),
            after.columns.getValue("messages").toSet() - before.columns.getValue("messages").toSet(),
        )
        assertEquals(
            setOf(Index("index_messages_broadcastId", false, listOf("broadcastId"))),
            after.indices.getValue("messages").toSet() - before.indices.getValue("messages").toSet(),
        )
    }

    /** Spalten und Indizes je Tabelle aus dem exportierten Schema (Gradle führt Unit-Tests im Modulordner app/ aus). */
    private fun schema(version: Int): Schema {
        val json = Json.parseToJsonElement(File("schemas/eu.threedns.meshup.data.db.AppDatabase/$version.json").readText())
        val entities = json.jsonObject.getValue("database").jsonObject.getValue("entities").jsonArray.map { it.jsonObject }
        return Schema(
            columns = entities.associate { e -> e.table() to e.getValue("fields").jsonArray.map { it.jsonObject.column() } },
            indices = entities.associate { e -> e.table() to e["indices"]?.jsonArray.orEmpty().map { it.jsonObject.index() } },
        )
    }

    private fun JsonObject.table() = getValue("tableName").jsonPrimitive.content

    private fun JsonObject.column() = Column(
        name = getValue("columnName").jsonPrimitive.content,
        affinity = getValue("affinity").jsonPrimitive.content,
        notNull = this["notNull"]?.jsonPrimitive?.boolean ?: false,
        defaultValue = this["defaultValue"]?.jsonPrimitive?.content,
    )

    private fun JsonObject.index() = Index(
        name = getValue("name").jsonPrimitive.content,
        unique = this["unique"]?.jsonPrimitive?.boolean ?: false,
        columns = getValue("columnNames").jsonArray.map { it.jsonPrimitive.content },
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
        val CREATE_INDEX = Regex("""CREATE (UNIQUE )?INDEX IF NOT EXISTS `?(\w+)`? ON `?(\w+)`? \((.*)\)""")
        val DEFAULT = Regex("""DEFAULT ('[^']*'|\S+)""")
    }
}
