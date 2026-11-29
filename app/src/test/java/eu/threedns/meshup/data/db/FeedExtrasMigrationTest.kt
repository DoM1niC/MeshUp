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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy

/**
 * Migration für den zweiten Teil des Feeds (docs/feeds.md): Umfragen und „Fotos in hoher Qualität“ als Spalten an feed_posts,
 * dazu die Tabellen feed_votes (Stimmen an eigenen Umfragen) und feed_scheduled (geplante Beiträge). Was sie anlegt, muss genau
 * den Unterschied zwischen den exportierten Schemata ergeben – sonst lehnt Room die migrierte Datenbank beim Öffnen ab. Die
 * Versionen kommen aus der Migration selbst (Umnummerieren beim Zusammenführen).
 */
class FeedExtrasMigrationTest {
    private val migration = MIGRATION_FEED_EXTRAS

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
        val added = setOf("feed_votes", "feed_scheduled")
        assertEquals(added, after.keys - before.keys)
        assertEquals(emptySet<String>(), before.keys - after.keys)
        val statements = run(migration).map { it.trim() }
        // Neue Tabellen: genau wie Room sie anlegen würde.
        val created = added.flatMap { name ->
            after.getValue(name).let { t -> (listOf(t.createSql) + t.indexSql).map { it.replace("`\${TABLE_NAME}`", "`$name`") } }
        }.toSet()
        assertEquals(created, statements.filter { it.startsWith("CREATE") }.toSet())
        // Neue Spalten: nur an feed_posts, jede mit genau dem Typ und der Vorgabe des Schemas.
        val changed = before.keys.filter { before.getValue(it).columns.toSet() != after.getValue(it).columns.toSet() }
        assertEquals(listOf("feed_posts"), changed)
        val newColumns = after.getValue("feed_posts").columns - before.getValue("feed_posts").columns.toSet()
        assertEquals(setOf("pollOptions", "pollEndsAt", "pollCounts", "myVote", "votedAt", "photoFiles"), newColumns.map { it.name }.toSet())
        assertEquals(emptyList<Column>(), before.getValue("feed_posts").columns - after.getValue("feed_posts").columns.toSet())
        val alters = newColumns.map { c ->
            "ALTER TABLE `feed_posts` ADD COLUMN `${c.name}` ${c.affinity}" + (if (c.notNull) " NOT NULL" else "") + (c.defaultValue?.let { " DEFAULT $it" } ?: "")
        }.toSet()
        assertEquals(alters, statements.filter { it.startsWith("ALTER") }.toSet())
        assertEquals(created.size + alters.size, statements.size)
        // Eine neue Pflichtspalte braucht eine Vorgabe – sonst scheitert ALTER TABLE an vorhandenen Zeilen.
        newColumns.filter { it.notNull }.forEach { assertTrue(it.name, it.defaultValue != null) }
        before.keys.forEach { name -> assertEquals(name, before.getValue(name).indexSql.toSet(), after.getValue(name).indexSql.toSet()) }
        val posts = after.getValue("feed_posts").columns.associateBy { it.name }
        assertEquals("-1", posts.getValue("myVote").defaultValue)
        assertFalse(posts.getValue("pollOptions").notNull)
        assertEquals("0", after.getValue("feed_scheduled").columns.single { it.name == "attempts" }.defaultValue)
        assertTrue(after.getValue("feed_votes").columns.all { it.notNull })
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
