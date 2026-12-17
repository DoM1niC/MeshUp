package eu.threedns.meshup.ios

import eu.threedns.meshup.backup.AccountBackup
import eu.threedns.meshup.backup.BackupFormat
import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.devices.PairContent
import eu.threedns.meshup.devices.PairMessage
import eu.threedns.meshup.devices.PairProtocol
import eu.threedns.meshup.devices.PairingArchive
import eu.threedns.meshup.devices.UnavailableMedia
import eu.threedns.meshup.ios.IosVectors.entry
import eu.threedns.meshup.ios.IosVectors.fill
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream
import javax.imageio.ImageIO

/**
 * Vectors/kotlin-fetch.json: Nachladen von Fotos und Sprachnachrichten in voller Größe (Mehrgeräte Phase 5a/5b) für den
 * iOS-Core (FetchVectorTests.swift) – die Nachrichten von MediaFetch und MediaServe (FETCH mit höchstens FETCH_MAX IDs, OFFER
 * mit Inhalt FULL, ACCEPT, DONE, CANCEL), welche Pfade als Foto bzw. Sprachnachricht in voller Größe gelten
 * (PairingArchive.fullMediaEntry), das Verzeichnis media.json und eine Nachlade-Datei wie PairingArchive.writeMedia, an einen
 * Geräteschlüssel verschlüsselt, dazu die Grenzen von UnavailableMedia. Umgekehrt öffnet [iosFetchFileOpensOnAndroid] die
 * Nachlade-Datei des iOS-Cores (Vectors/ios-fetch.json) mit PairingArchive.readMedia.
 */
class IosFetchVectorsTest {
    private val dir = File("../ios/MeshUpCore/Tests/MeshUpCoreTests/Vectors")
    private val at = 1791727402000L
    private val device = KeyPair.fromPrivate(fill(32, 0x21))

    /** Foto (ein echtes JPEG: iOS übernimmt nur, was sich als Bild lesen lässt) und Sprachnachricht der Nachlade-Datei. */
    private val photo: ByteArray = run {
        val image = BufferedImage(40, 30, BufferedImage.TYPE_INT_RGB)
        for (x in 0 until 40) for (y in 0 until 30) image.setRGB(x, y, ((x * 6) shl 16) or ((y * 8) shl 8) or 0x40)
        ByteArrayOutputStream().also { ImageIO.write(image, "jpg", it) }.toByteArray()
    }
    private val voice = ByteArray(3000) { (it * 5 + 1).toByte() }

    private val mediaEntries = listOf(
        PairingArchive.MediaEntry("m1", MessageKind.IMAGE, "files/media/m1-ab12cd.jpg"),
        PairingArchive.MediaEntry("m2", MessageKind.VOICE, "files/voice/m2-ef34ab.ogg"),
    )

    @Test
    fun fetchVectorsMatchTheCommittedFile() = IosVectors.check("kotlin-fetch.json", vectors())

    private fun vectors(): JsonObject = buildJsonObject {
        put("fetchMax", PairProtocol.FETCH_MAX)
        put("retryMs", UnavailableMedia.RETRY_MS)
        put("maxEntries", UnavailableMedia.MAX_ENTRIES)
        put("previewSuffix", PairingArchive.PREVIEW_SUFFIX)
        put("full", PairContent.FULL.wire)
        putJsonArray("messages") { messages().forEach { (name, m) -> add(entry(name, PairProtocol.encode(m))) } }
        putJsonArray("entries") {
            for ((id, kind, relative) in entryCases()) {
                addJsonObject {
                    put("id", id)
                    put("kind", kind)
                    put("relative", relative)
                    PairingArchive.fullMediaEntry(id, kind, relative)?.let { put("entry", it.entry) }
                }
            }
        }
        put("index", AccountBackup.json.encodeToString(ListSerializer(PairingArchive.MediaEntry.serializer()), mediaEntries))
        putJsonObject("file") {
            put("devicePrivate", device.privateKey.toHex())
            put("photo", photo.toHex())
            put("voice", voice.toHex())
            put("file", mediaFile())
        }
    }

    private fun messages(): List<Pair<String, PairMessage>> = listOf(
        "fetch-max" to PairMessage(PairProtocol.Type.FETCH, ids = (1..PairProtocol.FETCH_MAX).map { "m$it" }),
        "offer-fetch" to PairMessage(
            PairProtocol.Type.OFFER, size = 1_234_567L, sid = fill(16, 4), at = at, block = PairProtocol.blockSize(1_234_567L),
            hashes = fill(64, 5), media = PairContent.FULL.wire,
        ),
        "accept-fetch" to PairMessage(PairProtocol.Type.ACCEPT, size = 0),
        "done" to PairMessage(PairProtocol.Type.DONE),
        "cancel-relay-only" to PairMessage.cancel(PairProtocol.Reason.RELAY_ONLY),
        "cancel-failed" to PairMessage.cancel(PairProtocol.Reason.FAILED),
        "cancel-cancelled" to PairMessage.cancel(PairProtocol.Reason.CANCELLED),
    )

    /** Wie PairingArchiveTest.onlyFullSizePhotosAndVoiceAreLoadedLater: Fotos und Sprachnachrichten ja, Vorschauen und anderes nicht. */
    private fun entryCases(): List<Triple<String, Int, String>> = listOf(
        Triple("m1", MessageKind.IMAGE, "media/m1-ab.jpg"),
        Triple("m2", MessageKind.VOICE, "voice/m2-ab.ogg"),
        Triple("x", MessageKind.IMAGE, "media/m1-ab_preview.jpg"),
        Triple("x", MessageKind.FILE, "media/m3-ab_thumb.jpg"),
        Triple("x", MessageKind.IMAGE, "media/m3-ab_thumb.jpg"),
        Triple("x", MessageKind.IMAGE, "media/m4-ab_link.jpg"),
        Triple("x", MessageKind.FILE, "files/abc.bin"),
        Triple("x", MessageKind.IMAGE, "voice/x.ogg"),
        Triple("x", MessageKind.VOICE, "media/x.jpg"),
        Triple("x", MessageKind.IMAGE, "media/sub/x.jpg"),
        Triple("x", MessageKind.TEXT, "media/x.jpg"),
    )

    private fun entries(plain: ByteArray): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        ZipInputStream(ByteArrayInputStream(plain)).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                out[e.name] = zip.readBytes().toHex()
            }
        }
        return out
    }

    /**
     * Nachlade-Datei wie PairingArchive.writeMedia (Foto und Sprachnachricht). Der Kurzschlüssel im Kopf ist zufällig: die
     * eingecheckte Datei behalten, solange sie dasselbe enthält.
     */
    private fun mediaFile(): String {
        val existing = File(dir, "kotlin-fetch.json").takeIf { it.exists() }?.let { Json.parseToJsonElement(it.readText()).jsonObject }
        val old = existing?.get("file")?.jsonObject?.get("file")?.jsonPrimitive?.content
        val wanted = mapOf(
            "media.json" to AccountBackup.json.encodeToString(ListSerializer(PairingArchive.MediaEntry.serializer()), mediaEntries).toByteArray().toHex(),
            mediaEntries[0].entry to photo.toHex(),
            mediaEntries[1].entry to voice.toHex(),
        )
        val same = old != null && runCatching {
            entries(BackupFormat.open(ByteArrayInputStream(old.hexToBytes())).decryptWith(device.privateKey).readBytes()) == wanted
        }.getOrDefault(false)
        if (same) return old!!
        val work = kotlin.io.path.createTempDirectory("fetch-vectors").toFile()
        try {
            val photoFile = File(work, "photo.jpg").apply { writeBytes(photo) }
            val voiceFile = File(work, "voice.ogg").apply { writeBytes(voice) }
            val out = ByteArrayOutputStream()
            runBlocking { PairingArchive.writeMedia(out, device.publicKey, listOf(mediaEntries[0] to photoFile, mediaEntries[1] to voiceFile)) }
            return out.toByteArray().toHex()
        } finally {
            work.deleteRecursively()
        }
    }

    /** Nachlade-Datei vom iOS-Core (FetchVectorTests.testIosFetchFileForAndroid): Android öffnet sie wie eine vom Hauptgerät. */
    @Test
    fun iosFetchFileOpensOnAndroid() {
        val file = File(dir, "ios-fetch.json")
        if (!file.exists()) return
        val o = Json.parseToJsonElement(file.readText()).jsonObject
        val key = KeyPair.fromPrivate(o.getValue("devicePrivate").jsonPrimitive.content.hexToBytes())
        val work = kotlin.io.path.createTempDirectory("ios-fetch").toFile()
        try {
            val read = PairingArchive.readMedia(ByteArrayInputStream(o.getValue("file").jsonPrimitive.content.hexToBytes()), key.privateKey, work)
            val expected = o.getValue("expected").jsonObject
            assertEquals(expected.keys, read.map { it.first.id }.toSet())
            for ((entry, f) in read) {
                val want = expected.getValue(entry.id).jsonObject
                assertEquals(want.getValue("kind").jsonPrimitive.content.toInt(), entry.kind)
                assertArrayEquals(want.getValue("bytes").jsonPrimitive.content.hexToBytes(), f.readBytes())
                // Was iOS liefert, hielte auch die App für ein Foto bzw. eine Sprachnachricht in voller Größe.
                assertNotNull(entry.entry, PairingArchive.fullMediaEntry(entry.id, entry.kind, entry.entry.removePrefix("files/")))
            }
        } finally {
            work.deleteRecursively()
        }
    }
}
