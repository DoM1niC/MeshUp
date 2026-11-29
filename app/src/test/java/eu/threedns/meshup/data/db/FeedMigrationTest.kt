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
 * Migration für den Feed (docs/feeds.md): die neuen Tabellen feed_posts, feed_likes und feed_people samt Indizes. Was sie
 * anlegt, muss genau den Unterschied zwischen den exportierten Schemata ergeben – sonst lehnt Room die migrierte Datenbank beim
 * Öffnen ab. Die Versionen kommen aus der Migration selbst (Umnummerieren beim Zusammenführen); fehlt die Schema-Datei der
 * Ausgangsversion, vergleicht der Test mit der letzten vorhandenen davor.
 */
class FeedMigrationTest {
    private val migration = MIGRATION_FEEDS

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
        val added = setOf("feed_posts", "feed_likes", "feed_people")
        assertEquals(added, after.keys - before.keys)
        assertEquals(emptySet<String>(), before.keys - after.keys)
        val statements = run(migration).map { it.trim() }.toSet()
        val created = added.flatMap { name ->
            after.getValue(name).let { t -> (listOf(t.createSql) + t.indexSql).map { it.replace("`\${TABLE_NAME}`", "`$name`") } }
        }.toSet()
        assertEquals(created, statements)
        before.keys.forEach { name ->
            assertEquals(name, before.getValue(name).columns.toSet(), after.getValue(name).columns.toSet())
            assertEquals(name, before.getValue(name).indexSql.toSet(), after.getValue(name).indexSql.toSet())
        }
        val posts = after.getValue("feed_posts").columns.associateBy { it.name }
        assertTrue(posts.getValue("at").notNull)
        assertTrue(!posts.getValue("moreMedia").notNull)
        assertEquals("0", posts.getValue("likes").defaultValue)
        assertEquals(3, after.getValue("feed_posts").indexSql.size)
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
