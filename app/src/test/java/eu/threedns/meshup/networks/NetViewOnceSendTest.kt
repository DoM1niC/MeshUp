package eu.threedns.meshup.networks

import eu.threedns.meshup.data.TextSource
import eu.threedns.meshup.data.ViewOnce
import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.data.db.MessageStatus
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.FileOffer
import eu.threedns.meshup.mesh.protocol.Mention
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.mesh.protocol.ViewOnceMedia
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * „Einmal ansehen“ in Netz-Chats senden (Bridge-Link 1.24, viewoncesend.v1): Freigabe je Bridge und Netz (caps.viewOnceSend,
 * viewOnceKinds), was die App an die Bridge schickt (wie an einen MeshUp-Kontakt, nur ohne Text) und dass das Echo der Bridge
 * die eigene Sendung trifft, statt eine zweite Nachricht anzulegen.
 */
class NetViewOnceSendTest {
    private val features = listOf("media.v1", NetViewOnce.SEND_FEATURE)
    /** Hinweis für ältere MeshUp-Versionen (ViewOnce.fallbackText) – hier ohne Ressourcen. */
    private val texts = object : TextSource {
        override fun get(id: Int, vararg args: Any): String = "📷 Hinweis für ältere Versionen"

        override fun plural(id: Int, count: Int, vararg args: Any): String = ""
    }

    private fun offer(mime: String, thumb: ByteArray? = null) =
        FileOffer(ByteArray(16) { 1 }, "f", mime, 1000, 65536, ByteArray(32) { 2 }, ByteArray(32) { 3 }, thumbnail = thumb)

    @Test
    fun chatCapsCanForbidIt() {
        val all = """{"viewOnceSend":true,"viewOnceKinds":["image","video","voice"]}"""
        // Die Bridge meldet je Chat viewOnceSend: false (Telegram-Gruppen, Kanäle, eigener Chat): dort nicht.
        assertTrue(NetViewOnce.sendKinds(features, all, "group", """{"edit":2,"viewOnceSend":false}""").isEmpty())
        // Ohne Angabe bzw. true im Chat: wie das Netz; kaputtes JSON und Text "false" verbieten nichts.
        assertEquals(ViewOnce.Kind.entries.toSet(), NetViewOnce.sendKinds(features, all, "dm", """{"edit":2}"""))
        assertEquals(ViewOnce.Kind.entries.toSet(), NetViewOnce.sendKinds(features, all, "dm", """{"viewOnceSend":true}"""))
        assertEquals(ViewOnce.Kind.entries.toSet(), NetViewOnce.sendKinds(features, all, "dm", "{kaputt"))
        assertEquals(ViewOnce.Kind.entries.toSet(), NetViewOnce.sendKinds(features, all, "dm", """{"viewOnceSend":"false"}"""))
        assertEquals(ViewOnce.Kind.entries.toSet(), NetViewOnce.sendKinds(features, all, "dm", null))
    }

    @Test
    fun releasedOnlyWithFeatureAndNetworkCaps() {
        val all = """{"viewOnceSend":true,"viewOnceKinds":["image","video","voice"]}"""
        assertEquals("viewoncesend.v1", NetViewOnce.SEND_FEATURE)
        assertEquals(ViewOnce.Kind.entries.toSet(), NetViewOnce.sendKinds(features, all))
        // Ohne Feature der Bridge (älteres Gateway bzw. ältere Bridge): nichts, auch wenn das Netz es könnte.
        assertTrue(NetViewOnce.sendKinds(listOf("media.v1", "viewonce.v1"), all).isEmpty())
        // Ohne bzw. mit falschem caps.viewOnceSend: nichts.
        assertTrue(NetViewOnce.sendKinds(features, null).isEmpty())
        assertTrue(NetViewOnce.sendKinds(features, "").isEmpty())
        assertTrue(NetViewOnce.sendKinds(features, """{"images":true}""").isEmpty())
        assertTrue(NetViewOnce.sendKinds(features, """{"viewOnceSend":false,"viewOnceKinds":["image"]}""").isEmpty())
        assertTrue(NetViewOnce.sendKinds(features, """{"viewOnceSend":"true"}""").isEmpty())
        assertTrue(NetViewOnce.sendKinds(features, "{kaputt").isEmpty())
        // Ohne viewOnceKinds: Fotos und Videos (WhatsApp direkt).
        assertEquals(setOf(ViewOnce.Kind.PHOTO, ViewOnce.Kind.VIDEO), NetViewOnce.sendKinds(features, """{"viewOnceSend":true,"reply":true}"""))
        // Mit Liste genau die bekannten (Unbekanntes zählt nicht), auch eine leere Liste.
        assertEquals(setOf(ViewOnce.Kind.PHOTO, ViewOnce.Kind.VOICE), NetViewOnce.sendKinds(features, """{"viewOnceSend":true,"viewOnceKinds":["image","voice","gif"]}"""))
        assertTrue(NetViewOnce.sendKinds(features, """{"viewOnceSend":true,"viewOnceKinds":[]}""").isEmpty())
    }

    @Test
    fun neverInStatusChannelsOrCommunities() {
        val caps = """{"viewOnceSend":true}"""
        assertTrue(NetViewOnce.sendKinds(features, caps, "dm").isNotEmpty())
        assertTrue(NetViewOnce.sendKinds(features, caps, "group").isNotEmpty())
        assertTrue(NetViewOnce.sendKinds(features, caps, null).isNotEmpty())
        for (kind in listOf("status", "channel", "space")) assertTrue(kind, NetViewOnce.sendKinds(features, caps, kind).isEmpty())
    }

    @Test
    fun kindNamesMatchTheContract() {
        assertEquals(ViewOnce.Kind.PHOTO, NetViewOnce.kindOfName("image"))
        assertEquals(ViewOnce.Kind.VIDEO, NetViewOnce.kindOfName("video"))
        assertEquals(ViewOnce.Kind.VOICE, NetViewOnce.kindOfName("voice"))
        assertNull(NetViewOnce.kindOfName("photo"))
        for (k in ViewOnce.Kind.entries) assertEquals(k, NetViewOnce.kindOfName(NetViewOnce.nameOf(k)))
    }

    @Test
    fun kindOfOutgoingMedia() {
        assertEquals(ViewOnce.Kind.PHOTO, NetViewOnce.sendKindOf(ViewOnceMedia(image = byteArrayOf(1), width = 4, height = 3)))
        assertEquals(ViewOnce.Kind.VOICE, NetViewOnce.sendKindOf(ViewOnceMedia(audio = byteArrayOf(1), audioDurationMs = 3000)))
        assertEquals(ViewOnce.Kind.VIDEO, NetViewOnce.sendKindOf(ViewOnceMedia(file = offer("video/mp4"))))
        // Lange Sprachnachricht als Datei (VoiceLimits.MIME), Foto als Datei.
        assertEquals(ViewOnce.Kind.VOICE, NetViewOnce.sendKindOf(ViewOnceMedia(file = offer("audio/ogg"), audioDurationMs = 600_000)))
        assertEquals(ViewOnce.Kind.PHOTO, NetViewOnce.sendKindOf(ViewOnceMedia(file = offer("image/jpeg"))))
        assertNull(NetViewOnce.sendKindOf(ViewOnceMedia()))
    }

    @Test
    fun photoGoesLikeToAMeshUpContactButWithoutText() {
        // So baut ChatRepository die Nachricht (payloadFor → ViewOnce.wrap), Networks.sendMessage setzt id = txn, groupId = null.
        val plain = Payload.Message(
            id = "txn-1",
            sentAt = 1000,
            text = null,
            image = byteArrayOf(9, 8, 7),
            imageWidth = 640,
            imageHeight = 480,
            replyTo = "\$evt-quoted",
            expiresInMs = 86_400_000,
            mentions = listOf(Mention("x:anna", 0, 5)),
        )
        val wrapped = ViewOnce.wrap(plain, ViewOnce.Kind.PHOTO, texts)
        assertEquals("📷 Hinweis für ältere Versionen", wrapped.text)
        val out = NetViewOnce.forNet(wrapped)
        // Kein Text (keine Bildunterschrift, kein Hinweis), keine Erwähnungen, das Medium nur in viewOnce.
        assertNull(out.text)
        assertTrue(out.mentions.isEmpty())
        assertNull(out.image)
        assertNull(out.file)
        assertNull(out.audio)
        assertNull(out.album)
        assertNull(out.link)
        assertArrayEquals(byteArrayOf(9, 8, 7), out.viewOnce!!.image)
        assertEquals(640, out.viewOnce!!.width)
        assertEquals(480, out.viewOnce!!.height)
        // Antwort und Timer bleiben, Kennung ist die Sendung.
        assertEquals("\$evt-quoted", out.replyTo)
        assertEquals(86_400_000L, out.expiresInMs)
        assertEquals("txn-1", out.id)
        // Übersteht die Kodierung (NetSend.inner).
        val back = Codec.decodePayload(Codec.encodePayload(out)) as Payload.Message
        assertNull(back.text)
        assertArrayEquals(byteArrayOf(9, 8, 7), back.viewOnce!!.image)
        // Gewöhnliche Nachrichten bleiben, wie sie sind.
        assertSame(plain, NetViewOnce.forNet(plain))
    }

    @Test
    fun videoAndLongVoiceGoAsOfferWithoutThumbnail() {
        val video = ViewOnce.wrap(Payload.Message("txn-2", 1, file = offer("video/mp4", thumb = byteArrayOf(5))), ViewOnce.Kind.VIDEO, texts)
        val out = NetViewOnce.forNet(video)
        assertNull(out.text)
        assertNull(out.file)
        assertNotNull(out.viewOnce!!.file)
        assertNull("kein Vorschaubild", out.viewOnce!!.file!!.thumbnail)
        assertEquals("video/mp4", out.viewOnce!!.file!!.mime)
        val voice = ViewOnce.wrap(Payload.Message("txn-3", 1, file = offer("audio/ogg"), audioDurationMs = 600_000), ViewOnce.Kind.VOICE, texts)
        val v = NetViewOnce.forNet(voice)
        assertEquals("audio/ogg", v.viewOnce!!.file!!.mime)
        assertEquals(600_000, v.viewOnce!!.audioDurationMs)
        assertEquals(ViewOnce.Kind.VOICE, NetViewOnce.sendKindOf(v.viewOnce!!))
    }

    @Test
    fun allowedOnlyForReleasedKinds() {
        val photo = Payload.Message("t", 1, viewOnce = ViewOnceMedia(image = byteArrayOf(1)))
        val voice = Payload.Message("t", 1, viewOnce = ViewOnceMedia(audio = byteArrayOf(1), audioDurationMs = 1000))
        val video = Payload.Message("t", 1, viewOnce = ViewOnceMedia(file = offer("video/mp4")))
        assertTrue(NetViewOnce.allowed(photo, NetViewOnce.DEFAULT_KINDS))
        assertTrue(NetViewOnce.allowed(video, NetViewOnce.DEFAULT_KINDS))
        assertFalse("Sprachnachricht nur, wenn viewOnceKinds sie nennt", NetViewOnce.allowed(voice, NetViewOnce.DEFAULT_KINDS))
        assertTrue(NetViewOnce.allowed(voice, ViewOnce.Kind.entries.toSet()))
        assertFalse(NetViewOnce.allowed(photo, emptySet()))
        assertFalse("ohne Medium nie", NetViewOnce.allowed(Payload.Message("t", 1, viewOnce = ViewOnceMedia()), ViewOnce.Kind.entries.toSet()))
        // Ohne viewOnce: immer (gewöhnliche Medien gehen wie bisher).
        assertTrue(NetViewOnce.allowed(Payload.Message("t", 1, image = byteArrayOf(1)), emptySet()))
    }

    @Test
    fun echoOfTheBridgeHitsTheOwnSending() {
        val mine = MessageEntity(
            id = "local-1",
            conversationId = "x:ac8bed5d:chat",
            senderKey = "me",
            outgoing = true,
            kind = MessageKind.IMAGE,
            timestamp = 1000,
            sentAt = 1000,
            status = MessageStatus.PENDING,
            viewOnce = true,
            netTxn = "local-1",
        )
        val echo = Payload.NetEvent("!chat", "\$evt-1", "owner", 1001, network = "whatsapp", fromMe = true, txn = "local-1")
        // Das Echo (fromMe mit der Kennung) trifft die eigene Sendung – sie bekommt die Ereignis-ID, es entsteht keine zweite.
        assertSame(mine, Networks.ownEcho(echo, mine))
        // Nach dem net.ack trägt sie schon die Ereignis-ID (rekey), die Kennung bleibt – das Echo trifft sie weiter.
        assertEquals("\$evt-1", Networks.ownEcho(echo, mine.copy(id = "\$evt-1"))?.id)
        // Kein Echo: fremde Nachricht, eigene ohne Kennung (am Handy im Netz bzw. von einem anderen Gerät), andere Kennung.
        assertNull(Networks.ownEcho(echo.copy(fromMe = false), mine))
        assertNull(Networks.ownEcho(echo.copy(txn = null), mine))
        assertNull(Networks.ownEcho(echo.copy(txn = "other"), mine))
        assertNull(Networks.ownEcho(echo, null))
        assertNull(Networks.ownEcho(echo, mine.copy(outgoing = false)))
    }
}
