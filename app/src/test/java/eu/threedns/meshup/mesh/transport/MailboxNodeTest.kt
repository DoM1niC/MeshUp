package eu.threedns.meshup.mesh.transport

import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.mesh.LinkHost
import eu.threedns.meshup.mesh.MailboxKeys
import eu.threedns.meshup.mesh.TransportKind
import eu.threedns.meshup.mesh.link.DuplexStream
import eu.threedns.meshup.mesh.protocol.Envelope
import eu.threedns.meshup.mesh.protocol.EnvelopeCrypto
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.ServerSocket
import java.nio.file.Files
import java.util.Base64
import java.util.concurrent.TimeUnit

/**
 * Postfach Ende zu Ende gegen einen echten Mesh-Node (Repo meshup_node, mit --mailbox on): Die App-Seite von
 * RelayTransport richtet ein Postfach ein, legt einen in Kotlin versiegelten Umschlag (fast 768 KiB) mit einem in Kotlin
 * abgeleiteten Token ab, bekommt „neu“ gemeldet, holt ab, öffnet und bestätigt. Den Node nimmt der Test aus
 * MESHUP_NODE_BIN, aus dem gebauten Repo meshup_node daneben oder von tools/mesh-node.sh (Nightly) – sonst übersprungen.
 */
class MailboxNodeTest {
    private val data: File = Files.createTempDirectory("meshup-mbox").toFile()
    private var process: Process? = null
    private var port = 0
    private val transports = mutableListOf<RelayTransport>()

    @Before
    fun startNode() {
        val node = listOfNotNull(System.getenv("MESHUP_NODE_BIN"), "../../meshup-node/build/meshup-node", "../build/mesh-node/meshup-node")
            .map(::File).firstOrNull { it.canExecute() }
        assumeTrue("Kein Mesh-Node (tools/mesh-node.sh holt einen)", node != null)
        port = ServerSocket(0).use { it.localPort }
        val p = ProcessBuilder(
            node!!.path, "--port", "$port", "--host", "127.0.0.1", "--data", data.path, "--name", "test-node",
            "--directory", "off", "--mailbox", "on",
        ).redirectErrorStream(true).start()
        process = p
        val reader = p.inputStream.bufferedReader()
        val deadline = System.currentTimeMillis() + 15_000
        while (System.currentTimeMillis() < deadline) {
            val line = reader.readLine() ?: break
            if ("lauscht auf" in line) return
        }
        error("Mesh-Node startet nicht")
    }

    @After
    fun stop() {
        transports.forEach { it.stop() }
        process?.destroy()
        process?.waitFor(5, TimeUnit.SECONDS)
        data.deleteRecursively()
    }

    private class Host(override val myShortId: String) : LinkHost {
        override fun hasLink(shortId: String, kind: TransportKind) = false
        override fun hasLinkToKey(key: String) = false
        override fun onStream(stream: DuplexStream, kind: TransportKind, initiator: Boolean) = stream.close()
        override suspend fun connectStream(stream: DuplexStream, kind: TransportKind): String? {
            stream.close()
            return null
        }
    }

    private fun transport(keys: KeyPair): RelayTransport =
        RelayTransport(keys, Host(keys.publicKey.toHex().take(8)), { listOf("127.0.0.1:$port") }, flowOf(emptySet()), flowOf(emptySet()))
            .also {
                transports += it
                it.start()
            }

    private fun JsonObject.str(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.bool(key: String) = (this[key] as? JsonPrimitive)?.booleanOrNull
    private fun JsonObject.int(key: String) = (this[key] as? JsonPrimitive)?.intOrNull

    @Test
    fun depositFetchAndAckAgainstTheRealNode() = runBlocking {
        val a = KeyPair.generate()
        val b = KeyPair.generate()
        val owner = transport(a)
        val sender = transport(b)
        val node = "127.0.0.1:$port"
        val info = withTimeout(15_000) { owner.mailboxNodes.first { node in it } }.getValue(node)
        withTimeout(15_000) { sender.mailboxNodes.first { node in it } }
        assertEquals(768 * 1024, info.maxEnvelope)
        assertEquals(7, info.days)
        assertEquals(32, info.nodeKey.size)

        // Einrichten wie mesh.Mailbox: Kennung und Schlüssel aus dem Geheimnis des Geräts und dem Schlüssel des Nodes.
        val master = Crypto.randomBytes(32)
        val opened = owner.mailboxCall(node, buildJsonObject {
            put("t", "mbox-open")
            put("id", MailboxKeys.boxId(master, info.nodeKey).toHex())
            put("key", MailboxKeys.boxKey(master, info.nodeKey).toHex())
        }, "mbox-opened")!!
        assertEquals(true, opened.bool("ok"))
        assertEquals(0, opened.int("count"))

        // Ablegen wie ein Kontakt mit dem Hinweis aus dem Profil – ein großer Umschlag passt durch die Steuerverbindung.
        val hint = MailboxKeys.hint(master, node, info.nodeKey, b.publicKey)
        val content = Crypto.randomBytes(760 * 1024)
        val sealed = EnvelopeCrypto.seal(b, a.publicKey, content, System.currentTimeMillis(), 14 * 24 * 3600_000L).envelope
        val news = async { withTimeout(15_000) { owner.mailboxNews.first() } }
        fun put(token: ByteArray = hint.token) = buildJsonObject {
            put("t", "mbox-put")
            put("id", hint.id.toHex())
            put("label", hint.label.toHex())
            put("token", token.toHex())
            put("env", Base64.getEncoder().encodeToString(sealed.encode()))
            put("wake", true)
        }
        val stored = sender.mailboxCall(node, put(), "mbox-stored")!!
        assertEquals("stored", stored.str("status"))
        assertEquals(false, stored.bool("wake"))
        assertEquals(node, news.await())
        assertEquals("duplicate", sender.mailboxCall(node, put(), "mbox-stored")!!.str("status"))
        assertEquals("denied", sender.mailboxCall(node, put(ByteArray(16)), "mbox-stored")!!.str("status"))

        // Abholen, öffnen, bestätigen.
        val items = mutableListOf<JsonObject>()
        val done = owner.mailboxCall(node, buildJsonObject { put("t", "mbox-fetch") }, "mbox-fetched") { items += it }!!
        assertEquals(false, done.bool("more"))
        val item = items.single()
        assertEquals(sealed.id.toHex(), item.str("id"))
        val envelope = Envelope.decode(Base64.getDecoder().decode(item.str("env")))
        val openedEnvelope = EnvelopeCrypto.open(a, envelope)
        assertArrayEquals(b.publicKey, openedEnvelope.senderKey)
        assertArrayEquals(content, openedEnvelope.payload)
        val acked = owner.mailboxCall(node, buildJsonObject {
            put("t", "mbox-ack")
            put("ids", JsonArray(listOf(JsonPrimitive(item.str("id")))))
        }, "mbox-acked")!!
        assertEquals(1, acked.int("removed"))
        val empty = mutableListOf<JsonObject>()
        owner.mailboxCall(node, buildJsonObject { put("t", "mbox-fetch") }, "mbox-fetched") { empty += it }
        assertTrue(empty.isEmpty())
        // Der Node löscht die Datei nach dem Bestätigen im Hintergrund (ohne darauf zu warten): kurz Zeit lassen statt sofort prüfen.
        val box = File(data, "mailbox/${hint.id.toHex()}")
        val deadline = System.nanoTime() + 5_000_000_000L
        while (box.listFiles().orEmpty().isNotEmpty() && System.nanoTime() < deadline) Thread.sleep(20)
        assertTrue("auf der Platte nichts mehr", box.listFiles().orEmpty().isEmpty())
    }
}
