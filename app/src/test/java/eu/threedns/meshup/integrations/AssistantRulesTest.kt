package eu.threedns.meshup.integrations

import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Wo und worauf der KI-Assistent antwortet – vor allem: worauf nicht. */
class AssistantRulesTest {
    private val now = 1_800_000_000_000L

    private fun m(text: String?, id: String = "m", outgoing: Boolean = false, at: Long = now, sender: String = "anna") =
        MessageEntity(id = id, conversationId = "c", senderKey = sender, outgoing = outgoing, kind = MessageKind.TEXT, text = text, timestamp = at, sentAt = at)

    private fun conv(type: Int, kind: String? = null, selfKey: String? = null) =
        ConversationEntity(id = "c", type = type, createdAt = 0, lastActivity = 0, netKind = kind, selfKey = selfKey)

    @Test
    fun `Zuruf steht als eigenes Wort`() {
        for (yes in listOf("@ki wie spät?", "Hey @KI, hilf mal", "frag @ai", "@llm: hallo", "(@ki)")) assertTrue(yes, AssistantRules.called(yes))
        for (no in listOf("kira", "@kira kommst du?", "mail an info@ai.example", "ki", "@kino", "a@ki", null)) assertFalse("$no", AssistantRules.called(no))
    }

    @Test
    fun `auf sich selbst und andere Assistenten antwortet er nie`() {
        for (mode in AssistantMode.entries) {
            assertFalse(AssistantRules.triggers(m("🤖 Gern! Frag @ki noch einmal"), mode, toAssistant = true))
            assertFalse(AssistantRules.triggers(m("  🤖 Hallo"), mode, toAssistant = false))
        }
    }

    @Test
    fun `der Modus entscheidet`() {
        val plain = m("Hallo")
        val called = m("@ki Hallo")
        assertFalse(AssistantRules.triggers(called, AssistantMode.OFF, toAssistant = true))
        assertFalse(AssistantRules.triggers(plain, AssistantMode.CALLED, toAssistant = false))
        assertTrue(AssistantRules.triggers(plain, AssistantMode.CALLED, toAssistant = true))
        assertTrue(AssistantRules.triggers(called, AssistantMode.CALLED, toAssistant = false))
        assertTrue(AssistantRules.triggers(plain, AssistantMode.EVERY, toAssistant = false))
        // Eigene Nachrichten nur auf Zuruf.
        assertFalse(AssistantRules.triggers(m("Hallo", outgoing = true), AssistantMode.EVERY, toAssistant = false))
        assertTrue(AssistantRules.triggers(m("@ki übersetze das", outgoing = true), AssistantMode.CALLED, toAssistant = false))
    }

    @Test
    fun `nur auf echte Textnachrichten`() {
        val mode = AssistantMode.EVERY
        assertFalse(AssistantRules.triggers(m("Hallo").copy(kind = MessageKind.SYSTEM), mode, false))
        assertFalse(AssistantRules.triggers(m("Hallo").copy(kind = MessageKind.VOICE), mode, false))
        assertFalse(AssistantRules.triggers(m("Hallo").copy(deleted = true), mode, false))
        assertFalse(AssistantRules.triggers(m("  "), mode, false))
        assertFalse(AssistantRules.triggers(m("Hallo").copy(forwarded = true), mode, false))
        assertFalse(AssistantRules.triggers(m("Schön!").copy(storyId = "s"), mode, false))
        assertFalse(AssistantRules.triggers(m("Einladung").copy(netInvite = "{}"), mode, false))
    }

    @Test
    fun `jede Nachricht gibt es nur in Einzelchats, auch in Netzen`() {
        val every = AssistantMode.EVERY
        assertEquals(every, AssistantRules.mode(conv(ConversationType.DIRECT), every))
        assertEquals(every, AssistantRules.mode(conv(ConversationType.NETWORK, "dm"), every))
        assertEquals(AssistantMode.CALLED, AssistantRules.mode(conv(ConversationType.GROUP), every))
        assertEquals(AssistantMode.CALLED, AssistantRules.mode(conv(ConversationType.NETWORK, "group"), every))
        assertEquals(AssistantMode.CALLED, AssistantRules.mode(conv(ConversationType.NETWORK, null), every))
        // Anonyme Gruppe, Kanal, Status-Chat, Space, Broadcast, Community: gar nicht.
        assertEquals(AssistantMode.OFF, AssistantRules.mode(conv(ConversationType.GROUP, selfKey = "p"), every))
        for (kind in listOf("status", "channel", "space")) assertFalse(kind, AssistantRules.available(conv(ConversationType.NETWORK, kind)))
        assertFalse(AssistantRules.available(conv(ConversationType.BROADCAST)))
        assertFalse(AssistantRules.available(conv(ConversationType.COMMUNITY)))
    }

    @Test
    fun `ohne Schreibrecht schweigt er`() {
        assertTrue(AssistantRules.mayWrite(conv(ConversationType.DIRECT), admin = false))
        assertFalse(AssistantRules.mayWrite(conv(ConversationType.GROUP).copy(active = false), admin = true))
        assertFalse(AssistantRules.mayWrite(conv(ConversationType.GROUP).copy(announce = true), admin = false))
        assertTrue(AssistantRules.mayWrite(conv(ConversationType.GROUP).copy(announce = true), admin = true))
        assertFalse(AssistantRules.mayWrite(conv(ConversationType.NETWORK, "dm").copy(netBlocked = true), admin = false))
        assertFalse(AssistantRules.mayWrite(conv(ConversationType.NETWORK, "group").copy(netReadOnly = true), admin = false))
    }

    @Test
    fun `Älteres und die Zeit vor dem Einschalten bleiben ohne Antwort`() {
        assertTrue(AssistantRules.fresh(m("a", at = now - 60_000), since = 0, now = now))
        assertFalse(AssistantRules.fresh(m("a", at = now - AssistantRules.WINDOW_MS - 1), since = 0, now = now))
        assertFalse(AssistantRules.fresh(m("a", at = now - 60_000), since = now - 30_000, now = now))
    }

    @Test
    fun `erledigt ist, was beantwortet wurde`() {
        val q = m("Wann kommst du?", "q")
        val own = m("Um acht", "o", outgoing = true, at = now + 1)
        val answer = m("🤖 Das sagt dir Dominic", "a", outgoing = true, at = now + 2).copy(replyToId = "q")
        assertFalse(AssistantRules.settled(q, emptyList(), summoned = false))
        assertTrue(AssistantRules.settled(q, listOf(answer), summoned = false))
        assertTrue(AssistantRules.settled(q, listOf(answer), summoned = true))
        // Der Nutzer war schneller – auf Zuruf antwortet der Assistent trotzdem.
        assertTrue(AssistantRules.settled(q, listOf(own), summoned = false))
        assertFalse(AssistantRules.settled(q, listOf(own), summoned = true))
        // Die Gegenseite schreibt weiter: eine Antwort auf die letzte genügt.
        assertTrue(AssistantRules.settled(q, listOf(m("Hallo??", "q2", at = now + 1)), summoned = false))
        // Hinweise und Anrufe zählen nicht als Antwort.
        assertFalse(AssistantRules.settled(q, listOf(own.copy(kind = MessageKind.SYSTEM), own.copy(kind = MessageKind.CALL)), summoned = false))
    }

    @Test
    fun `eigene Nachricht im Netz bleibt nach der Bestätigung dieselbe`() {
        val sent = m("@ki hallo", "txn", outgoing = true).copy(netTxn = "txn")
        val confirmed = sent.copy(id = "\$event")
        assertEquals(AssistantRules.stableId(sent), AssistantRules.stableId(confirmed))
        val answer = m("🤖 Hallo", "a", outgoing = true, at = now + 1).copy(replyToId = "txn")
        assertTrue(AssistantRules.settled(confirmed, listOf(answer), summoned = true))
    }

    @Test
    fun `der Verlauf nennt Namen und fasst zusammen`() {
        val names = mapOf("anna" to "Anna", "ich" to "Dominic")
        val history = AssistantRules.history(
            listOf(
                m("🤖 Ganz alt", "0", outgoing = true, sender = "ich"),
                m("Hallo", "1"),
                m("Bist du da?", "2"),
                m("geheim", "3").copy(viewOnce = true),
                m("weg", "4").copy(deleted = true),
                m("🤖 Er ist gleich da", "5", outgoing = true, sender = "ich"),
                m("Bin da", "6", outgoing = true, sender = "ich"),
                m("🤖 von Annas Assistent", "7"),
            ),
        ) { names.getValue(it.senderKey) }
        assertEquals(
            listOf(
                LlmMessage("user", "Anna: Hallo\nAnna: Bist du da?"),
                LlmMessage("assistant", "Er ist gleich da"),
                LlmMessage("user", "Dominic: Bin da\nAnna: 🤖 von Annas Assistent"),
            ),
            history,
        )
    }

    private fun voice(id: String, at: Long = now) = m(null, id, at = at).copy(kind = MessageKind.VOICE, mediaPath = "/v/$id.ogg")

    @Test
    fun `auf Sprachnachrichten antwortet er nur, wenn er sie sich anhören darf`() {
        val every = AssistantMode.EVERY
        assertFalse(AssistantRules.triggers(voice("v"), every, false, hears = false))
        assertTrue(AssistantRules.triggers(voice("v"), every, false, hears = true))
        // Die Aufnahme einer langen kommt erst nach – sie zählt trotzdem schon.
        assertTrue(AssistantRules.triggers(voice("v").copy(mediaPath = null, fileId = "f"), every, false, hears = true))
        // Auf Zuruf: nur als Antwort auf eine seiner Nachrichten.
        assertFalse(AssistantRules.triggers(voice("v"), AssistantMode.CALLED, false, hears = true))
        assertTrue(AssistantRules.triggers(voice("v"), AssistantMode.CALLED, true, hears = true))
        assertFalse(AssistantRules.triggers(voice("v"), AssistantMode.OFF, true, hears = true))
        val no = listOf(
            voice("1").copy(viewOnce = true), voice("2").copy(deleted = true), voice("3").copy(outgoing = true), voice("4").copy(forwarded = true),
            voice("5").copy(storyId = "s"), voice("6").copy(radio = true, played = true),
        )
        for (v in no) assertFalse(v.id, AssistantRules.triggers(v, every, false, hears = true))
        assertTrue("Funkspruch, den hier niemand gehört hat", AssistantRules.triggers(voice("7").copy(radio = true), every, false, hears = true))
        assertTrue("schon angehört", AssistantRules.triggers(voice("8").copy(played = true), every, false, hears = true))
    }

    @Test
    fun `Umwandeln gilt nie rückwirkend und nur mit Server`() {
        val on = AssistantPrefs(url = "https://a.de", transcribe = true, transcribeSince = now)
        assertTrue(on.hears(voice("v")))
        assertFalse(on.hears(voice("v", at = now - 1)))
        assertFalse(on.copy(transcribe = false).hears(voice("v")))
        assertFalse(on.copy(url = "").hears(voice("v")))
    }

    @Test
    fun `eine Sprachnachricht danach löst die Textnachricht ab, wenn er sie sich anhören darf`() {
        val q = m("Bist du da?", "q")
        val later = listOf(voice("v", at = now + 1))
        assertFalse(AssistantRules.settled(q, later, summoned = false))
        assertTrue(AssistantRules.settled(q, later, summoned = false) { true })
        assertFalse(AssistantRules.settled(q, later, summoned = true) { true })
        // Eigenes Gesprochenes: Der Nutzer hat selbst geantwortet.
        assertTrue(AssistantRules.settled(voice("v"), listOf(voice("o", at = now + 1).copy(outgoing = true)), summoned = false) { true })
    }

    @Test
    fun `welche Sprachnachrichten er sich anhört`() {
        val old = voice("alt")
        val texts = (1..12).map { m("$it", "t$it") }
        val question = m("@ki was sagt sie?", "q")
        assertEquals(emptyList<MessageEntity>(), AssistantRules.voices(listOf(old) + texts + question, null))
        assertEquals(listOf(old), AssistantRules.voices(listOf(old) + texts + question, old))
        val chat = listOf(voice("a"), voice("b"), voice("c"), voice("own"))
        assertEquals(listOf("own", "a", "c"), AssistantRules.voices(chat, chat[0]).map { it.id })
        val hidden = listOf(voice("1").copy(viewOnce = true), voice("2").copy(deleted = true), voice("3").copy(mediaPath = null), photo("4"))
        assertEquals(emptyList<MessageEntity>(), AssistantRules.voices(hidden + question, hidden[0]))
    }

    @Test
    fun `worum es geht, darf länger sein`() {
        val words = "x".repeat(4_000)
        val spoken = AssistantRules.history(listOf(voice("a"), voice("b")), transcript = { words }) { "Anna" }.single().text
        assertEquals(listOf(1_500, 4_000 + "[Sprachnachricht] ".length), spoken.lines().map { it.length - "Anna: ".length })
        // Von weiter oben zitiert: ganz im Zitat; im Verlauf vorhanden: dort ganz, im Zitat nur der Anfang.
        val question = m("@ki fass zusammen", "q").copy(replyToId = "a")
        val older = AssistantRules.history(listOf(question), quoted = voice("a"), transcript = { words }) { "Anna" }.single().text
        assertTrue(words in older)
        val inside = AssistantRules.history(listOf(voice("a"), question), quoted = voice("a"), transcript = { words }) { "Anna" }.single().text
        assertTrue(words in inside.lines()[0])
        assertTrue(inside.lines()[1].length < 400)
    }

    private fun photo(id: String, text: String? = null, at: Long = now) = m(text, id, at = at).copy(kind = MessageKind.IMAGE, mediaPath = "/m/$id.jpg")

    @Test
    fun `auf ein Bild antwortet er nur mit Worten dazu`() {
        assertFalse(AssistantRules.triggers(photo("b"), AssistantMode.EVERY, false))
        assertTrue(AssistantRules.triggers(photo("b", "Was ist das?"), AssistantMode.EVERY, false))
        assertFalse(AssistantRules.triggers(photo("b", "Was ist das?"), AssistantMode.CALLED, false))
        assertTrue(AssistantRules.triggers(photo("b", "@ki was ist das?"), AssistantMode.CALLED, false))
        assertFalse(AssistantRules.triggers(photo("b", "@ki was ist das?").copy(viewOnce = true), AssistantMode.CALLED, false))
    }

    @Test
    fun `welche Bilder er sieht`() {
        val old = photo("alt")
        val texts = (1..12).map { m("$it", "t$it") }
        val question = m("@ki was ist das?", "q")
        // Zu weit oben: nur, wenn die Frage darauf antwortet.
        assertEquals(emptyList<MessageEntity>(), AssistantRules.pictures(listOf(old) + texts + question, null))
        assertEquals(listOf(old), AssistantRules.pictures(listOf(old) + texts + question, old))
        // Das eigene zuerst, dann das zitierte, dann die neuesten – höchstens drei, jedes einmal.
        val own = photo("own", "@ki und das?")
        val chat = listOf(photo("a"), photo("b"), photo("c"), own)
        assertEquals(listOf("own", "a", "c"), AssistantRules.pictures(chat, chat[0]).map { it.id })
        // Sticker, Gelöschtes, Einmaliges und Fehlendes nie.
        val hidden = listOf(photo("1").copy(sticker = "{}"), photo("2").copy(deleted = true), photo("3").copy(viewOnce = true), photo("4").copy(mediaPath = null))
        assertEquals(emptyList<MessageEntity>(), AssistantRules.pictures(hidden + question, hidden[2]))
    }

    @Test
    fun `Bilder stehen nummeriert im Verlauf und hängen in dieser Reihenfolge an`() {
        val images = mapOf("b1" to "data:1", "b3" to "data:3")
        val history = AssistantRules.history(
            listOf(photo("b1", "Schau"), m("🤖 Schön", "a", outgoing = true), photo("b2"), photo("b3", "@ki und das?")),
            images,
        ) { "Anna" }
        assertEquals(
            listOf(
                LlmMessage("user", "Anna: [Bild 1] Schau", listOf("data:1")),
                LlmMessage("assistant", "Schön"),
                LlmMessage("user", "Anna: [Bild]\nAnna: [Bild 2] @ki und das?", listOf("data:3")),
            ),
            history,
        )
    }

    @Test
    fun `worauf die Frage antwortet, steht dabei`() {
        val old = photo("alt", "Urlaub")
        val near = photo("b", at = now - 5)
        val question = m("@ki was ist das?", "q").copy(replyToId = "alt")
        val history = AssistantRules.history(listOf(near, question), mapOf("alt" to "data:alt", "b" to "data:b"), quoted = old) { "Anna" }
        assertEquals(
            listOf(LlmMessage("user", "Anna: [Bild 1]\nAnna (Antwort auf Anna: „[Bild 2] Urlaub“): @ki was ist das?", listOf("data:b", "data:alt"))),
            history,
        )
        // Steht das Zitierte im Verlauf, hängt sein Bild nur dort an.
        val inside = AssistantRules.history(listOf(near, question.copy(replyToId = "b")), mapOf("b" to "data:b"), quoted = near) { "Anna" }
        assertEquals(listOf(LlmMessage("user", "Anna: [Bild 1]\nAnna (Antwort auf Anna: „[Bild 1]“): @ki was ist das?", listOf("data:b"))), inside)
    }

    @Test
    fun `Sprachnachrichten nur mit schon umgewandeltem Text`() {
        val voices = listOf(m(null, "v1").copy(kind = MessageKind.VOICE), m(null, "v2").copy(kind = MessageKind.VOICE), m("@ki?", "q"))
        val history = AssistantRules.history(voices, transcript = { if (it.id == "v1") "Ich komme später" else null }) { "Anna" }
        assertEquals("Anna: [Sprachnachricht] Ich komme später\nAnna: [Sprachnachricht]\nAnna: @ki?", history.single().text)
    }

    @Test
    fun `ein langer Verlauf wird vorn gekürzt, die letzte Nachricht bleibt`() {
        val long = (1..40).map { m("$it " + "x".repeat(3_000), "$it") }
        val text = AssistantRules.history(long) { "Anna" }.joinToString("") { it.text }
        assertTrue(text.length < 13_000)
        assertTrue("40 xxx" in text)
        assertFalse("Anna: 1 x" in text)
    }

    @Test
    fun `die Antwort ist gekennzeichnet und ohne Nachdenken`() {
        assertEquals("🤖 Hallo!", AssistantRules.message("<think>Was sage ich?\n\nHm.</think>\n\nHallo!"))
        assertEquals("🤖 Hallo!", AssistantRules.message("🤖 Hallo!"))
        assertEquals("🤖 a\n\nb", AssistantRules.message("a\n\n\n\nb"))
        // Aus dem Verlauf abgeschaute Namen vor der Antwort.
        for (raw in listOf("KI: Hallo!", "🤖 KI: Hallo!", "**KI-Assistent:** Hallo!", "Dominic: Hallo!", "KI: 🤖 Hallo!")) {
            assertEquals(raw, "🤖 Hallo!", AssistantRules.message(raw, "Dominic"))
        }
        assertEquals("🤖 Kim: das ist ein Name", AssistantRules.message("Kim: das ist ein Name", "Dominic"))
        // Markdown zeigen Chats nicht an.
        assertEquals("🤖 Laut Tagesschau (https://www.tagesschau.de/a-1.html) ja.", AssistantRules.message("Laut [Tagesschau](https://www.tagesschau.de/a-1.html) ja."))
        assertEquals("🤖 https://a.example", AssistantRules.message("[https://a.example](https://a.example)"))
        assertEquals("🤖 Kurz\n*Wichtig:* 2 ** 3 [x] (y)", AssistantRules.message("## Kurz\n**Wichtig:** 2 ** 3 [x] (y)"))
        assertNull(AssistantRules.message(""))
        assertNull(AssistantRules.message("<think>abgeschnitten, nie fertig geworden"))
        val long = AssistantRules.message("😀".repeat(5_000))!!
        assertTrue(long.length <= AssistantRules.MAX_ANSWER + 6)
        assertTrue(long.endsWith(" …"))
        assertTrue(AssistantRules.isAnswer(long))
    }

    @Test
    fun `Obergrenze je Chat und Stunde`() {
        val limit = AssistantRules.Limit(max = 2, windowMs = 1_000)
        assertTrue(limit.take("a", 0))
        assertTrue(limit.take("a", 10))
        assertFalse(limit.take("a", 20))
        assertTrue("anderer Chat", limit.take("b", 20))
        assertTrue("die erste ist abgelaufen", limit.take("a", 1_000))
        assertFalse(limit.take("a", 1_005))
    }

    @Test
    fun `Chats mit Assistent als Text`() {
        val chats = mapOf("x:ab:!raum:bridge.meshup.invalid" to AssistantChat(AssistantMode.EVERY, 5), "k2" to AssistantChat(AssistantMode.CALLED, 9))
        assertEquals(chats, AssistantChats.decode(AssistantChats.encode(chats)))
        assertEquals(emptyMap<String, AssistantChat>(), AssistantChats.decode(null))
        assertEquals(setOf("ok"), AssistantChats.decode("aus 1 a\nquatsch 1 b\nalle x c\nalle 1 \nalle 1 ok").keys)
    }

    @Test
    fun `eingeschaltet gilt erst mit Server, und nie rückwirkend`() {
        val chats = mapOf("c" to AssistantChat(AssistantMode.EVERY, 100))
        assertEquals(AssistantMode.OFF, AssistantPrefs(enabled = true, chats = chats).mode("c"))
        assertEquals(AssistantMode.OFF, AssistantPrefs(enabled = false, url = "https://a.de", chats = chats).mode("c"))
        val on = AssistantPrefs(enabled = true, url = "https://a.de", since = 500, chats = chats)
        assertEquals(AssistantChat(AssistantMode.EVERY, 500), on.chat("c"))
        assertNull(on.chat("andere"))
    }
}
