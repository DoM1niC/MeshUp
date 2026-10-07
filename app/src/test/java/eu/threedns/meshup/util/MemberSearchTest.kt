package eu.threedns.meshup.util

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Mitgliedersuche der Gruppeninfo: Name und Kennung bzw. Nummer, ohne Groß/Klein und Akzente, Nummern nach Ziffern, die
 * Reihenfolge bleibt. Die Fälle in member_search_cases.json prüft auch der Computer (desktop/test/membersearch.test.js).
 */
class MemberSearchTest {

    private val cases: JsonObject by lazy {
        Json.parseToJsonElement(javaClass.classLoader!!.getResource("member_search_cases.json")!!.readText()).jsonObject
    }

    private fun list(key: String) = cases.getValue(key).jsonArray.map { it.jsonObject }

    private fun JsonObject.texts(): List<String?> = getValue("texts").jsonArray.map { if (it is JsonNull) null else it.jsonPrimitive.contentOrNull }

    @Test
    fun sharedMatchCases() {
        for (c in list("match")) {
            val name = c.getValue("name").jsonPrimitive.content
            assertEquals(name, c.getValue("expect").jsonPrimitive.boolean, MemberSearch.matches(c.getValue("query").jsonPrimitive.content, c.texts()))
        }
    }

    @Test
    fun sharedFilterCases() {
        for (c in list("filter")) {
            val members = c.getValue("members").jsonArray.map { it.jsonObject }
            val found = MemberSearch.filter(members, c.getValue("query").jsonPrimitive.content) { it.texts() }
            assertEquals(
                c.getValue("name").jsonPrimitive.content,
                c.getValue("expect").jsonArray.map { it.jsonPrimitive.content },
                found.map { it.getValue("name").jsonPrimitive.content },
            )
        }
    }

    @Test
    fun sharedShowsCases() {
        for (c in list("shows")) {
            val count = c.getValue("count").jsonPrimitive.int
            assertEquals("$count Mitglieder", c.getValue("expect").jsonPrimitive.boolean, MemberSearch.shows(count))
        }
    }

    @Test
    fun emptyQueryKeepsTheSameList() {
        val members = listOf("Anna", "Bob")
        assertTrue(MemberSearch.filter(members, " ") { listOf(it) } === members)
        assertFalse(MemberSearch.matches("x", emptyList()))
    }
}
