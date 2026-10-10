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
 * Migration der Indizes: nur DROP/CREATE INDEX, keine Spalten, keine Tabellen, keine Daten. Was sie ändert, muss genau den
 * Unterschied der Indizes zwischen den exportierten Schemata ergeben – mit denselben Anweisungen, die Room selbst anlegt –,
 * sonst lehnt Room die migrierte Datenbank beim Öffnen ab. Die Versionen kommen aus der Migration (beim Zusammenführen
 * umnummeriert).
 */
class IndexesMigrationTest {
    private val migration = MIGRATION_INDEXES

    private data class Column(val name: String, val affinity: String, val notNull: Boolean, val defaultValue: String?)

    private data class IndexDef(val name: String, val columns: List<String>, val unique: Boolean)

    @Test
    fun stepsOneVersion() {
        assertEquals(migration.startVersion + 1, migration.endVersion)
        assertTrue(migration.endVersion <= DB_VERSION)
    }

    @Test
    fun onlyIndexesChange() {
        val before = columns(migration.startVersion)
        val after = columns(migration.endVersion)
        assertEquals("keine neuen Tabellen", before.keys, after.keys)
        before.keys.forEach { name -> assertEquals(name, before.getValue(name).toSet(), after.getValue(name).toSet()) }
    }

    @Test
    fun matchesTheSchemaExactly() {
        val statements = run(migration).map { it.trim() }
        val migrated = indices(migration.startVersion).mapValues { (_, l) -> l.associateBy { it.name }.toMutableMap() }
        for (sql in statements) {
            val drop = DROP_INDEX.matchEntire(sql)
            val create = CREATE_INDEX.matchEntire(sql)
            when {
                drop != null -> {
                    val name = drop.groupValues[1]
                    val table = migrated.entries.single { name in it.value }.key
                    migrated.getValue(table).remove(name)
                }
                create != null -> {
                    val (name, table, cols) = create.destructured
                    migrated.getValue(table)[name] = IndexDef(name, cols.split(',').map { it.trim().trim('`') }, unique = false)
                }
                else -> error("Unerwartete Anweisung: $sql")
            }
        }
        val after = indices(migration.endVersion)
        after.keys.forEach { table -> assertEquals(table, after.getValue(table).toSet(), migrated.getValue(table).values.toSet()) }
        // Dieselben Anweisungen, die Room für das neue Schema anlegt (Name, Spalten, Reihenfolge).
        val roomSql = createSql(migration.endVersion)
        statements.filter { it.startsWith("CREATE INDEX") }.forEach { assertTrue(it, it in roomSql) }
    }

    @Test
    fun theIndexesFromTheMeasurements() {
        val messages = indices(migration.endVersion).getValue("messages").map { it.columns }
        assertTrue(listOf("conversationId", "read", "timestamp") in messages)
        assertTrue(listOf("expiresAt") in messages && listOf("liveUntil") in messages && listOf("fileId") in messages)
        assertTrue("senderKey unbenutzt", listOf("senderKey") !in messages)
        assertTrue("„@“ über (conversationId, read, timestamp)", listOf("conversationId", "mentionsMe") !in messages)
        // Die Chatliste und der Verlauf behalten ihren Index.
        assertTrue(listOf("conversationId", "timestamp") in messages)
        val envelopes = indices(migration.endVersion).getValue("envelopes").map { it.columns }
        assertTrue(listOf("own", "storedAt", "size") in envelopes)
        assertTrue(envelopes.any { it.take(4) == listOf("own", "recipientKey", "deviceKey", "messageId") })
        assertTrue(envelopes.any { it.first() == "expiresAt" && it.containsAll(listOf("createdAt", "id", "tag", "receivedFrom", "own")) })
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

    private fun createSql(version: Int): Set<String> = entities(version).flatMap { e ->
        (e["indices"]?.jsonArray ?: emptyList()).map { it.jsonObject.string("createSql").replace("\${TABLE_NAME}", e.string("tableName")) }
    }.toSet()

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
        val DROP_INDEX = Regex("DROP INDEX IF EXISTS `(\\w+)`")
        val CREATE_INDEX = Regex("CREATE INDEX IF NOT EXISTS `(\\w+)` ON `(\\w+)` \\((.*)\\)")
    }
}
