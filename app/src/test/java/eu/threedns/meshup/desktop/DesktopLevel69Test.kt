package eu.threedns.meshup.desktop

import eu.threedns.meshup.R
import eu.threedns.meshup.data.Away
import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.integrations.AssistantChat
import eu.threedns.meshup.integrations.AssistantEffort
import eu.threedns.meshup.integrations.AssistantMode
import eu.threedns.meshup.integrations.AssistantPrefs
import eu.threedns.meshup.integrations.AssistantRules
import eu.threedns.meshup.integrations.ServerFailure
import eu.threedns.meshup.integrations.Transcripts
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Stufe 69: KI-Assistent, Sprachnachrichten als Text, Vorlesen und die eigene Abwesenheit am Computer ([DesktopAssistant]). Die Seite
 * des Computers prüfen desktop/test/assistant.test.js und desktop/tools/assistant-e2e.js.
 */
class DesktopLevel69Test {
    private val api = File("src/main/java/eu/threedns/meshup/desktop/DesktopApi.kt").readText()
    private val compat = File("../desktop/src/renderer/phonecompat.js").readText()

    private fun json(text: String) = Json.parseToJsonElement(text) as JsonObject

    /** Rumpf einer Funktion der DesktopApi. */
    private fun body(name: String) = api.substringAfter("fun $name(").substringBefore("\n    }\n")

    private val url = "https://ki.example.org:8443"
    private val prefs = AssistantPrefs(enabled = true, url = url, token = "geheim", transcribe = true, speak = true)

    private fun conv(type: Int, kind: String? = null, selfKey: String? = null) =
        ConversationEntity(id = "c", type = type, createdAt = 0, lastActivity = 0, netKind = kind, selfKey = selfKey)

    private fun message(kind: Int, text: String? = "Hallo", deleted: Boolean = false, viewOnce: Boolean = false, media: String? = null) =
        MessageEntity(id = "m", conversationId = "c", senderKey = "s", outgoing = false, kind = kind, text = text, timestamp = 1, sentAt = 1, deleted = deleted, viewOnce = viewOnce, mediaPath = media)

    @Test
    fun level69OnBothSides() {
        assertTrue(DesktopProtocol.API_LEVEL >= 69)
        assertEquals(69, DesktopAssistant.API)
        assertTrue(Regex("""const API_LEVEL = (\d+);""").find(compat)!!.groupValues[1].toInt() >= 69)
        assertEquals(DesktopAssistant.REQUESTS, Regex("""const LEVEL_69 = '([^']+)'""").find(compat)!!.groupValues[1].split(' '))
        for (feature in listOf("assistant", "awayEdit")) assertTrue(feature, compat.contains("$feature: 69"))
        for (name in listOf("STATE", "SET", "LISTS", "MODE", "TRANSCRIBE", "SPEAK", "AWAY", "AWAY_SET")) assertTrue(name, api.contains("DesktopAssistant.$name -> "))
        assertEquals("ASSISTANT_OFF", DesktopApi.ERROR_CODES[R.string.desktop_error_assistant_off])
        assertEquals("ASSISTANT_MISSING", DesktopApi.ERROR_CODES[R.string.desktop_error_assistant_missing])
        // Ohne sie an der DesktopApi wäre am Computer alles immer aus.
        assertTrue(File("src/main/java/eu/threedns/meshup/AppContainer.kt").readText().contains("integrations, transcripts, assistant, local.isPrimary)"))
        assertFalse(DesktopAssistant.eventWanted(68))
        assertFalse(DesktopAssistant.eventWanted(null))
        assertTrue(DesktopAssistant.eventWanted(69))
    }

    @Test
    fun theComputerNeverSeesAddressOrToken() {
        val state = DesktopAssistant.json(prefs.copy(effort = AssistantEffort.XHIGH), primary = true, problem = "Grund").toString()
        assertEquals(
            """{"complete":true,"primary":true,"enabled":true,"model":"","instructions":"","web":false,"effort":"xhigh","pictures":true,"transcribe":true,"speak":true,"voice":"","problem":"Grund"}""",
            state,
        )
        // Ohne Server ist alles aus, auch wenn die Schalter noch an stehen.
        val none = DesktopAssistant.json(prefs.copy(url = ""), primary = false, problem = "Grund")
        for (key in listOf("complete", "primary", "enabled", "transcribe", "speak")) assertEquals(key, false, none.bool(key))
        assertNull(none.str("problem"))
        // Adresse und Token stehen nur dort, wo das Handy selbst fragt.
        val section = api.substringAfter("(Stufe 69, DesktopAssistant)\n").substringBefore("(Stufe 68, DesktopStoryTools)\n")
        val uses = section.lines().filter { ".token" in it || ".url" in it }.map { it.trim() }
        assertEquals(listOf("when (val reason = DesktopAssistant.reason(failure, detail, assistantPrefs().url)) {", "val server = LlmServer(prefs.url, prefs.token)"), uses)
    }

    @Test
    fun reasonsWithoutTheAddress() {
        assertEquals(DesktopAssistant.Reason.Address, DesktopAssistant.reason(ServerFailure.MOVED, "https://anders.example", url))
        assertEquals(DesktopAssistant.Reason.Server(ServerFailure.UNEXPECTED, "HTTP 500"), DesktopAssistant.reason(ServerFailure.UNEXPECTED, "HTTP 500", url))
        assertEquals("nennt den Server", DesktopAssistant.Reason.Server(ServerFailure.UNEXPECTED, ""), DesktopAssistant.reason(ServerFailure.UNEXPECTED, "Fehler auf KI.example.org", url))
        assertEquals("Text von Android", DesktopAssistant.Reason.Server(null, ""), DesktopAssistant.reason(null, "failed to connect to /10.0.0.7", url))
    }

    @Test
    fun changesOnlyWhatIsNamed() {
        assertEquals(DesktopAssistant.Change(web = true), DesktopAssistant.change(json("""{"id": 3, "t": "assistantSet", "web": true}""")))
        val change = DesktopAssistant.change(json("""{"enabled": false, "effort": "high", "instructions": " Duze alle. ", "voice": ""}"""))!!
        assertEquals(prefs.copy(enabled = false, effort = AssistantEffort.HIGH, instructions = "Duze alle."), change.on(prefs.copy(voice = "emma")))
        assertFalse(change.needsServer)
        assertTrue(DesktopAssistant.change(json("""{"speak": true}"""))!!.needsServer)
        val long = "x".repeat(AssistantRules.MAX_INSTRUCTIONS + 1)
        for (bad in listOf("{}", """{"enabled": null}""", """{"enabled": "ja"}""", """{"effort": "riesig"}""", """{"model": [5]}""", """{"instructions": "$long"}""", """{"web": true, "speak": 1}""")) {
            assertNull(bad.take(60), DesktopAssistant.change(json(bad)))
        }
    }

    @Test
    fun modeOfAChatLikeInTheApp() {
        val every = prefs.copy(chats = mapOf("c" to AssistantChat(AssistantMode.EVERY, 0)))
        assertEquals("off", DesktopAssistant.chatMode(prefs, true, conv(ConversationType.DIRECT)))
        assertEquals("every", DesktopAssistant.chatMode(every, true, conv(ConversationType.DIRECT)))
        assertEquals("in Gruppen nur auf Zuruf", "called", DesktopAssistant.chatMode(every, true, conv(ConversationType.GROUP)))
        assertNull("anonyme Gruppe", DesktopAssistant.chatMode(every, true, conv(ConversationType.GROUP, selfKey = "p")))
        assertNull("Zweitgerät", DesktopAssistant.chatMode(every, false, conv(ConversationType.DIRECT)))
        assertNull("ausgeschaltet", DesktopAssistant.chatMode(every.copy(enabled = false), true, conv(ConversationType.DIRECT)))

        assertTrue(DesktopAssistant.modeAllowed(conv(ConversationType.NETWORK, "dm"), AssistantMode.EVERY))
        assertFalse(DesktopAssistant.modeAllowed(conv(ConversationType.NETWORK, "group"), AssistantMode.EVERY))
        assertTrue(DesktopAssistant.modeAllowed(conv(ConversationType.GROUP), AssistantMode.CALLED))
        assertFalse(DesktopAssistant.modeAllowed(conv(ConversationType.BROADCAST), AssistantMode.CALLED))
        assertTrue("Ausschalten geht immer", DesktopAssistant.modeAllowed(conv(ConversationType.BROADCAST), AssistantMode.OFF))

        assertEquals(AssistantMode.CALLED, DesktopAssistant.mode(json("""{"mode": "called"}""")))
        assertNull(DesktopAssistant.mode(json("""{"mode": "alle"}""")))
        // Eine geänderte Wahl kommt mit der Chatliste.
        assertTrue(body("pushChats").contains("integrations?.assistant?.map { it.active to it.chats }"))
    }

    @Test
    fun onlyVoiceMessagesOneMayKeepBecomeText() {
        assertEquals("/v.ogg", DesktopAssistant.voicePath(message(MessageKind.VOICE, media = "/v.ogg")))
        assertNull("noch nicht geladen", DesktopAssistant.voicePath(message(MessageKind.VOICE)))
        assertNull(DesktopAssistant.voicePath(message(MessageKind.VOICE, media = "/v.ogg", viewOnce = true)))
        assertNull(DesktopAssistant.voicePath(message(MessageKind.VOICE, media = "/v.ogg", deleted = true)))
        assertNull(DesktopAssistant.voicePath(message(MessageKind.IMAGE, media = "/b.jpg")))
        // Erst `start` schickt die Aufnahme los, und nur mit eingeschaltetem Umwandeln.
        val transcribe = body("transcribe")
        assertTrue(transcribe.indexOf("""request.bool("start") == true""") in 0..<transcribe.indexOf("store.request(path)"))
        assertTrue(transcribe.contains("if (!assistantPrefs().canTranscribe) fail(R.string.desktop_error_assistant_off)"))

        val answer = { s: Transcripts.State -> DesktopAssistant.transcriptJson(s) { "Grund" }.toString() }
        assertEquals("""{"state":"none"}""", answer(Transcripts.State.None))
        assertEquals("""{"state":"running"}""", answer(Transcripts.State.Running))
        assertEquals("""{"state":"done","text":"Moin"}""", answer(Transcripts.State.Done("Moin")))
        assertEquals("""{"state":"failed","reason":"Grund","again":true}""", answer(Transcripts.State.Failed(ServerFailure.BUSY)))
        assertEquals("""{"state":"failed","reason":"Grund","again":false}""", answer(Transcripts.State.Failed(null, tooLong = true)))
    }

    @Test
    fun readsAloudWhatTheAppWould() {
        assertTrue(DesktopAssistant.speakable(message(MessageKind.TEXT)))
        assertTrue(DesktopAssistant.speakable(message(MessageKind.IMAGE)))
        assertFalse(DesktopAssistant.speakable(message(MessageKind.IMAGE, viewOnce = true)))
        assertFalse(DesktopAssistant.speakable(message(MessageKind.TEXT, text = "  ")))
        assertFalse(DesktopAssistant.speakable(message(MessageKind.TEXT, deleted = true)))
        assertFalse(DesktopAssistant.speakable(message(MessageKind.POLL)))
        // Das größte Stück passt als base64 samt Hülle in eine Nachricht.
        assertTrue(DesktopAssistant.MAX_SOUND / 3L * 4 + 4096 < DesktopLink.MAX_MESSAGE)
        // Der Computer wartet 20 s auf eine Antwort.
        assertTrue(DesktopAssistant.WAIT_MS < 20_000)
    }

    @Test
    fun ownAway() {
        val now = 1_000_000L
        assertEquals(Away(now, 5_000_000, "Im Urlaub"), DesktopAssistant.away(json("""{"until": 5000000, "text": " Im Urlaub\n"}"""), now))
        assertEquals("schon begonnen", Away(10, 5_000_000), DesktopAssistant.away(json("""{"from": 10, "until": 5000000}"""), now))
        for (bad in listOf("""{"until": 1000000}""", """{"from": 5, "until": 6}""", """{"from": 2000000, "until": 1500000}""", """{"from": "x", "until": 5000000}""", """{"until": "x"}""")) {
            assertNull(bad, DesktopAssistant.away(json(bad), now))
        }
        assertTrue(DesktopAssistant.awayEnds(json("""{"t": "awaySet", "until": null}""")))
        assertFalse("Unlesbares beendet nichts", DesktopAssistant.awayEnds(json("""{"until": "x"}""")))
        assertEquals("""{"from":5,"until":2000000,"text":""}""", DesktopAssistant.awayJson(Away(5, 2_000_000), now).toString())
        assertEquals("vorbei", "{}", DesktopAssistant.awayJson(Away(5, 6), now).toString())
        assertEquals("{}", DesktopAssistant.awayJson(null, now).toString())
    }
}
