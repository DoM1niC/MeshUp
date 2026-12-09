package eu.threedns.meshup.desktop

import eu.threedns.meshup.R
import eu.threedns.meshup.share.ChatFixtures
import eu.threedns.meshup.share.ChatTargets
import eu.threedns.meshup.share.NetPicks
import eu.threedns.meshup.share.ResolvedTargets
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** Protokoll mit dem Computer: Hello, Absage, Fehlercodes – und dass ältere Gegenstellen weiter passen. */
class DesktopProtocolTest {
    @Test
    fun helloCarriesLevelVersionAndPushNextToTheOldFields() {
        val hello = DesktopProtocol.hello("Anna", null, "0.1.150", "https://push.example.org/upX?up=1")
        // Felder, die ältere Computer lesen, unverändert.
        assertEquals("Anna", hello.str("name"))
        assertEquals(JsonNull, hello["secret"])
        assertEquals(1, hello["version"]!!.jsonPrimitive.int)
        assertEquals(1, hello["calls"]!!.jsonPrimitive.int)
        // Neu ab Stufe 4.
        assertEquals(DesktopProtocol.API_LEVEL, hello["api"]!!.jsonPrimitive.int)
        assertEquals(DesktopProtocol.API_LEVEL, hello.int("api"))
        assertEquals("0.1.150", hello.str("appVersion"))
        assertEquals("https://push.example.org/upX?up=1", hello.str("push"))

        val pairing = DesktopProtocol.hello("Anna", "c2VjcmV0", "0.1.150", null)
        assertEquals("c2VjcmV0", pairing.str("secret"))
        assertEquals(JsonNull, pairing["push"])
    }

    @Test
    fun newPushAddressGoesOnlyToComputersFromLevel8AndOnlyWhenItChanged() {
        val old = "https://push.example.org/upOld?up=1"
        val new = "https://push.example.org/upNew?up=1"
        assertTrue(DesktopProtocol.pushUpdateNeeded(8, old, new))
        assertTrue("Push eingeschaltet", DesktopProtocol.pushUpdateNeeded(8, null, new))
        assertTrue("Push ausgeschaltet", DesktopProtocol.pushUpdateNeeded(9, old, null))
        assertFalse("schon bekannt", DesktopProtocol.pushUpdateNeeded(8, new, new))
        assertFalse("ohne Push bleibt ohne Push", DesktopProtocol.pushUpdateNeeded(8, null, null))
        // Ältere Computer überlesen die Nachricht – sie bekommen sie gar nicht erst, es gilt die Adresse aus dem Hello.
        assertFalse(DesktopProtocol.pushUpdateNeeded(7, old, new))
        assertFalse(DesktopProtocol.pushUpdateNeeded(null, old, new))

        val update = DesktopProtocol.pushUpdate(new)
        assertEquals("push", update.str("t"))
        assertEquals(new, update.str("push"))
        assertEquals(JsonNull, DesktopProtocol.pushUpdate(null)["push"])
        assertFalse("keine Anfrage: ohne id", update.containsKey("id"))
    }

    @Test
    fun computerConfirmsTheNewPushAddress() {
        val msg = { json: String -> Json.parseToJsonElement(json).jsonObject }
        assertEquals("https://push.example.org/upNew?up=1", DesktopProtocol.pushAck(msg("""{"t":"pushOk","push":"https://push.example.org/upNew?up=1"}"""))?.push)
        val off = DesktopProtocol.pushAck(msg("""{"t":"pushOk","push":null}"""))
        assertTrue("Push aus ist auch eine Bestätigung", off != null)
        assertNull(off!!.push)
        assertNull(DesktopProtocol.pushAck(msg("""{"t":"pushOk"}"""))?.push)
        assertNull(DesktopProtocol.pushAck(msg("""{"t":"pong"}""")))
        assertNull(DesktopProtocol.pushAck(msg("""{"t":"event","e":"chats"}""")))
    }

    @Test
    fun rejectionFromTheComputer() {
        val msg = { json: String -> Json.parseToJsonElement(json).jsonObject }
        assertEquals("unknown-phone", DesktopProtocol.rejection(msg("""{"t":"rejected","reason":"unknown-phone"}""")))
        assertEquals("not-paired", DesktopProtocol.rejection(msg("""{"t":"rejected","reason":"not-paired"}""")))
        assertEquals("ohne Grund", DesktopProtocol.REFUSED, DesktopProtocol.rejection(msg("""{"t":"rejected"}""")))
        assertNull(DesktopProtocol.rejection(msg("""{"t":"ping"}""")))
        assertNull(DesktopProtocol.rejection(msg("""{"t":"event","e":"chats"}""")))
    }

    @Test
    fun errorsCarryACodeForNewComputersAndTheTextForOldOnes() {
        val e = DesktopProtocol.error(7, "Unbekannte Anfrage", "UNKNOWN_REQUEST")
        assertEquals(7, e.int("id"))
        assertEquals(false, e.bool("ok"))
        assertEquals("Unbekannte Anfrage", e.str("error"))
        assertEquals("UNKNOWN_REQUEST", e.str("code"))
        assertFalse(DesktopProtocol.error(8, "kaputt", null).containsKey("code"))
    }

    @Test
    fun errorCodesFollowTheResourceNames() {
        val codes = DesktopApi.ERROR_CODES
        assertEquals("UNKNOWN_REQUEST", codes[R.string.desktop_error_unknown_request])
        // Jeder Code = Name der Ressource ohne „desktop_error_“, groß geschrieben.
        val names = R.string::class.java.fields.associate { it.getInt(null) to it.name }
        codes.forEach { (id, code) ->
            val name = names.getValue(id)
            assertTrue(name, name.startsWith("desktop_error_"))
            assertEquals(name, name.removePrefix("desktop_error_").uppercase(), code)
        }
        // Was DesktopApi mit fail() wirft, hat einen Code.
        val used = Regex("""fail\(R\.string\.(desktop_error_\w+)\)""").findAll(File("src/main/java/eu/threedns/meshup/desktop/DesktopApi.kt").readText())
            .map { it.groupValues[1] }.toSet()
        val coded = codes.keys.map { names.getValue(it) }.toSet()
        assertEquals(emptySet<String>(), used - coded)
    }

    @Test
    fun linkedDesktopsWithoutRejectionStillLoad() {
        val json = Json { ignoreUnknownKeys = true }
        // So schreibt eine ältere App die Liste.
        val old = json.decodeFromString(LinkedDesktop.serializer(), """{"key":"ab","name":"Laptop","addresses":["10.0.0.2:47475"],"pairedAt":1,"lastSeen":2}""")
        assertNull(old.rejection)
        assertEquals(0L, old.rejectedAt)
        // Ohne Absage bleibt das JSON wie bisher; mit Absage übergeht eine ältere App die neuen Felder.
        assertFalse(json.encodeToString(LinkedDesktop.serializer(), old).contains("rejection"))
        val rejected = old.copy(rejection = DesktopProtocol.REJECT_UNKNOWN_PHONE, rejectedAt = 99)
        val again = json.decodeFromString(LinkedDesktop.serializer(), json.encodeToString(LinkedDesktop.serializer(), rejected))
        assertEquals(rejected, again)
    }
}

/** Lebenszeichen, Wartezeiten und Absage-Regeln. */
class LinkTimingTest {
    @Test
    fun livenessCountsOnlyWhatComesFromTheComputer() {
        val l = LinkLiveness(pingAfterMs = 25_000, deadAfterMs = 60_000, now = 0, minRate = 1000)
        assertEquals(LinkLiveness.Action.NONE, l.check(1_000))
        assertEquals(LinkLiveness.Action.PING, l.check(25_000))
        l.pinged(25_000)
        l.sent(25_000, 20)
        assertEquals(LinkLiveness.Action.NONE, l.check(25_001))
        // Eigene Pings halten die Verbindung nicht am Leben: 60 s ohne alles vom Computer (+20 ms für 20 Byte).
        l.pinged(50_000)
        l.sent(50_000, 20)
        assertEquals(LinkLiveness.Action.NONE, l.check(60_039))
        // Nicht gleich trennen: erst nachfragen, 5 s Antwortfrist.
        assertEquals(LinkLiveness.Action.PROBE, l.check(60_040))
        assertEquals("nur eine Nachfrage", LinkLiveness.Action.NONE, l.check(60_041))
        assertEquals("die Schleife wacht zur Frist auf", 4_999L, l.nextCheckIn(60_041))
        assertEquals(LinkLiveness.Action.NONE, l.check(65_039))
        assertEquals(LinkLiveness.Action.DEAD, l.check(65_040))
        l.received(65_050)
        assertEquals(LinkLiveness.Action.NONE, l.check(65_051))
    }

    @Test
    fun silenceAfterDeepSleepIsAskedAboutNotTrusted() {
        // Standby: Die Prüfung kommt spät (Zeitgeber standen), der Browser-Tab im Hintergrund pingt nur einmal je Minute.
        val l = LinkLiveness(pingAfterMs = 25_000, deadAfterMs = 60_000, now = 0)
        assertEquals(LinkLiveness.Action.PROBE, l.check(600_000))
        l.pinged(600_000)
        l.sent(600_000, 12)
        // Der Computer antwortet sofort: Die Verbindung bleibt.
        l.received(600_300)
        assertEquals(LinkLiveness.Action.NONE, l.check(606_000))
        assertEquals(LinkLiveness.Action.NONE, l.check(620_000))
        // Die nächste lange Stille: wieder nachfragen – ohne Antwort ist er weg.
        assertEquals(LinkLiveness.Action.PROBE, l.check(700_000))
        assertEquals(LinkLiveness.Action.NONE, l.check(704_999))
        assertEquals(LinkLiveness.Action.DEAD, l.check(705_000))
    }

    @Test
    fun pingAlsoWhenOnlyWeSend() {
        // Etwa im Anruf: Wir schicken laufend Ton, vom Computer kommt nichts – nachfragen, nicht abwarten.
        val l = LinkLiveness(pingAfterMs = 25_000, deadAfterMs = 60_000, now = 0)
        var now = 0L
        while (now < 25_000) {
            l.sent(now, 200)
            now += 20
        }
        assertEquals(LinkLiveness.Action.PING, l.check(now))
        l.pinged(now)
        l.sent(now, 200)
        assertEquals("nicht bei jeder Prüfung", LinkLiveness.Action.NONE, l.check(now + 20))
        assertEquals("nächste Nachfrage nach 25 s", 25_000L, l.nextCheckIn(now))
        l.received(now + 100)
        assertEquals(LinkLiveness.Action.NONE, l.check(now + 24_000))
    }

    @Test
    fun bigSendsExtendTheDeadlineProbesShortenIt() {
        val l = LinkLiveness(pingAfterMs = 25_000, deadAfterMs = 60_000, now = 0, minRate = 32 * 1024)
        l.sent(0, 4 * 1024 * 1024) // 4 MiB zum Computer: 128 s bei 32 KiB/s
        assertEquals(LinkLiveness.Action.PING, l.check(100_000))
        assertEquals(LinkLiveness.Action.PROBE, l.check(188_000))
        assertEquals(LinkLiveness.Action.NONE, l.check(192_999))
        assertEquals(LinkLiveness.Action.DEAD, l.check(193_000))

        val p = LinkLiveness(pingAfterMs = 25_000, deadAfterMs = 60_000, now = 0)
        p.probe(1_000, 4_000)
        assertEquals(LinkLiveness.Action.NONE, p.check(4_999))
        assertEquals("die Schleife wacht zur Frist auf", 4_000L, p.nextCheckIn(1_000))
        assertEquals(LinkLiveness.Action.DEAD, p.check(5_000))
        p.received(5_100)
        assertEquals("Antwort hebt die Nachfrage auf", LinkLiveness.Action.NONE, p.check(9_000))
        assertEquals("nächster Ping", 25_000 - 9_000L, p.nextCheckIn(9_000))
    }

    @Test
    fun backoffDoublesUpToTheLimitAndStartsOverAfterANudge() {
        val b = ReconnectBackoff(2_000, 60_000)
        assertEquals(listOf(2_000L, 4_000L, 8_000L, 16_000L, 32_000L, 60_000L, 60_000L), List(7) { b.next() })
        b.reset()
        assertEquals(2_000L, b.next())
    }

    @Test
    fun theLongerTheComputerIsGoneTheRarerTheAttempts() {
        assertEquals(60_000L, LinkRetry.maxBackoff(0))
        assertEquals(60_000L, LinkRetry.maxBackoff(LinkKeepAwake.AWAY_MS - 1))
        assertEquals(5 * 60_000L, LinkRetry.maxBackoff(LinkKeepAwake.AWAY_MS))
        assertEquals(5 * 60_000L, LinkRetry.maxBackoff(60 * 60_000L - 1))
        assertEquals(15 * 60_000L, LinkRetry.maxBackoff(60 * 60_000L))
        assertEquals("nie gesehen: selten", 15 * 60_000L, LinkRetry.maxBackoff(Long.MAX_VALUE))

        // Die Grenze wächst mit der Zeit: von 60 s weiter verdoppeln bis 5 bzw. 15 Minuten.
        val b = ReconnectBackoff(2_000, LinkRetry.SHORT_MAX_BACKOFF_MS)
        repeat(6) { b.next(LinkRetry.SHORT_MAX_BACKOFF_MS) }
        assertEquals(60_000L, b.next(LinkRetry.SHORT_MAX_BACKOFF_MS))
        assertEquals(listOf(60_000L, 120_000L, 240_000L, 300_000L, 300_000L), List(5) { b.next(LinkRetry.MEDIUM_MAX_BACKOFF_MS) })
        assertEquals(listOf(300_000L, 600_000L, 900_000L, 900_000L), List(4) { b.next(LinkRetry.LONG_MAX_BACKOFF_MS) })
        // Wieder erreichbar gewesen (kleinere Grenze): sofort höchstens die.
        assertEquals(60_000L, b.next(LinkRetry.SHORT_MAX_BACKOFF_MS))
        b.reset()
        assertEquals("Netzwechsel: wieder kurz", 2_000L, b.next(LinkRetry.LONG_MAX_BACKOFF_MS))
    }

    @Test
    fun repeatedInstantClosesCountAsRejection() {
        val q = QuickCloses(3)
        assertFalse(q.record(accepted = false))
        assertFalse(q.record(accepted = false))
        assertTrue(q.record(accepted = false))
        q.reset()
        assertFalse(q.record(accepted = false))
        assertFalse("eine echte Verbindung setzt zurück", q.record(accepted = true))
        assertFalse(q.record(accepted = false))
        assertFalse(q.record(accepted = false))
    }

    @Test
    fun rejectedComputersAreRetriedRarely() {
        val at = 1_000_000L
        assertNull("nicht abgewiesen: sofort", LinkRetry.waitAfterRejection(null, 0, at))
        assertEquals(LinkRetry.REJECTED_RETRY_MS, LinkRetry.waitAfterRejection(DesktopProtocol.REJECT_UNKNOWN_PHONE, at, at))
        assertEquals(LinkRetry.REJECTED_RETRY_MS - 60_000, LinkRetry.waitAfterRejection(DesktopProtocol.REJECT_NOT_PAIRED, at, at + 60_000))
        assertNull("dann ein neuer Versuch", LinkRetry.waitAfterRejection(DesktopProtocol.REJECT_UNKNOWN_PHONE, at, at + LinkRetry.REJECTED_RETRY_MS))
        assertEquals(LinkRetry.REFUSED_RETRY_MS, LinkRetry.waitAfterRejection(DesktopProtocol.REFUSED, at, at))
        assertNull("Uhr zurückgestellt: nicht ewig warten", LinkRetry.waitAfterRejection(DesktopProtocol.REFUSED, at, at - 5_000))
    }
}

/** strings_desktoplink.xml: Englisch und Deutsch mit denselben Schlüsseln und Platzhaltern. */
class DesktopLinkStringsTest {
    private val en = load("values")
    private val de = load("values-de")

    @Test
    fun sameKeysAndPlaceholders() {
        assertEquals(en.keys, de.keys)
        en.keys.forEach { assertTrue("$it ohne Präfix desktop_link_", it.startsWith("desktop_link_")) }
        en.forEach { (name, text) -> assertEquals(name, placeholders(text), placeholders(de.getValue(name))) }
        assertEquals("Dieser Computer ist jetzt mit einem anderen Handy gekoppelt", de["desktop_link_rejected_other"])
        assertEquals("Mit Computer verbunden", de["desktop_link_notification"])
        assertEquals("Verbindet mit „%1\$s“ …", de["desktop_link_notification_connecting"])
        assertEquals("Computer „%1\$s“ nicht erreichbar · zuletzt %2\$s", de["desktop_link_notification_unreachable"])
        assertEquals("Computer „%1\$s“ nicht erreichbar", de["desktop_link_notification_unreachable_never"])
        assertEquals("Verbunden", de["desktop_link_status_connected"])
        assertEquals("Verbindet …", de["desktop_link_status_connecting"])
        assertEquals("Nicht erreichbar seit %1\$s", de["desktop_link_status_unreachable"])
        assertEquals("Computer “%1\$s” unreachable · last seen %2\$s", en["desktop_link_notification_unreachable"])
        assertEquals("Unreachable since %1\$s", en["desktop_link_status_unreachable"])
        // Der Schalter sagt, was er mit und ohne Push tut.
        assertTrue(de.getValue("desktop_link_keep_text").contains("weckt das Handy per Push"))
        assertTrue(de.getValue("desktop_link_keep_text_no_push").startsWith("Hält die Verbindung, solange der Computer erreichbar ist"))
        assertTrue(de.getValue("desktop_link_keep_text_no_push").contains("Ohne Push bleibt MeshUp dafür"))
    }

    @Test
    fun forwardTargetsLikeTheAppWithContactsWithoutChat() {
        // Stufe 15: dieselbe Auswahl wie „Weiterleiten an …“ in der App – Chats, MeshUp-Kontakte und Kontakte im Netz ohne Chat.
        val fx = ChatFixtures
        val chats = listOf(fx.netDm("ben", fx.ghost("2"), 400, "Ben WA"), fx.group("g1", 300, "Familie"), fx.direct('a', 200, "Anna"))
        val people = listOf(fx.netPerson("2", "Ben WA"), fx.netPerson("3", "Carl", phone = "+491703334444"), fx.netPerson("7", "Yvonne", favorite = true, avatar = "/y.jpg"))
        val net = NetPicks(people, emptyMap(), mapOf("whatsapp" to "WhatsApp"), "Netz", formatPhone = { it })
        val groups = ChatTargets.forForward(chats, listOf(fx.contact('a', "Anna"), fx.contact('d', "Dora")), "", "Gruppe", fx::title, net = net)
        val json = DesktopProtocol.forwardTargets(groups, { path -> "av:$path" }, loading = null)
        val sections = (json["sections"] as JsonArray).map { it.jsonObject }
        assertEquals(listOf("recent", "contacts", "network"), sections.map { it.str("section") })
        assertEquals("WhatsApp", sections[2].str("network"))
        assertNull(sections[0].str("network"))
        fun targets(i: Int) = (sections[i]["targets"] as JsonArray).map { it.jsonObject }
        assertEquals(listOf("Ben WA", "Familie", "Anna"), targets(0).map { it.str("title") })
        assertTrue(targets(0).none { it["newChat"]!!.jsonPrimitive.boolean })
        assertEquals("WhatsApp", targets(0)[0].str("netLabel"))
        assertTrue(targets(0)[1]["group"]!!.jsonPrimitive.boolean)
        assertEquals(listOf("Dora"), targets(1).map { it.str("title") })
        assertEquals(fx.key('d'), targets(1)[0].str("id"))
        assertTrue(targets(1)[0]["newChat"]!!.jsonPrimitive.boolean)
        // Netz: Favorit oben, mit Bild (für „avatar“ angemeldet), Nummer als Untertitel, x:-ID als Ziel.
        val net0 = targets(2)
        assertEquals(listOf("Yvonne", "Carl"), net0.map { it.str("title") })
        assertTrue(net0[0]["favorite"]!!.jsonPrimitive.boolean)
        assertEquals("av:/y.jpg", net0[0].str("avatarId"))
        assertNull(net0[1].str("avatarId"))
        assertEquals("+491703334444", net0[1].str("subtitle"))
        assertEquals(fx.ghost("3"), net0[1].str("id"))
        assertTrue(net0[1]["newChat"]!!.jsonPrimitive.boolean)
        assertEquals(JsonNull, json["loading"])
        // Die Kontaktliste des Netzes kommt noch: Name des Netzes, der Computer fragt dann noch einmal.
        assertEquals("WhatsApp", DesktopProtocol.forwardTargets(emptyList(), { null }, "WhatsApp").str("loading"))
        // Suche wie in der App, auch nach der Nummer.
        val found = DesktopProtocol.forwardTargets(ChatTargets.forForward(chats, emptyList(), "0170 333", "Gruppe", fx::title, net = net), { null }, null)
        assertEquals(listOf("Carl"), (found["sections"] as JsonArray).flatMap { (it.jsonObject["targets"] as JsonArray).map { t -> t.jsonObject.str("title") } })
    }

    @Test
    fun forwardOnlyToOfferedTargetsOnceInRequestOrder() {
        val offered = listOf("chat1", "x:bbbbbbbb:whatsapp:lid-3", "a".repeat(64))
        assertEquals(
            listOf("x:bbbbbbbb:whatsapp:lid-3", "chat1"),
            DesktopProtocol.forwardIds(listOf("x:bbbbbbbb:whatsapp:lid-3", "erfunden", "chat1", "chat1", "b".repeat(64)), offered),
        )
        assertEquals(emptyList<String>(), DesktopProtocol.forwardIds(emptyList(), offered))
    }

    @Test
    fun forwardResultNamesChatsAndFailures() {
        val json = DesktopProtocol.forwardResult(2, 1, "zu groß", 2, listOf(ResolvedTargets.Failure("Emil", "WhatsApp-Bridge antwortet nicht")))
        assertEquals(2, json.int("sent"))
        assertEquals(1, json.int("skipped"))
        assertEquals("zu groß", json.str("reason"))
        assertEquals(2, json.int("chats"))
        val failed = (json["failed"] as JsonArray).single().jsonObject
        assertEquals("Emil", failed.str("title"))
        assertEquals("WhatsApp-Bridge antwortet nicht", failed.str("reason"))
        assertEquals(15, DesktopProtocol.FORWARD_TARGETS_API)
        assertTrue(DesktopProtocol.API_LEVEL >= DesktopProtocol.FORWARD_TARGETS_API)
    }

    @Test
    fun mediaQualityNamesFollowTheAppsLevels() {
        // Einstellung mediaQuality = Ordinal von MediaQuality; der Computer kennt die Stufen beim Namen.
        assertEquals(
            eu.threedns.meshup.files.MediaQuality.entries.map { it.name.lowercase() },
            DesktopProtocol.QUALITY_NAMES,
        )
        assertEquals("low", DesktopProtocol.qualityName(0))
        assertEquals("medium", DesktopProtocol.qualityName(1))
        assertEquals("high", DesktopProtocol.qualityName(2))
        assertEquals("original", DesktopProtocol.qualityName(3))
        // Kaputte Einstellung: die Vorgabe der App („Mittel“), nie „Original“.
        assertEquals("medium", DesktopProtocol.qualityName(-1))
        assertEquals("medium", DesktopProtocol.qualityName(7))
        // Rückweg für „sendMedia“: hin und zurück dieselbe Stufe, Unbekanntes = Mittel.
        for (i in 0..3) assertEquals(i, DesktopProtocol.qualityOrdinal(DesktopProtocol.qualityName(i)))
        assertEquals(1, DesktopProtocol.qualityOrdinal(null))
        assertEquals(1, DesktopProtocol.qualityOrdinal("ORIGINAL"))
        assertEquals(1, DesktopProtocol.qualityOrdinal("best"))
    }

    private fun placeholders(text: String) = Regex("""%(\d+\$)?[a-z]""").findAll(text).map { it.value }.sorted().toList()

    private fun load(folder: String): Map<String, String> {
        // Gradle führt Unit-Tests im Modulordner (app/) aus.
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File("src/main/res/$folder/strings_desktoplink.xml")).documentElement
        val nodes = root.getElementsByTagName("string")
        return (0 until nodes.length).map { nodes.item(it) as Element }.associate { it.getAttribute("name") to it.textContent.trim() }
    }
}
