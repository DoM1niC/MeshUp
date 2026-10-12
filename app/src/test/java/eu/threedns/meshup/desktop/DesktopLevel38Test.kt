package eu.threedns.meshup.desktop

import eu.threedns.meshup.share.ChatFixtures
import eu.threedns.meshup.share.ChatTargets
import eu.threedns.meshup.share.NetPicks
import eu.threedns.meshup.share.TargetGroup
import eu.threedns.meshup.share.TargetSection
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Stufe 38: „forwardTargets“ mit `layout: "contacted"` – Weiterleiten am Computer wie in der App mit „Zuletzt kontaktiert“
 * (ChatTargets.contactedFirst). Ohne das Feld (ältere Computer, „Neuer Chat“) bleibt die Antwort wie in Stufe 15.
 */
class DesktopLevel38Test {
    private val fx = ChatFixtures
    private val api = File("src/main/java/eu/threedns/meshup/desktop/DesktopApi.kt").readText()
    private val compat = File("../desktop/src/renderer/phonecompat.js").readText()

    private val chats = listOf(
        fx.direct('a', 100, "Anna"),
        fx.direct('b', 900, "Ben"),
        fx.group("g1", 800, "Großgruppe"),
        fx.netDm("w1", fx.ghost("1"), 500, "Willi"),
    )
    private val contacts = listOf(fx.contact('a', "Anna"), fx.contact('b', "Ben"), fx.contact('d', "Dora"))
    private val net = NetPicks(listOf(fx.netPerson("2", "Wanda", phone = "+491702222222")), emptyMap(), mapOf("whatsapp" to "WhatsApp"), "Netz", formatPhone = { it })

    /** Selbst geschrieben: zuletzt an Willi (WhatsApp), davor an Anna; in Ben und der Großgruppe schreiben nur andere. */
    private val own = mapOf(fx.netDm("w1", fx.ghost("1"), 0, "").conversation.id to 600L, fx.key('a') to 400L)

    private fun request(vararg pairs: Pair<String, String>) = JsonObject(mapOf("t" to JsonPrimitive("forwardTargets")) + pairs.associate { (k, v) -> k to JsonPrimitive(v) })

    private fun sections(json: JsonObject) = (json["sections"] as JsonArray).map { it.jsonObject }

    private fun titles(section: JsonObject) = (section["targets"] as JsonArray).map { it.jsonObject.str("title") }

    private fun newChat(section: JsonObject) = (section["targets"] as JsonArray).map { it.jsonObject["newChat"]!!.jsonPrimitive.boolean }

    /** Wie DesktopApi.forwardPicker mit `contacted`: ungefiltert zusammenstellen, dann nach der Suche filtern. */
    private fun contactedAnswer(query: String, loading: String? = null): JsonObject {
        val all = ChatTargets.forForward(chats, contacts, "", "Gruppe", fx::title, net = net, lastOwn = own)
        return DesktopProtocol.forwardTargets(ChatTargets.filter(all, query), { "av:$it" }, loading, DesktopProtocol.searchHint(all, loading))
    }

    @Test
    fun level38OnBothSides() {
        assertTrue(DesktopProtocol.API_LEVEL >= 38)
        assertEquals(38, DesktopProtocol.CONTACTED_TARGETS_API)
        assertEquals("contacted", DesktopProtocol.LAYOUT_CONTACTED)
        assertTrue(Regex("""const API_LEVEL = (\d+);""").find(compat)!!.groupValues[1].toInt() >= 38)
        assertTrue(compat.contains("forwardContacted: 38,"))
        // Keine neue Anfrage – „forwardTargets“ bleibt Stufe 15.
        assertTrue(compat.contains("const LEVEL_15 = 'forwardTargets';"))
    }

    @Test
    fun layoutOnlyWithTheExactValue() {
        assertTrue(DesktopProtocol.contactedLayout(request("query" to "", "layout" to "contacted")))
        assertFalse(DesktopProtocol.contactedLayout(request("query" to "")))
        assertFalse(DesktopProtocol.contactedLayout(request("layout" to "irgendwas")))
        assertEquals("contacted", DesktopProtocol.sectionKey(TargetSection.CONTACTED))
        assertEquals("chats", DesktopProtocol.sectionKey(TargetSection.CHATS))
        assertEquals("recent", DesktopProtocol.sectionKey(TargetSection.RECENT))
    }

    @Test
    fun withoutSearchOnlyChatsAndTheHint() {
        val json = contactedAnswer("")
        val list = sections(json)
        assertEquals(listOf("contacted", "chats"), list.map { it.str("section") })
        assertEquals(listOf("Willi", "Anna"), titles(list[0]))
        assertEquals(listOf("Ben", "Großgruppe"), titles(list[1]))
        // Alles bestehende Chats – kein neuer Chat beim Weiterleiten; Netz-Chats mit Plakette.
        assertTrue(list.flatMap { newChat(it) }.none { it })
        assertEquals("WhatsApp", (list[0]["targets"] as JsonArray)[0].jsonObject.str("netLabel"))
        // Kontakte ohne Chat (Dora, Wanda) fehlen ohne Suche – dafür der Hinweis.
        assertTrue(list.none { it.containsKey("searchOnly") })
        assertTrue(json["searchHint"]!!.jsonPrimitive.boolean)
    }

    @Test
    fun searchFindsContactsWithoutChatMarkedSearchOnly() {
        val dora = sections(contactedAnswer("dor")).single()
        assertEquals("contacts", dora.str("section"))
        assertEquals(listOf("Dora"), titles(dora))
        assertTrue(dora["searchOnly"]!!.jsonPrimitive.boolean)
        assertEquals(listOf(true), newChat(dora))
        // Kontakte im Netz auch über die Nummer – mit „Über WhatsApp“.
        val wanda = sections(contactedAnswer("0170 2222")).single()
        assertEquals("network", wanda.str("section"))
        assertEquals("WhatsApp", wanda.str("network"))
        assertEquals(listOf("Wanda"), titles(wanda))
        assertTrue(wanda["searchOnly"]!!.jsonPrimitive.boolean)
        // Chats bleiben in ihrem Abschnitt, ohne searchOnly.
        val anna = sections(contactedAnswer("ann")).single()
        assertEquals("contacted", anna.str("section"))
        assertFalse(anna.containsKey("searchOnly"))
    }

    @Test
    fun hintOnlyWithTargetsForSearchOrWhileLoading() {
        // Keine Kontakte ohne Chat: kein Hinweis – außer die Kontaktliste eines Netzes kommt noch.
        val onlyChats = ChatTargets.forForward(chats, contacts.filter { it.name != "Dora" }, "", "Gruppe", fx::title, lastOwn = own)
        assertFalse(DesktopProtocol.searchHint(onlyChats, null))
        assertTrue(DesktopProtocol.searchHint(onlyChats, "WhatsApp"))
        val json = DesktopProtocol.forwardTargets(ChatTargets.filter(onlyChats, ""), { null }, null, DesktopProtocol.searchHint(onlyChats, null))
        assertFalse(json["searchHint"]!!.jsonPrimitive.boolean)
        assertEquals("WhatsApp", contactedAnswer("", loading = "WhatsApp").str("loading"))
        assertTrue(DesktopProtocol.searchHint(listOf(TargetGroup(TargetSection.CONTACTS, ChatTargets.filter(onlyChats, "").first().targets, searchOnly = true)), null))
    }

    @Test
    fun withoutLayoutTheOldAnswerFieldForField() {
        // Ältere Computer und „Neuer Chat“ (nimmt nur die Netz-Abschnitte): Abschnitte von Stufe 15, keine neuen Felder.
        val groups = ChatTargets.forForward(chats, contacts, "", "Gruppe", fx::title, net = net)
        val json = DesktopProtocol.forwardTargets(groups, { null }, null)
        assertEquals(listOf("recent", "contacts", "network"), sections(json).map { it.str("section") })
        assertEquals(setOf("sections", "loading"), json.keys)
        assertTrue(sections(json).all { it.keys == setOf("section", "network", "targets") })
        assertEquals(listOf("Wanda"), titles(sections(json)[2]))
        assertEquals(listOf(true), newChat(sections(json)[2]))
        assertTrue(newChat(sections(json)[0]).none { it })
        assertNull(json["searchHint"])
    }

    @Test
    fun sameTargetsForForwardingAndStartingInBothLayouts() {
        // „forward“ mit targets, „startTarget“ und „storyForward“ prüfen gegen die alte Auswahl – sie kennt dieselben IDs.
        val old = ChatTargets.forForward(chats, contacts, "", "Gruppe", fx::title, net = net).flatMap { it.targets }.map { it.id }.toSet()
        val contacted = ChatTargets.forForward(chats, contacts, "", "Gruppe", fx::title, net = net, lastOwn = own).flatMap { it.targets }.map { it.id }.toSet()
        assertEquals(old, contacted)
    }

    @Test
    fun handlerUsesTheLayoutAndOwnMessages() {
        val handler = api.substringAfter("\"forwardTargets\" -> {").substringBefore("DesktopProtocol.START_TARGET ->")
        assertTrue(handler.contains("contacted = DesktopProtocol.contactedLayout(request)"))
        assertTrue(handler.contains("storyShare = request.str(\"for\") == DesktopStories.SHARE"))
        assertTrue(handler.contains("picker.searchHint"))
        val picker = api.substringAfter("private suspend fun forwardPicker(").substringBefore("private suspend fun netPicks()")
        assertTrue(picker.contains("lastOwn = repo.lastOwnPerChat()"))
        assertTrue(picker.contains("ChatTargets.filter(all, query)"))
        // Der Status fürs Teilen geht vor („for: storyShare“ ohne „Zuletzt kontaktiert“).
        assertTrue(picker.indexOf("if (storyShare)") < picker.indexOf("if (contacted)"))
    }
}
