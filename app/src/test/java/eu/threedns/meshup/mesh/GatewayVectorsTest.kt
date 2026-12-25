package eu.threedns.meshup.mesh

import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.crypto.HandshakePattern
import eu.threedns.meshup.crypto.HandshakeState
import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.XEdDSA
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.db.StoryKind
import eu.threedns.meshup.devices.DeviceListRules
import eu.threedns.meshup.mesh.link.FrameType
import eu.threedns.meshup.mesh.protocol.AlbumInfo
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.CustomEmoji
import eu.threedns.meshup.mesh.protocol.DeviceEntry
import eu.threedns.meshup.mesh.protocol.DeviceKind
import eu.threedns.meshup.mesh.protocol.DeviceListBody
import eu.threedns.meshup.mesh.protocol.DeviceListCodec
import eu.threedns.meshup.mesh.protocol.Envelope
import eu.threedns.meshup.mesh.protocol.EnvelopeCrypto
import eu.threedns.meshup.mesh.protocol.FileOffer
import eu.threedns.meshup.mesh.protocol.Hello
import eu.threedns.meshup.mesh.protocol.LinkPreviewInfo
import eu.threedns.meshup.mesh.protocol.LinkProfile
import eu.threedns.meshup.mesh.protocol.LocationInfo
import eu.threedns.meshup.mesh.protocol.Mention
import eu.threedns.meshup.mesh.protocol.NetCall
import eu.threedns.meshup.mesh.protocol.NetError
import eu.threedns.meshup.mesh.protocol.NetLoginDisplay
import eu.threedns.meshup.mesh.protocol.NetLoginField
import eu.threedns.meshup.mesh.protocol.NetLoginFlow
import eu.threedns.meshup.mesh.protocol.NetMember
import eu.threedns.meshup.mesh.protocol.NetNetwork
import eu.threedns.meshup.mesh.protocol.NetNotice
import eu.threedns.meshup.mesh.protocol.NetPresence
import eu.threedns.meshup.mesh.protocol.NetSignal
import eu.threedns.meshup.mesh.protocol.NetUserLocal
import eu.threedns.meshup.mesh.protocol.NetWatch
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.mesh.protocol.PollInfo
import eu.threedns.meshup.mesh.protocol.PresenceSignal
import eu.threedns.meshup.mesh.protocol.SignedDeviceList
import eu.threedns.meshup.mesh.protocol.StickerInfo
import eu.threedns.meshup.mesh.protocol.TypingSignal
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer

/**
 * Testvektoren für das Bridge-Gateway (meshup_node/gateway, Plan „MeshUp-Bridges“ P2): Das Gateway spricht das
 * MeshUp-Protokoll in JavaScript nach – Noise X, Umschläge mit Auffüllen und Quittung, CBOR wie kotlinx, Hello,
 * Gerätelisten mit XEdDSA, SecureLink. Dieser Test erzeugt dafür feste Vektoren aus den Quellen der App (feste Schlüssel,
 * feste Ephemerals, fester Zufall beim Signieren) und vergleicht sie mit vectors/kotlin.json; die JS-Tests
 * (meshup_node/gateway/test/vectors.test.js) prüfen dieselbe Datei gegen ihren Nachbau.
 *
 * Ändert sich ein Format, schlägt dieser Test fehl. Neu erzeugen mit
 *   MESHUP_WRITE_VECTORS=1 gradle.sh "$PWD" :app:testDebugUnitTest --tests '*GatewayVectorsTest*'
 * und danach `cd relay && npm test`.
 */
class GatewayVectorsTest {

    private val file = File("../vectors/kotlin.json")

    @Test
    fun vectorsMatchTheCommittedFile() {
        val text = pretty.encodeToString(JsonElement.serializer(), vectors()) + "\n"
        if (System.getenv("MESHUP_WRITE_VECTORS") != null) {
            file.parentFile?.mkdirs()
            file.writeText(text)
            return
        }
        assertTrue("${file.path} fehlt – mit MESHUP_WRITE_VECTORS=1 erzeugen", file.exists())
        assertEquals("Formate geändert – Vektoren neu erzeugen (siehe Klassenkommentar)", file.readText(), text)
    }

    @Test
    fun deviceListVectorsAreJudgedLikeTheApp() {
        // Die erwarteten Ergebnisse stammen aus DeviceListRules.check selbst – hier nur, dass die Fälle wirklich verschieden sind.
        val lists = deviceLists()
        assertTrue(lists.any { it.valid } && lists.count { !it.valid } >= 4)
    }

    // ---------------------------------------------------------------- Schlüssel

    private fun key(name: String): KeyPair = KeyPair.fromPrivate(Crypto.sha256("MeshUp-vector/$name".toByteArray()))

    private fun random64(name: String): ByteArray = Crypto.sha512("MeshUp-vector-random/$name".toByteArray())

    private val account = key("account-a")
    private val phone2 = key("device-d1")
    private val desktop = key("device-d2")
    private val revokedDevice = key("device-revoked")
    private val bridge = key("bridge-b")
    private val stranger = key("stranger")

    private val t0 = 1_791_090_200_000L

    private fun keysJson() = buildJsonObject {
        for ((name, k) in listOf("a" to account, "d1" to phone2, "d2" to desktop, "r" to revokedDevice, "b" to bridge, "x" to stranger)) {
            put(name, buildJsonObject {
                put("private", k.privateKey.toHex())
                put("public", k.publicKey.toHex())
            })
        }
    }

    // ---------------------------------------------------------------- Noise X und Umschläge

    private fun noiseX(): JsonObject {
        val e = key("noise-x-ephemeral")
        val prologue = "MeshUp-vector-prologue".toByteArray()
        val payload = "Noise_X von A an B".toByteArray()
        val hs = HandshakeState(HandshakePattern.X, true, prologue, account, e, bridge.publicKey)
        val message = hs.writeMessage(payload)
        val resp = HandshakeState(HandshakePattern.X, false, prologue, bridge)
        assertTrue(resp.readMessage(message).contentEquals(payload))
        return buildJsonObject {
            put("initiatorStatic", account.privateKey.toHex())
            put("initiatorEphemeral", e.privateKey.toHex())
            put("responderStatic", bridge.privateKey.toHex())
            put("prologue", prologue.toHex())
            put("payload", payload.toHex())
            put("message", message.toHex())
            put("handshakeHash", hs.handshakeHash.toHex())
        }
    }

    private fun envelopes(): JsonArray = buildJsonArray {
        val cases = listOf(
            Triple("bridge-to-account", bridge to account, Codec.encodePayload(Payload.Message("m-1", t0, text = "[WA] Anna: Hallo"))),
            Triple("account-to-bridge", account to bridge, Codec.encodePayload(Payload.Message("m-2", t0 + 1, text = "@Anna Hallo zurück"))),
            Triple("empty-payload", phone2 to bridge, ByteArray(0)),
            Triple("block-boundary", bridge to desktop, ByteArray(124) { it.toByte() }),
        )
        for ((name, pair, payload) in cases) {
            val (sender, recipient) = pair
            val e = key("envelope-ephemeral/$name")
            val sealed = EnvelopeCrypto.seal(sender, recipient.publicKey, payload, t0, MeshEngine.ENVELOPE_TTL_MS, e)
            val opened = EnvelopeCrypto.open(recipient, Envelope.decode(sealed.envelope.encode()))
            assertTrue(opened.payload.contentEquals(payload))
            add(buildJsonObject {
                put("name", name)
                put("sender", sender.privateKey.toHex())
                put("recipient", recipient.privateKey.toHex())
                put("ephemeral", e.privateKey.toHex())
                put("createdAt", t0)
                put("ttl", MeshEngine.ENVELOPE_TTL_MS)
                put("payload", payload.toHex())
                put("envelope", sealed.envelope.encode().toHex())
                put("id", sealed.envelope.id.toHex())
                put("tag", sealed.envelope.tag.toHex())
                put("ackSecret", sealed.ackSecret.toHex())
                put("sealedSize", EnvelopeCrypto.sealedSize(payload.size))
            })
        }
    }

    // ---------------------------------------------------------------- Payloads (CBOR wie kotlinx)

    /** JSON-Fassung zum Vergleich der Felder: ByteArray als Zahlenliste (Bytes mit Vorzeichen), Standardwerte fehlen. */
    private val json = Json {
        encodeDefaults = false
        classDiscriminator = "#type"
    }
    private val pretty = Json { prettyPrint = true }

    private fun <T> entry(name: String, serializer: KSerializer<T>, value: T, bytes: ByteArray) = buildJsonObject {
        put("name", name)
        put("hex", bytes.toHex())
        put("json", json.encodeToJsonElement(serializer, value))
    }

    private fun payload(name: String, p: Payload) = entry(name, Payload.serializer(), p, Codec.encodePayload(p))

    private val text = Payload.Message("$" + "evt1:bridge.meshup.invalid", t0, text = "Hallo 👋 – Grüße")

    private fun payloads(): JsonArray = buildJsonArray {
        val list = signedList()
        add(payload("msg-text", text))
        add(
            payload(
                "msg-full",
                Payload.Message(
                    id = "m-full",
                    sentAt = t0 + 5,
                    text = "Wohin?",
                    replyTo = "m-0",
                    forwarded = true,
                    location = LocationInfo(52.5200066, 13.404954, accuracy = 4.5f),
                    expiresInMs = 86_400_000,
                    poll = PollInfo(listOf("Ja", "Nein", "Vielleicht"), multiple = false),
                    image = byteArrayOf(0, 1, 23, 24, 127, -128, -1, 100),
                    imageWidth = 2,
                    imageHeight = 4,
                    waveform = byteArrayOf(0, 64, -1),
                    audioDurationMs = 3006,
                ),
            ),
        )
        add(payload("msg-group", Payload.Message("m-g", t0, groupId = "6f1c3c1e-0000-4000-8000-000000000001", text = "In der Gruppe")))
        // Bridge-Link 1.7 (preview.v1): Text mit Linkvorschau des Absenders – das Gateway reicht sie als NetContent.preview weiter.
        add(
            payload(
                "msg-link",
                Payload.Message(
                    "m-link",
                    t0 + 11,
                    text = "Schau: 3dns.eu",
                    link = LinkPreviewInfo("https://3dns.eu", "3DNS", "Dienste aus Pirna", byteArrayOf(-1, -40, -1, -32, 0, 16, 74, 70)),
                ),
            ),
        )
        add(payload("read", Payload.ReadReceipt(listOf("m-1", "m-2"), t0 + 9)))
        add(payload("profile", Payload.Profile(name = "Anna", version = 3, intro = true, pushEndpoint = "https://push.example.org/upAbC?up=1")))
        add(payload("profile-bridge", Payload.Profile(name = "WhatsApp-Bridge", about = "Gateway", version = 1)))
        add(payload("delete", Payload.Delete(listOf("m-1"))))
        add(payload("edit", Payload.Edit("m-1", "Hallo (bearbeitet)", t0 + 60_000)))
        // Erwähnungen (Bridge-Link 1.13, mentions.v1): UTF-16-Bereiche samt „@“, „*“ = alle; in Netz-Chats Ghost-/Besitzer-IDs.
        add(
            payload(
                "msg-mentions",
                Payload.Message(
                    "m-mn",
                    t0 + 12,
                    groupId = "6f1c3c1e-0000-4000-8000-000000000001",
                    text = "😀 @Anna und @alle",
                    mentions = listOf(Mention("ab".repeat(32), 3, 5), Mention(Mention.ALL, 13, 5)),
                ),
            ),
        )
        add(payload("edit-mentions", Payload.Edit("m-mn", "@Bea bitte", t0 + 61_000, listOf(Mention("@whatsapp_lid-222:bridge.meshup.invalid", 0, 4)))))
        // Threads (Bridge-Link 1.17, thread.v1): Wurzel und Rückfall-Antwort (Matrix is_falling_back) bzw. echte Antwort im Thread.
        add(payload("msg-thread", Payload.Message("\$t2:bridge.meshup.invalid", t0 + 13, text = "Im Thread", replyTo = "\$t1:bridge.meshup.invalid", thread = "\$root:bridge.meshup.invalid", replyFallback = true)))
        add(payload("msg-thread-reply", Payload.Message("m-tr", t0 + 14, text = "Genau", replyTo = "m-t1", thread = "m-root")))
        add(payload("react", Payload.Reaction("m-1", "👍", at = t0 + 1)))
        add(payload("react-removed", Payload.Reaction("m-1", "", at = t0 + 2)))
        add(payload("vote", Payload.Vote("m-full", listOf(0, 2), at = t0 + 3)))
        // P7: Standort mit Name, Anschrift und Live-Kennung aus einem Netz, Karten.
        add(payload("msg-net-location", Payload.Message("\$loc:bridge.meshup.invalid", t0, location = LocationInfo(51.052, 13.7347, name = "Zwinger", address = "Theaterplatz 1, 01067 Dresden"))))
        add(payload("msg-net-live", Payload.Message("\$live:bridge.meshup.invalid", t0, text = "Bin unterwegs", location = LocationInfo(50.95265, 13.96065, accuracy = 12f, liveInNetwork = true))))
        add(payload("msg-net-vcard", Payload.Message("\$vcf:bridge.meshup.invalid", t0, text = "👤 Erika Mustermann", vcard = "BEGIN:VCARD\r\nVERSION:3.0\r\nFN:Erika Mustermann\r\nEND:VCARD\r\n")))
        add(payload("msg-net-ics", Payload.Message("\$ics:bridge.meshup.invalid", t0, text = "📅 Grillen", ics = "BEGIN:VCALENDAR\r\nBEGIN:VEVENT\r\nDTSTART:20261010T160000Z\r\nSUMMARY:Grillen\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n")))
        add(payload("timer", Payload.ChatTimer(disappearingMs = 604_800_000, at = t0)))
        add(payload("devices", Payload.DeviceList.of(list)))
        add(payload("md", Payload.MultiDevice(2, Codec.encodePayload(text), VECTOR_FEATURES)))
        add(
            payload(
                "mdd",
                Payload.FromDevice(
                    listVersion = 0,
                    inner = Codec.encodePayload(Payload.Message("m-d1", t0, text = "Vom Zweitgerät")),
                    senderVersion = 2,
                    listBody = list.body,
                    listSig = list.sig,
                    push = "https://push.example.org/upD1?up=1",
                    features = VECTOR_FEATURES,
                ),
            ),
        )
        add(payload("mdd-short", Payload.FromDevice(listVersion = 2, inner = Codec.encodePayload(Payload.ReadReceipt(listOf("x"), t0)), senderVersion = 2)))
        // Netze über eine Bridge
        add(
            payload(
                "net-hello",
                Payload.NetHello(
                    version = "0.1.0",
                    sourceUrl = "https://git.3dns.eu/dominic/meshup-bridge",
                    upstream = mapOf("go.mau.fi/mautrix-whatsapp" to "v0.2609.0", "maunium.net/go/mautrix" to "v0.26.0"),
                    networks = listOf(
                        NetNetwork(
                            "whatsapp",
                            "WhatsApp",
                            listOf(NetLoginFlow("phone", "Kopplungscode", "Mit Telefonnummer"), NetLoginFlow("qr", "QR-Code")),
                            caps = """{"disappearing_messages":true}""",
                        ),
                    ),
                    gateway = "0.1.0",
                    connected = true,
                    features = listOf("media.v1", "login.v1"),
                    owner = "@a_00000000:bridge.meshup.invalid",
                ),
            ),
        )
        add(payload("net-state", Payload.NetState("4935017672414", "whatsapp", "CONNECTED", remoteName = "+4935017672414", at = t0)))
        // Schnappschuss gebündelt (Hello.FEATURE_NET_BATCH): zwei kodierte Net*-Payloads mit je 4 Byte Länge.
        add(
            payload(
                "net-batch",
                Payload.NetBatch(
                    Payload.NetBatch.pack(
                        listOf(
                            Codec.encodePayload(Payload.NetState("4935017672414", "whatsapp", "CONNECTED", at = t0)),
                            Codec.encodePayload(Payload.NetChatGone("x:6f968465:chat1")),
                        ),
                    ),
                ),
            ),
        )
        add(
            payload(
                "net-login",
                Payload.NetLoginStep(
                    process = "p1",
                    type = "display_and_wait",
                    network = "whatsapp",
                    flow = "phone",
                    step = "fi.mau.whatsapp.login.phone_code",
                    instructions = "Code in WhatsApp eingeben",
                    display = NetLoginDisplay("code", "ABCD-EFGH", t0 + 180_000),
                    fields = listOf(NetLoginField("phone_number", "phone_number", "Telefonnummer", pattern = "^\\+[0-9]+$")),
                    webauthn = "{}".toByteArray(),
                ),
            ),
        )
        add(payload("net-login-start", Payload.NetLoginStart("phone", "whatsapp")))
        add(payload("net-login-submit", Payload.NetLoginSubmit("p1", input = mapOf("phone_number" to "+4935017672414"))))
        add(payload("net-login-cancel", Payload.NetLoginCancel("p1")))
        add(payload("net-logout", Payload.NetLogout("4935017672414")))
        add(
            payload(
                "net-chat",
                Payload.NetChat(
                    chatId = "!9BGcOc0OXeaev9XHH6v4rg:bridge.meshup.invalid",
                    network = "whatsapp",
                    kind = "dm",
                    login = "4935017672414",
                    remoteId = "227100908883975@lid",
                    name = "Dominic",
                    dmWith = "@whatsapp_lid-227100908883975:bridge.meshup.invalid",
                    members = listOf(NetMember("@whatsapp_lid-227100908883975:bridge.meshup.invalid", "Dominic"), NetMember("@a_00000000:bridge.meshup.invalid", role = "admin")),
                    caps = """{"edit":1,"reaction_count":1}""",
                    disappearingMs = 86_400_000,
                    userLocal = NetUserLocal(pinned = true, mutedUntil = -1, readUpTo = "\$evt0:bridge.meshup.invalid"),
                ),
            ),
        )
        // Bridge-Link 1.6: im Netz als ungelesen markiert, Favorit des Netzes (favorites.v1).
        add(
            payload(
                "net-chat-favorite",
                Payload.NetChat(
                    chatId = "!9BGcOc0OXeaev9XHH6v4rg:bridge.meshup.invalid",
                    network = "whatsapp",
                    kind = "dm",
                    login = "49350144044",
                    dmWith = "@whatsapp_lid-227100908883975:bridge.meshup.invalid",
                    userLocal = NetUserLocal(markedUnread = true, favorite = true),
                ),
            ),
        )
        // Bridge-Link 1.14: große Matrix-Gruppe mit gekürzter Liste (memberCount), Rollen und einem Gebannten (member.v1).
        add(
            payload(
                "net-chat-members",
                Payload.NetChat(
                    chatId = "!projekt:bridge.meshup.invalid",
                    network = "matrix",
                    kind = "group",
                    login = "mx-login-1",
                    name = "Projekt",
                    members = listOf(
                        NetMember("@a_00000000:bridge.meshup.invalid", role = "admin"),
                        NetMember("@matrix_carl=3aexample.org:bridge.meshup.invalid", "Carl", role = "member"),
                        NetMember("@matrix_dora=3aexample.org:bridge.meshup.invalid", "Dora", membership = "ban", role = "member"),
                    ),
                    caps = """{"member_actions":{"ban":2,"invite":2,"kick":2}}""",
                    memberCount = 1234,
                ),
            ),
        )
        // Bridge-Link 1.21: Kontakt des Einzelchats im Netz blockiert (block.v1), Entsperren geht dort nicht (no_unblock).
        add(
            payload(
                "net-chat-blocked",
                Payload.NetChat(
                    chatId = "!tgdm:bridge.meshup.invalid",
                    network = "telegram",
                    kind = "dm",
                    login = "tg-login-1",
                    name = "Eva",
                    dmWith = "@telegram_4711:bridge.meshup.invalid",
                    caps = """{"no_unblock":true,"reply":2}""",
                    blocked = true,
                ),
            ),
        )
        // Bridge-Link 1.25: Schreibrechte (readonly.v1) – Matrix-Raum mit Schreibstufe 50, ich 0 (Admins und Moderatoren), und
        // eine WhatsApp-Gruppe mit „nur Admins senden“; readOnly false steht da, wo die Bridge es weiß.
        add(
            payload(
                "net-chat-readonly",
                Payload.NetChat(
                    chatId = "!ankuendigungen:bridge.meshup.invalid",
                    network = "matrix",
                    kind = "group",
                    login = "mx-login-1",
                    name = "Ankündigungen",
                    announce = true,
                    readOnly = true,
                    sendRole = "moderator",
                    sendLevel = 50,
                    ownLevel = 0,
                ),
            ),
        )
        add(
            payload(
                "net-chat-readonly-admins",
                Payload.NetChat(
                    chatId = "!familie:bridge.meshup.invalid",
                    network = "whatsapp",
                    kind = "group",
                    name = "Familie",
                    announce = true,
                    readOnly = true,
                    sendRole = "admin",
                ),
            ),
        )
        add(payload("net-chat-readonly-false", Payload.NetChat(chatId = "!dm:bridge.meshup.invalid", network = "matrix", kind = "dm", readOnly = false)))
        // Bridge-Link 1.27: Einladung in einen Space (spaceinvite.v1) – eine Anfrage, keine Community.
        add(
            payload(
                "net-chat-invite",
                Payload.NetChat(
                    chatId = "invite:@dominic:example.org|!rust:example.org",
                    network = "matrix",
                    kind = "space",
                    login = "@dominic:example.org",
                    remoteId = "!rust:example.org",
                    name = "Rust-Treff",
                    invite = eu.threedns.meshup.mesh.protocol.NetInvite(by = "@matrix_bob=3aexample.org:bridge.meshup.invalid", byName = "Bob", at = 1762650000000),
                ),
            ),
        )
        // Bridge-Link 1.28: Kommentare in der Ankündigungsgruppe (threadreplies.v1) – readOnly, aber Antworten im Thread erlaubt.
        add(
            payload(
                "net-chat-thread-replies",
                Payload.NetChat(
                    chatId = "!cag:bridge.meshup.invalid",
                    network = "whatsapp",
                    kind = "group",
                    name = "Sportverein",
                    announce = true,
                    defaultSub = true,
                    readOnly = true,
                    sendRole = "admin",
                    threadReplies = true,
                ),
            ),
        )
        // Bridge-Link 1.28: Einladung in eine WhatsApp-Gruppe als Karte (groupinvite.v1) – text bleibt der Hinweis der Bridge.
        add(
            payload(
                "msg-group-invite",
                Payload.Message(
                    id = "\$ZWlubGFkdW5nLWdydXBwZQ:bridge.meshup.invalid",
                    sentAt = t0,
                    text = "This invitation to join \"Wandergruppe\" expires at 2026-11-16 10:00:00 +0000 UTC.",
                    groupInvite = eu.threedns.meshup.mesh.protocol.GroupInviteInfo(
                        jid = "120363401234567890@g.us",
                        code = "AbCdEfGh1234",
                        expiresAt = 1795255200000,
                        name = "Wandergruppe",
                        inviter = "227100908883975@lid",
                        caption = "Wir wandern am Samstag!",
                        thumbnail = byteArrayOf(-1, -40, -1, -32, 0, 16),
                    ),
                ),
            ),
        )
        add(payload("net-chat-gone", Payload.NetChatGone("!9BGcOc0OXeaev9XHH6v4rg:bridge.meshup.invalid", "deleted")))
        add(payload("net-ghost", Payload.NetGhost("@whatsapp_lid-227100908883975:bridge.meshup.invalid", "whatsapp", "Dominic", identifiers = listOf("tel:+491701234567"))))
        val event = Payload.NetEvent(
            chatId = "!9BGcOc0OXeaev9XHH6v4rg:bridge.meshup.invalid",
            eventId = text.id,
            sender = "@whatsapp_lid-227100908883975:bridge.meshup.invalid",
            at = t0,
            network = "whatsapp",
            login = "4935017672414",
            inner = Codec.encodePayload(text),
        )
        add(payload("net-ev", event))
        add(payload("net-ev-echo", event.copy(eventId = "\$echo:bridge.meshup.invalid", sender = "@a_00000000:bridge.meshup.invalid", fromMe = true, txn = "m-2")))
        add(payload("net-ev-notice", Payload.NetEvent("!c:bridge.meshup.invalid", "\$call:bridge.meshup.invalid", "@whatsapp_x:bridge.meshup.invalid", t0, notice = NetNotice("call", "Eingehender Anruf"), silent = true)))
        add(payload("net-rr", Payload.NetReceipt("!c:bridge.meshup.invalid", "@whatsapp_x:bridge.meshup.invalid", "\$echo:bridge.meshup.invalid", t0 + 7)))
        add(payload("net-ack", Payload.NetAck("!c:bridge.meshup.invalid", ok = true, txn = "m-2", eventId = "\$echo:bridge.meshup.invalid", deliveredTo = listOf("@whatsapp_x:bridge.meshup.invalid"))))
        add(payload("net-ack-error", Payload.NetAck("!c:bridge.meshup.invalid", ok = false, txn = "m-3", error = NetError("too_old", "Bearbeiten nur 15 min", false))))
        // Zustellung ohne txn, vom Gateway mit der Zeit gestempelt (Nachrichteninfo).
        add(payload("net-ack-delivered", Payload.NetAck("!c:bridge.meshup.invalid", ok = true, eventId = "\$echo:bridge.meshup.invalid", deliveredTo = listOf("@whatsapp_x:bridge.meshup.invalid"), at = t0 + 4_000)))
        add(payload("net-bf", Payload.NetBackfill("!c:bridge.meshup.invalid", listOf(event, event.copy(eventId = "\$e2:bridge.meshup.invalid", silent = true)), more = true)))
        add(payload("net-send", Payload.NetSend("!c:bridge.meshup.invalid", "m-2", Codec.encodePayload(Payload.Message("m-2", t0, text = "Antwort", replyTo = text.id)))))
        add(payload("net-read", Payload.NetRead("!c:bridge.meshup.invalid", text.id, t0 + 8)))
        add(payload("net-cmd", Payload.NetCommand("c1", "resolve_identifier", """{"identifier":"+491701234567"}""")))
        add(payload("net-result", Payload.NetResult("c1", true, data = """{"chatId":"!c:bridge.meshup.invalid"}""")))
        add(payload("net-result-error", Payload.NetResult("net-pair", false, NetError("not_allowed", "Kopplung abgelaufen"))))
        add(payload("net-pair", Payload.NetPair(ByteArray(16) { (it * 17).toByte() }, "Pixel")))
        add(payload("net-unpair", Payload.NetUnpair(t0)))
        // P5: Medien, Verlauf, Kontakt-Info
        add(payload("net-state-phone", Payload.NetState("4935017672414", "whatsapp", "CONNECTED", remoteName = "+4935017672414", at = t0, phoneLastSeen = t0 - 3_600_000)))
        add(
            payload(
                "net-ghost-info",
                Payload.NetGhost(
                    "@whatsapp_lid-227100908883975:bridge.meshup.invalid",
                    "whatsapp",
                    "Dominic",
                    avatar = "mxc://bridge.meshup.invalid/dAvatar",
                    identifiers = listOf("tel:+491701234567"),
                    about = "Hallo, ich nutze MeshUp",
                    aboutAt = t0 - 86_400_000,
                    business = "3DNS",
                    lastSeen = t0 - 60_000,
                    infoAt = t0,
                ),
            ),
        )
        add(payload("net-sync", Payload.NetSync(active = true, chats = 40, chatsDone = 12, messages = 480, at = t0)))
        // Datei-Angebot des Gateways auf Abruf: ohne Prüfsummen, mit Vorschaubild.
        val remoteOffer = FileOffer(
            fileId = ByteArray(16) { (it * 7).toByte() },
            name = "video.mp4",
            mime = "video/mp4",
            size = 3_158_073,
            chunkSize = 262_144,
            key = ByteArray(32) { (it * 11).toByte() },
            hashes = ByteArray(0),
            thumbnail = byteArrayOf(-1, -40, -1, -39),
            width = 1280,
            height = 720,
            durationMs = 61_000,
        )
        add(payload("net-ev-video-offer", event.copy(eventId = "\$vid:bridge.meshup.invalid", inner = Codec.encodePayload(Payload.Message("\$vid:bridge.meshup.invalid", t0, text = "Video", file = remoteOffer)))))
        val voice = Payload.Message("\$ptt:bridge.meshup.invalid", t0, audio = byteArrayOf(79, 103, 103, 83, 0, 2), audioDurationMs = 3006, waveform = ByteArray(64) { (it * 4).toByte() })
        add(payload("net-ev-voice", event.copy(eventId = voice.id, inner = Codec.encodePayload(voice))))
        add(payload("net-send-photo", Payload.NetSend("!c:bridge.meshup.invalid", "m-4", Codec.encodePayload(Payload.Message("m-4", t0, text = "Foto", image = byteArrayOf(-1, -40, -1, -32, 0, 16, -1, -39), imageWidth = 1600, imageHeight = 1200)))))
        add(payload("net-cmd-media-request", Payload.NetCommand("media_request:1", "media_request", """{"fileId":"000102030405060708090a0b0c0d0e0f"}""")))
        add(payload("net-result-file", Payload.NetResult("file:000102030405060708090a0b0c0d0e0f", false, NetError("media_expired", "Media is no longer available"))))
        // P6: Status in beide Richtungen (Status-Chat der Bridge).
        val statusChat = "!c3RhdHVzQGJyb2FkY2FzdA:bridge.meshup.invalid"
        val textStory = Payload.Story("\$st:bridge.meshup.invalid", t0, StoryKind.TEXT, "Schönen Sonntag!", background = 0xFF1F7A72.toInt(), font = 2, expiresInMs = 86_400_000)
        add(payload("net-ev-story-text", event.copy(chatId = statusChat, eventId = textStory.id, inner = Codec.encodePayload(textStory), silent = true)))
        val videoStory = Payload.Story("\$stv:bridge.meshup.invalid", t0, StoryKind.VIDEO, file = remoteOffer, width = 720, height = 1280, durationMs = 14_000, expiresInMs = 86_400_000)
        add(payload("net-ev-story-video", event.copy(chatId = statusChat, eventId = videoStory.id, inner = Codec.encodePayload(videoStory), silent = true)))
        val ownStory = Payload.Story("story-1", t0, StoryKind.TEXT, "Neu bei MeshUp", background = 0xFF0078D4.toInt(), font = 1, expiresInMs = 86_400_000)
        add(payload("net-send-story", Payload.NetSend(statusChat, "story-1", Codec.encodePayload(ownStory))))
        add(payload("net-rr-story-view", Payload.NetReceipt(statusChat, "@whatsapp_lid-227100908883975:bridge.meshup.invalid", "\$own:bridge.meshup.invalid", t0 + 9)))
        add(payload("net-read-story", Payload.NetRead(statusChat, textStory.id, t0 + 10)))
        // Bridge-Link 1.10 (statuspreview.v1): Text-Status mit Linkvorschau samt Bild (aus dem Netz wie aus MeshUp).
        val linkStory = Payload.Story(
            "\$stp:bridge.meshup.invalid", t0, StoryKind.TEXT, "Neu: 3dns.eu", background = 0xFF1F7A72.toInt(), expiresInMs = 86_400_000,
            link = LinkPreviewInfo("https://3dns.eu", "3DNS", "Dienste aus Pirna", byteArrayOf(-1, -40, -1, -32, 0, 16, -1, -39)),
        )
        add(payload("net-ev-story-preview", event.copy(chatId = statusChat, eventId = linkStory.id, inner = Codec.encodePayload(linkStory), silent = true)))
        // Bridge-Link 1.8 (album.v1): Albumteil aus MeshUp mit Zahl der Teile und Videos, Albumteil aus dem Netz.
        val albumPart = Payload.Message("m-5", t0, image = byteArrayOf(-1, -40, -1, -39), imageWidth = 1600, imageHeight = 1200, album = AlbumInfo("8f6e2c1a-4b3d-4e5f-9a8b-7c6d5e4f3a2b", 0, 3, 1))
        add(payload("net-send-album-photo", Payload.NetSend("!c:bridge.meshup.invalid", "m-5", Codec.encodePayload(albumPart))))
        add(payload("msg-net-album", Payload.Message("\$album1:bridge.meshup.invalid", t0, file = remoteOffer, album = AlbumInfo("5f0c2a9e7d4b41e3a8c6b0d2e9f17a35", 1, 2))))
        // Bridge-Link 1.16 (sticker.v1): Sticker aus MeshUp (WebP im Umschlag, mit Paket und Beschreibung) und aus dem Netz
        // (Lottie als Datei-Angebot, Text nur für ältere Versionen).
        val sticker = Payload.Message(
            "m-6", t0, image = byteArrayOf(82, 73, 70, 70, 4, 0, 0, 0, 87, 69, 66, 80), imageWidth = 512, imageHeight = 512,
            sticker = StickerInfo(id = "ab".repeat(32), emoji = "😀", packId = "p-1", packName = "Meine Sticker", publisher = "Erika", label = "Lachendes Gesicht"),
        )
        add(payload("msg-sticker", sticker))
        add(payload("net-send-sticker", Payload.NetSend("!c:bridge.meshup.invalid", "m-6", Codec.encodePayload(sticker))))
        add(
            payload(
                "msg-net-sticker-lottie",
                Payload.Message(
                    "\$lottie:bridge.meshup.invalid", t0, text = "Sticker", file = remoteOffer.copy(name = "sticker.json", mime = "application/x-lottie+json"),
                    sticker = StickerInfo(emoji = "🐘", animated = true, lottie = true),
                ),
            ),
        )
        // Bridge-Link 1.9 (call.v1): wie das Gateway die Anrufe aus den Bridge-Vektoren weitergibt – erstes Ereignis eines
        // Anrufs mit Hinweis für ältere Versionen, späteres ohne.
        add(
            payload(
                "net-ev-call-ended",
                Payload.NetEvent(
                    chatId = "!9BGcOc0OXeaev9XHH6v4rg:bridge.meshup.invalid",
                    eventId = "\$callend:bridge.meshup.invalid",
                    sender = "@whatsapp_lid-227100908883975:bridge.meshup.invalid",
                    at = 1_791_200_158_000,
                    network = "whatsapp",
                    login = "4935017672414",
                    notice = NetNotice("call", "Sprachanruf · am Handy angenommen · 2:31"),
                    silent = true,
                    call = NetCall("4F2A9C61E07B3D58A1C9E2F4B6D80A13", "ended", startedAt = 1_791_200_000_000, durationMs = 151_000, elsewhere = true),
                ),
            ),
        )
        add(
            payload(
                "net-ev-call-missed-video",
                Payload.NetEvent(
                    chatId = "!9BGcOc0OXeaev9XHH6v4rg:bridge.meshup.invalid",
                    eventId = "\$callmiss:bridge.meshup.invalid",
                    sender = "@whatsapp_lid-227100908883975:bridge.meshup.invalid",
                    at = 1_791_200_645_000,
                    network = "whatsapp",
                    login = "4935017672414",
                    call = NetCall("9D3E7B21C4A85F06", "missed", video = true, startedAt = 1_791_200_600_000),
                ),
            ),
        )
        // Bridge-Link 1.19 (emoji.v1): eigene Emoji der Netze (Steam-Emoticons …) – im Text mit Bild, je Name nur einmal (UTF-16-
        // Bereiche, „😀“ dazwischen), in einer Bearbeitung und als Reaktion mit Bild (emoji = Kurzname).
        val emojiPng = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10, 0, 0, 0, 13)
        add(
            payload(
                "msg-net-emojis",
                Payload.Message(
                    "\$emo:bridge.meshup.invalid",
                    t0 + 15,
                    text = "gg :steamhappy: 😀 :steamhappy:",
                    emojis = listOf(CustomEmoji(3, 12, ":steamhappy:", emojiPng, animated = true), CustomEmoji(19, 12, ":steamhappy:")),
                ),
            ),
        )
        add(payload("edit-net-emojis", Payload.Edit("\$emo:bridge.meshup.invalid", ":steamsad: schade", t0 + 62_000, emojis = listOf(CustomEmoji(0, 10, ":steamsad:", emojiPng)))))
        add(payload("react-net-emoji", Payload.Reaction("\$emo:bridge.meshup.invalid", ":steamhappy:", at = t0 + 4, emojiImage = emojiPng)))
        // Bridge-Link 1.22 (editmedia.v1): die HD-Fassung eines WhatsApp-Fotos als Bearbeitung – klein in der Nachricht, groß als
        // Angebot auf Abruf (ohne Prüfsummen, mit Vorschaubild); nachgereicht, also nicht „bearbeitet“.
        add(
            payload(
                "edit-net-hd-image",
                Payload.Edit("\$hd:bridge.meshup.invalid", "👌👌👌", t0 + 63_000, image = byteArrayOf(-1, -40, -1, -32, 0, 16, -1, -39), imageWidth = 1600, imageHeight = 1200, hideEdited = true),
            ),
        )
        val hdOffer = FileOffer(
            fileId = ByteArray(16) { (it * 5).toByte() },
            name = "image.jpg",
            mime = "image/jpeg",
            size = 1_843_276,
            chunkSize = 262_144,
            key = ByteArray(32) { (it * 13).toByte() },
            hashes = ByteArray(0),
            thumbnail = byteArrayOf(-1, -40, -1, -39),
            width = 4000,
            height = 3000,
        )
        add(payload("edit-net-hd-file", Payload.Edit("\$hd:bridge.meshup.invalid", "", t0 + 64_000, file = hdOffer, hideEdited = true)))
    }

    private fun hellos(): JsonArray = buildJsonArray {
        fun hello(name: String, h: Hello) = add(entry(name, Hello.serializer(), h, Codec.cbor.encodeToByteArray(Hello.serializer(), h)))
        hello("hello-app", Hello(name = "Anna", about = "Hier", devices = 2, features = VECTOR_FEATURES))
        hello("hello-secondary", Hello(name = "Anna", avatarHash = ByteArray(32) { it.toByte() }, devices = 2, features = VECTOR_FEATURES, account = account.publicKey))
        hello("hello-gateway", Hello(name = "WhatsApp-Bridge", about = "Gateway", relay = false, features = 7))
        hello("hello-old", Hello(name = "Alt"))
    }

    private fun frames(): JsonArray = buildJsonArray {
        val profile = LinkProfile("WhatsApp-Bridge", pushEndpoint = null)
        add(entry("link-profile", LinkProfile.serializer(), profile, Codec.cbor.encodeToByteArray(LinkProfile.serializer(), profile)))
        val profile2 = LinkProfile("Anna", "Hier", avatar = byteArrayOf(1, 2, -3), pushEndpoint = "https://push.example.org/upAbC?up=1")
        add(entry("link-profile-full", LinkProfile.serializer(), profile2, Codec.cbor.encodeToByteArray(LinkProfile.serializer(), profile2)))
        val signal = NetSignal("!c:bridge.meshup.invalid", typing = true, user = "@whatsapp_x:bridge.meshup.invalid", timeoutMs = 6000)
        add(entry("net-signal", NetSignal.serializer(), signal, Codec.cbor.encodeToByteArray(NetSignal.serializer(), signal)))
        val typing = TypingSignal(typing = true)
        add(entry("typing", TypingSignal.serializer(), typing, Codec.cbor.encodeToByteArray(TypingSignal.serializer(), typing)))
        val presence = PresenceSignal(true, 1234)
        add(entry("presence", PresenceSignal.serializer(), presence, Codec.cbor.encodeToByteArray(PresenceSignal.serializer(), presence)))
        // Bridge-Link 1.4 (presence.v1): dieselben Werte wie die Vektoren net-presence-* der Bridge – das Gateway setzt sie
        // Byte für Byte so um (meshup_node/gateway/test/vectors.test.js).
        val ghost = "@whatsapp_lid-227100908883975:bridge.meshup.invalid"
        fun netPresence(name: String, p: NetPresence) = add(entry(name, NetPresence.serializer(), p, Codec.cbor.encodeToByteArray(NetPresence.serializer(), p)))
        netPresence("net-presence-online", NetPresence(ghost, online = true, at = 1791090700000))
        netPresence("net-presence-last-seen", NetPresence(ghost, lastSeen = 1791090720000, at = 1791090725000))
        netPresence("net-presence-hidden", NetPresence(ghost, at = 1791090730000))
        fun netWatch(name: String, w: NetWatch) = add(entry(name, NetWatch.serializer(), w, Codec.cbor.encodeToByteArray(NetWatch.serializer(), w)))
        netWatch("net-watch-on", NetWatch("!9BGcOc0OXeaev9XHH6v4rg:bridge.meshup.invalid", watching = true))
        netWatch("net-watch-off", NetWatch("!9BGcOc0OXeaev9XHH6v4rg:bridge.meshup.invalid", watching = false))
    }

    // ---------------------------------------------------------------- Gerätelisten und XEdDSA

    private val listLabel = "MeshUp-devices/1".toByteArray()
    private val proofLabel = "MeshUp-device/1".toByteArray()

    private fun proof(device: KeyPair, of: KeyPair = account) = XEdDSA.sign(device.privateKey, proofLabel + of.publicKey, random64("proof/${device.publicKey.toHex()}"))

    private fun sign(signer: KeyPair, body: DeviceListBody, name: String): SignedDeviceList {
        val bytes = DeviceListCodec.encodeBody(body)
        return SignedDeviceList(bytes, XEdDSA.sign(signer.privateKey, listLabel + bytes, random64("list/$name")))
    }

    private fun body(version: Long, devices: List<DeviceEntry>, revoked: List<ByteArray> = emptyList(), of: KeyPair = account) =
        DeviceListBody(DeviceListCodec.FORMAT, of.publicKey, version, t0 - 3_600_000, devices, revoked)

    private val self = DeviceEntry(account.publicKey, DeviceKind.PHONE, DeviceEntry.PRIMARY, t0 - 86_400_000)

    private fun entryOf(device: KeyPair, kind: Int, proof: ByteArray? = proof(device)) = DeviceEntry(device.publicKey, kind, 0, t0 - 7_200_000, proof)

    /** Die Liste, mit der die Mehrgeräte-Payloads oben arbeiten: A, ein zweites Handy, ein Computer; ein Gerät widerrufen. */
    private fun signedList() = sign(account, body(2, listOf(self, entryOf(phone2, DeviceKind.PHONE), entryOf(desktop, DeviceKind.DESKTOP)), listOf(revokedDevice.publicKey)), "v2")

    private class ListCase(val name: String, val signed: SignedDeviceList, val valid: Boolean, val json: JsonObject)

    private fun deviceLists(): List<ListCase> {
        val cases = listOf(
            "single" to sign(account, body(1, listOf(self)), "v1"),
            "three-devices" to signedList(),
            "v3-revokes-d1" to sign(account, body(3, listOf(self, entryOf(desktop, DeviceKind.DESKTOP)), listOf(revokedDevice.publicKey, phone2.publicKey)), "v3"),
            "bad-signature" to signedList().let { SignedDeviceList(it.body, it.sig.copyOf().also { s -> s[5] = (s[5].toInt() xor 1).toByte() }) },
            "signed-by-other" to sign(stranger, body(2, listOf(self)), "other"),
            "missing-proof" to sign(account, body(2, listOf(self, entryOf(phone2, DeviceKind.PHONE, proof = null))), "noproof"),
            "proof-for-other-account" to sign(account, body(2, listOf(self, entryOf(phone2, DeviceKind.PHONE, proof(phone2, stranger)))), "foreignproof"),
            "two-primaries" to sign(account, body(2, listOf(self, entryOf(phone2, DeviceKind.PHONE).copy(flags = DeviceEntry.PRIMARY))), "twoprimary"),
            "revoked-and-listed" to sign(account, body(2, listOf(self, entryOf(phone2, DeviceKind.PHONE)), listOf(phone2.publicKey)), "revlisted"),
        )
        return cases.map { (name, signed) ->
            val check = DeviceListRules.check(account.publicKey.toHex(), signed)
            val valid = check is DeviceListRules.Check.Valid
            ListCase(
                name,
                signed,
                valid,
                buildJsonObject {
                    put("name", name)
                    put("account", account.publicKey.toHex())
                    put("encoded", DeviceListCodec.encode(signed).toHex())
                    put("body", signed.body.toHex())
                    put("sig", signed.sig.toHex())
                    put("valid", valid)
                    if (check is DeviceListRules.Check.Invalid) put("reason", check.reason)
                    if (check is DeviceListRules.Check.Valid) {
                        put("version", check.list.version)
                        put("devices", buildJsonArray { check.list.devices.forEach { add(JsonPrimitive(it.key)) } })
                        put("revoked", buildJsonArray { check.list.revoked.forEach { add(JsonPrimitive(it)) } })
                        put("primary", check.list.devices.single { it.primary }.key)
                    }
                },
            )
        }
    }

    private fun xeddsa(): JsonArray = buildJsonArray {
        val message = "MeshUp-devices/1 Beispiel".toByteArray()
        for ((name, k) in listOf("account" to account, "device" to phone2, "bridge" to bridge)) {
            val random = random64("xeddsa/$name")
            val sig = XEdDSA.sign(k.privateKey, message, random)
            assertTrue(XEdDSA.verify(k.publicKey, message, sig))
            add(buildJsonObject {
                put("name", name)
                put("private", k.privateKey.toHex())
                put("public", k.publicKey.toHex())
                put("random", random.toHex())
                put("message", message.toHex())
                put("signature", sig.toHex())
                put("valid", true)
            })
        }
        val good = XEdDSA.sign(account.privateKey, message, random64("xeddsa/account"))
        fun bad(name: String, public: ByteArray, msg: ByteArray, sig: ByteArray) = add(buildJsonObject {
            put("name", name)
            put("public", public.toHex())
            put("message", msg.toHex())
            put("signature", sig.toHex())
            put("valid", XEdDSA.verify(public, msg, sig))
        })
        bad("wrong-message", account.publicKey, "anders".toByteArray(), good)
        bad("wrong-key", phone2.publicKey, message, good)
        bad("flipped-s", account.publicKey, message, good.copyOf().also { it[40] = (it[40].toInt() xor 4).toByte() })
        bad("small-order-zero", ByteArray(32), message, good)
        bad("small-order-one", ByteArray(32).also { it[0] = 1 }, message, good)
        // u = p = 2^255 − 19: nicht kanonisch.
        bad("non-canonical-u", ByteArray(32) { (if (it == 31) 0x7f else if (it == 0) 0xed else 0xff).toByte() }, message, good)
    }

    // ---------------------------------------------------------------- SecureLink

    /** Wie SecureLink.handshake und SecureLink.send, mit festen Ephemerals: Bytes auf der Leitung, beide Richtungen. */
    private fun secureLink(): JsonObject {
        val prologue = "MeshUp-link/1".toByteArray()
        val magic = byteArrayOf('M'.code.toByte(), 'S'.code.toByte(), 'H'.code.toByte(), 'U'.code.toByte(), 1)
        val eI = key("link-ephemeral-initiator")
        val eR = key("link-ephemeral-responder")
        val helloI = Hello(name = "Anna", devices = 1, features = VECTOR_FEATURES)
        val helloR = Hello(name = "WhatsApp-Bridge", relay = false, features = 7)
        val init = HandshakeState(HandshakePattern.XX, true, prologue, account, eI)
        val resp = HandshakeState(HandshakePattern.XX, false, prologue, bridge, eR)
        val m1 = init.writeMessage(ByteArray(0))
        resp.readMessage(m1)
        val m2 = resp.writeMessage(Codec.cbor.encodeToByteArray(Hello.serializer(), helloR))
        init.readMessage(m2)
        val m3 = init.writeMessage(Codec.cbor.encodeToByteArray(Hello.serializer(), helloI))
        resp.readMessage(m3)
        val (iSend, _) = init.split()
        val (rSend, _) = resp.split()
        fun noise(m: ByteArray) = ByteBuffer.allocate(2 + m.size).putShort(m.size.toShort()).put(m).array()
        fun frame(cipher: eu.threedns.meshup.crypto.CipherState, type: Int, body: ByteArray): ByteArray {
            val out = ByteArrayOutputStream()
            val f = byteArrayOf(type.toByte()) + body
            var offset = 0
            while (true) {
                val n = minOf(CHUNK, f.size - offset)
                val last = offset + n >= f.size
                val plain = byteArrayOf(if (last) 1 else 0) + f.copyOfRange(offset, offset + n)
                out.write(noise(cipher.encryptWithAd(ByteArray(0), plain)))
                offset += n
                if (last) break
            }
            return out.toByteArray()
        }
        val ping = frame(iSend, FrameType.PING, ByteArray(0))
        val envelope = EnvelopeCrypto.seal(account, bridge.publicKey, Codec.encodePayload(text), t0, MeshEngine.ENVELOPE_TTL_MS, key("link-envelope")).envelope.encode()
        val env = frame(iSend, FrameType.ENVELOPE, envelope)
        val big = ByteArray(CHUNK + 1000) { (it % 251).toByte() }
        val bigFrame = frame(rSend, FrameType.FILE_CHUNK, big)
        val done = frame(rSend, FrameType.DONE, ByteArray(48) { it.toByte() })
        return buildJsonObject {
            put("initiatorStatic", account.privateKey.toHex())
            put("responderStatic", bridge.privateKey.toHex())
            put("initiatorEphemeral", eI.privateKey.toHex())
            put("responderEphemeral", eR.privateKey.toHex())
            put("helloInitiator", Codec.cbor.encodeToByteArray(Hello.serializer(), helloI).toHex())
            put("helloResponder", Codec.cbor.encodeToByteArray(Hello.serializer(), helloR).toHex())
            put("initiatorWire", (magic + noise(m1) + noise(m3)).toHex())
            put("responderWire", noise(m2).toHex())
            put("handshakeHash", init.handshakeHash.toHex())
            put("framesInitiator", buildJsonArray {
                add(buildJsonObject { put("type", FrameType.PING); put("body", ""); put("wire", ping.toHex()) })
                add(buildJsonObject { put("type", FrameType.ENVELOPE); put("body", envelope.toHex()); put("wire", env.toHex()) })
            })
            put("framesResponder", buildJsonArray {
                add(buildJsonObject {
                    put("type", FrameType.FILE_CHUNK)
                    put("bodyPattern", "i % 251, ${big.size} Byte")
                    put("wireSha256", Crypto.sha256(bigFrame).toHex())
                    put("wireSize", bigFrame.size)
                })
                add(buildJsonObject { put("type", FrameType.DONE); put("body", ByteArray(48) { it.toByte() }.toHex()); put("wire", done.toHex()) })
            })
        }
    }

    private fun vectors(): JsonObject = buildJsonObject {
        put("comment", "Erzeugt von app/src/test/java/eu/threedns/meshup/mesh/GatewayVectorsTest.kt – nicht von Hand ändern.")
        put("keys", keysJson())
        put("noiseX", noiseX())
        put("envelopes", envelopes())
        put("payloads", payloads())
        put("hellos", hellos())
        put("frames", frames())
        put("deviceLists", JsonArray(deviceLists().map { it.json }))
        put("xeddsa", xeddsa())
        put("secureLink", secureLink())
    }

    private companion object {
        const val CHUNK = 60_000

        /**
         * Merkmale im Hello bzw. in den Hüllen der Vektoren: Hello.FEATURES zum Stand der Datei (vor FEATURE_NET_CALLS = 64).
         * Hier nur Beispielinhalt – ein neues Merkmal der App soll die gemeinsame Datei des Gateways nicht ändern.
         */
        const val VECTOR_FEATURES = 63
    }
}
