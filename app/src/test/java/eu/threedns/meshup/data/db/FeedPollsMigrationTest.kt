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
 * Migration für den Ausbau der Umfragen im Feed (docs/feeds.md): Mehrfachauswahl, Zahl der Abstimmenden und vorzeitiges Ende
 * als Spalten an feed_posts; vorhandene Stimmen werden von der Nummer der Antwort zur Maske. Was sie anlegt, muss genau den
 * Unterschied zwischen den exportierten Schemata ergeben – sonst lehnt Room die migrierte Datenbank beim Öffnen ab.
 */
class FeedPollsMigrationTest {
    private val migration = MIGRATION_FEED_POLLS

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
        assertEquals(before.keys, after.keys)
        val statements = run(migration).map { it.trim() }
        val changed = before.keys.filter { before.getValue(it).columns.toSet() != after.getValue(it).columns.toSet() }
        assertEquals(listOf("feed_posts"), changed)
        val newColumns = after.getValue("feed_posts").columns - before.getValue("feed_posts").columns.toSet()
        assertEquals(setOf("pollMulti", "pollVoters", "pollClosedAt"), newColumns.map { it.name }.toSet())
        assertEquals(emptyList<Column>(), before.getValue("feed_posts").columns - after.getValue("feed_posts").columns.toSet())
        val alters = newColumns.map { c ->
            "ALTER TABLE `feed_posts` ADD COLUMN `${c.name}` ${c.affinity}" + (if (c.notNull) " NOT NULL" else "") + (c.defaultValue?.let { " DEFAULT $it" } ?: "")
        }.toSet()
        assertEquals(alters, statements.filter { it.startsWith("ALTER") }.toSet())
        newColumns.forEach { assertTrue(it.name, it.notNull && it.defaultValue == "0") }
        before.keys.forEach { name -> assertEquals(name, before.getValue(name).indexSql.toSet(), after.getValue(name).indexSql.toSet()) }
        // Sonst nur das Umrechnen der Stimmen: Nummer der Antwort → Maske, alles andere → keine.
        val updates = statements.filter { !it.startsWith("ALTER") }
        assertEquals(
            setOf(
                "UPDATE `feed_posts` SET `myVote` = CASE WHEN `myVote` BETWEEN 0 AND 5 THEN 1 << `myVote` ELSE 0 END",
                "UPDATE `feed_votes` SET `choice` = CASE WHEN `choice` BETWEEN 0 AND 5 THEN 1 << `choice` ELSE 0 END",
            ),
            updates.toSet(),
        )
        assertEquals(alters.size + 2, statements.size)
    }

    /** Die Umrechnung selbst: dieselbe Regel wie data.Feeds.maskOf. */
    @Test
    fun convertsVotesLikeTheMask() {
        (0..5).forEach { assertEquals(1 shl it, eu.threedns.meshup.data.Feeds.maskOf(listOf(it))) }
        assertEquals(eu.threedns.meshup.data.Feeds.NO_VOTES, eu.threedns.meshup.data.Feeds.maskOf(emptyList()))
        assertEquals(5, eu.threedns.meshup.data.Feeds.MAX_POLL_OPTIONS - 1)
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
    }
}
