package eu.threedns.meshup.ios

import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.StickerPacks
import eu.threedns.meshup.files.FileTransfers
import eu.threedns.meshup.ios.IosVectors.entry
import eu.threedns.meshup.mesh.protocol.AlbumInfo
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.FileOffer
import eu.threedns.meshup.mesh.protocol.LocationInfo
import eu.threedns.meshup.mesh.protocol.LocationRequestInfo
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.mesh.protocol.StickerData
import eu.threedns.meshup.mesh.protocol.StickerInfo
import eu.threedns.meshup.mesh.protocol.StickerPackFile
import eu.threedns.meshup.mesh.protocol.StickerPackShare
import eu.threedns.meshup.mesh.protocol.TypingSignal
import eu.threedns.meshup.mesh.protocol.ViewOnceMedia
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.junit.Test

/**
 * Vectors/kotlin-media.json: Medien für den iOS-Core – Sprachnachrichten (im Umschlag und als Datei), Datei-Angebote (Video,
 * Videonotiz, GIF, Dokument, Musik), Alben, „Einmal ansehen“ (Foto, Sprachnachricht, Video) samt „opened“, Standort,
 * Live-Standort mit „loc“, Bitte um den Live-Standort samt „loc-answer“, Karten, Sticker und Sticker-Pakete; dazu die
 * Verschlüsselung der Blöcke (FileTransfers) und das „nimmt auf“-Signal. Benannte Argumente, damit neue Felder mit
 * Vorgabewert den Generator nicht brechen.
 */
class IosMediaVectorsTest {

    @Test
    fun mediaVectorsMatchTheCommittedFile() = IosVectors.check("kotlin-media.json", vectors())

    /** Bytes 0, 37, 74 … (mod 256) – mit Werten über 127, also negativen Zahlen in der Liste. */
    private fun ramp(n: Int, step: Int = 37) = ByteArray(n) { (it * step).toByte() }

    private fun offer(
        name: String,
        mime: String,
        size: Long = 3_158_073,
        chunkSize: Int = 262_144,
        hashes: ByteArray = ramp(13 * 32, 11),
        thumbnail: ByteArray? = null,
        width: Int = 0,
        height: Int = 0,
        durationMs: Int = 0,
        videoNote: Boolean = false,
        gif: Boolean = false,
    ) = FileOffer(
        fileId = ramp(16, 7), name = name, mime = mime, size = size, chunkSize = chunkSize, key = ramp(32, 11), hashes = hashes,
        thumbnail = thumbnail, width = width, height = height, durationMs = durationMs, videoNote = videoNote, gif = gif,
    )

    private fun vectors(): JsonObject {
        val t0 = 1791090200000L
        val ogg = "OggS".toByteArray() + ramp(60, 29)
        val wave = ramp(64, 4)
        val jpeg = byteArrayOf(-1, -40, -1, -32, 0, 16, 74, 70, 73, 70)
        val album = "5f0c2a9e-7d4b-41e3-a8c6-b0d2e9f17a35"
        val pack = StickerPackFile(
            id = "pack-1", name = "Meine Sticker", publisher = "Anna", count = 2,
            stickers = listOf(
                StickerData(id = "ab".repeat(32), mime = "image/webp", data = "RIFF".toByteArray() + ramp(8, 3), emoji = "😀"),
                StickerData(id = "cd".repeat(32), mime = "application/x-lottie+json", data = ramp(12, 5), deflated = true, still = ramp(6, 9)),
            ),
        )
        val preview = StickerPackFile(id = "pack-2", name = "Groß", count = 40, stickers = pack.stickers.take(1), preview = true)
        val vcard = "BEGIN:VCARD\r\nVERSION:3.0\r\nFN:Erika Mustermann\r\nN:Mustermann;Erika;;;\r\nTEL;TYPE=CELL:+49 170 1234567\r\nEND:VCARD\r\n"
        val ics = "BEGIN:VCALENDAR\r\nVERSION:2.0\r\nPRODID:-//3DNS//MeshUp//EN\r\nMETHOD:PUBLISH\r\nBEGIN:VEVENT\r\nUID:e1@meshup\r\n" +
            "DTSTAMP:20261010T120000Z\r\nDTSTART:20261010T160000Z\r\nDTEND:20261010T180000Z\r\nSUMMARY:Grillen\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n"
        val payloads = listOf(
            // Sprachnachricht im Umschlag (Ogg Opus, Dauer, 64 Balken) und als Funkspruch.
            "msg-voice" to Payload.Message(id = "v1", sentAt = t0, audio = ogg, audioDurationMs = 3006, waveform = wave),
            "msg-voice-reply" to Payload.Message(id = "v2", sentAt = t0 + 1, replyTo = "m-1", audio = ogg, audioDurationMs = 700, waveform = wave, expiresInMs = 86_400_000),
            "msg-voice-radio" to Payload.Message(id = "v3", sentAt = t0 + 2, audio = ogg, audioDurationMs = 1500, waveform = wave, radio = true),
            // Lange Sprachnachricht als Datei: Dauer und Wellenform oben, ohne Tondaten.
            "msg-voice-file" to Payload.Message(
                id = "v4", sentAt = t0 + 3, audioDurationMs = 245_000, waveform = wave,
                file = offer(name = "Sprachnachricht_20261010_1600.ogg", mime = "audio/ogg", size = 512_000, hashes = ramp(2 * 32, 11), durationMs = 245_000),
            ),
            // Datei-Angebote.
            "msg-file-doc" to Payload.Message(id = "f1", sentAt = t0 + 4, file = offer(name = "Rechnung März.pdf", mime = "application/pdf")),
            "msg-file-empty-hashes" to Payload.Message(id = "f2", sentAt = t0 + 5, file = offer(name = "a.bin", mime = "application/octet-stream", size = 1, hashes = ByteArray(0))),
            "msg-file-big" to Payload.Message(
                id = "f3", sentAt = t0 + 6,
                file = offer(name = "film.mkv", mime = "video/x-matroska", size = 2L * 1024 * 1024 * 1024, chunkSize = 524_288, hashes = ramp(32, 3)),
            ),
            "msg-video" to Payload.Message(
                id = "f4", sentAt = t0 + 7, text = "Urlaub",
                file = offer(name = "video.mp4", mime = "video/mp4", thumbnail = jpeg, width = 1280, height = 720, durationMs = 61_000),
            ),
            "msg-video-note" to Payload.Message(
                id = "f5", sentAt = t0 + 8,
                file = offer(name = "videonotiz.mp4", mime = "video/mp4", thumbnail = jpeg, width = 480, height = 480, durationMs = 12_345, videoNote = true),
            ),
            "msg-gif" to Payload.Message(
                id = "f6", sentAt = t0 + 9,
                file = offer(name = "gif.mp4", mime = "video/mp4", thumbnail = jpeg, width = 320, height = 240, durationMs = 2_000, gif = true),
            ),
            "msg-music" to Payload.Message(id = "f7", sentAt = t0 + 10, file = offer(name = "Lied.mp3", mime = "audio/mpeg", thumbnail = jpeg, durationMs = 183_000)),
            // Album: erster Teil mit Zahl der Teile und Videos, späterer Teil nur mit ID und Position.
            "msg-album-first" to Payload.Message(
                id = "a1", sentAt = t0 + 11, text = "Erstes", image = jpeg, imageWidth = 640, imageHeight = 480, replyTo = "m-1",
                album = AlbumInfo(id = album, index = 0, count = 3, videos = 1),
            ),
            "msg-album-part" to Payload.Message(
                id = "a3", sentAt = t0 + 13, file = offer(name = "video.mp4", mime = "video/mp4", thumbnail = jpeg, width = 720, height = 1280, durationMs = 5_000),
                album = AlbumInfo(id = album, index = 2),
            ),
            "msg-album-index0" to Payload.Message(id = "a4", sentAt = t0 + 14, image = jpeg, album = AlbumInfo(id = album, index = 0)),
            // „Einmal ansehen“ (ViewOnce.wrap): Hinweis im Text, Medium im eigenen Feld.
            "msg-viewonce-photo" to Payload.Message(
                id = "o1", sentAt = t0 + 15, text = "📷 Foto zum einmaligen Ansehen – zum Öffnen MeshUp aktualisieren.",
                viewOnce = ViewOnceMedia(image = jpeg, width = 1200, height = 1600),
            ),
            "msg-viewonce-voice" to Payload.Message(
                id = "o2", sentAt = t0 + 16, text = "🎤 Sprachnachricht zum einmaligen Anhören – zum Öffnen MeshUp aktualisieren.",
                viewOnce = ViewOnceMedia(audio = ogg, audioDurationMs = 4_200),
            ),
            "msg-viewonce-video" to Payload.Message(
                id = "o3", sentAt = t0 + 17, text = "🎬 Video zum einmaligen Ansehen – zum Öffnen MeshUp aktualisieren.",
                viewOnce = ViewOnceMedia(file = offer(name = "video.mp4", mime = "video/mp4", width = 1080, height = 1920, durationMs = 9_000)),
            ),
            "msg-viewonce-limits" to Payload.Message(id = "o4", sentAt = t0 + 18, viewOnce = ViewOnceMedia(image = jpeg, limitCount = 1, limitMs = 10_000)),
            "opened" to Payload.Opened(ids = listOf("o1", "o2"), at = t0 + 19),
            // Standort, Live-Standort samt Updates, Bitte um den Live-Standort.
            "msg-location" to Payload.Message(id = "l1", sentAt = t0 + 20, location = LocationInfo(lat = 51.0504, lon = 13.7373, accuracy = 12.5f)),
            "msg-location-plain" to Payload.Message(id = "l2", sentAt = t0 + 21, location = LocationInfo(lat = -33.8688, lon = 151.2093)),
            "msg-live" to Payload.Message(
                id = "l3", sentAt = t0 + 22,
                location = LocationInfo(lat = 52.52, lon = 13.405, accuracy = 4.5f, liveUntil = t0 + 22 + 900_000, requestId = "r1"),
            ),
            "loc" to Payload.LocationUpdate(messageId = "l3", lat = 52.5201, lon = 13.4051, accuracy = 8f, at = t0 + 60_000, liveUntil = t0 + 22 + 900_000),
            "loc-noaccuracy" to Payload.LocationUpdate(messageId = "l3", lat = 52.5202, lon = 13.4052, at = t0 + 120_000, liveUntil = t0 + 22 + 900_000),
            "loc-end" to Payload.LocationUpdate(messageId = "l3", lat = 52.5202, lon = 13.4052, accuracy = 3f, at = t0 + 180_000, liveUntil = t0 + 180_000),
            "msg-location-request" to Payload.Message(
                id = "r1", sentAt = t0 + 23, text = "📍 Bitte teile deinen Live-Standort mit mir (Anhang → Standort → Live-Standort teilen).",
                locationRequest = LocationRequestInfo(until = t0 + 23 + 86_400_000),
            ),
            "loc-answer" to Payload.LocationRequestAnswer(requestId = "r1", answer = Payload.LocationRequestAnswer.DECLINED, at = t0 + 24),
            // Karten: vCard bzw. iCalendar im eigenen Feld, im Text die lesbare Fassung.
            "msg-vcard" to Payload.Message(id = "c1", sentAt = t0 + 25, text = "👤 Erika Mustermann\n📞 +49 170 1234567", vcard = vcard),
            "msg-ics" to Payload.Message(id = "c2", sentAt = t0 + 26, text = "📅 Grillen", ics = ics),
            // Sticker: im Umschlag wie ein Foto, als Datei (animiert, Lottie) mit Standbild.
            "msg-sticker-inline" to Payload.Message(
                id = "s1", sentAt = t0 + 27, image = "RIFF".toByteArray() + ramp(8, 3), imageWidth = 512, imageHeight = 512,
                sticker = StickerInfo(id = "ab".repeat(32), emoji = "😀", animated = true, packId = "pack-1", packName = "Meine Sticker", publisher = "Anna", label = "Lacht"),
            ),
            "msg-sticker-file" to Payload.Message(
                id = "s2", sentAt = t0 + 28, file = offer(name = "sticker.webp", mime = "image/webp", size = 300_000, hashes = ramp(32, 3), thumbnail = jpeg),
                sticker = StickerInfo(emoji = "🎉", animated = true),
            ),
            // Sticker-Paket: ganz im Umschlag bzw. Vorschau mit dem Paket als Datei.
            "msg-sticker-pack" to Payload.Message(
                id = "p1", sentAt = t0 + 29, text = "Sticker-Paket „Meine Sticker“ mit 2 Stickern – zum Hinzufügen MeshUp aktualisieren",
                stickerPack = StickerPackShare(data = StickerPacks.encode(pack)),
            ),
            "msg-sticker-pack-file" to Payload.Message(
                id = "p2", sentAt = t0 + 30, text = "Sticker-Paket „Groß“ mit 40 Stickern – zum Hinzufügen MeshUp aktualisieren",
                stickerPack = StickerPackShare(
                    data = StickerPacks.encode(preview),
                    file = offer(name = "Groß.stickers", mime = "application/x-meshup-stickers", size = 2_000_000, hashes = ramp(8 * 32, 5)),
                ),
            ),
            // Alles zusammen in Deklarationsreihenfolge (nicht sinnvoll, aber jede Stelle einmal belegt).
            "msg-media-order" to Payload.Message(
                id = "x1", sentAt = t0 + 31, text = "alles", image = jpeg, imageWidth = 2, imageHeight = 3, replyTo = "m-0",
                audio = ogg, audioDurationMs = 1, waveform = wave.copyOf(3), file = offer(name = "x", mime = "x/y"), forwarded = true,
                location = LocationInfo(lat = 1.5, lon = 2.5, accuracy = 1f, liveUntil = 9, requestId = "q", name = "Ort", address = "Weg 1", liveInNetwork = true),
                expiresInMs = 1000, album = AlbumInfo(id = album, index = 1, count = 2, videos = 1), viewOnce = ViewOnceMedia(image = jpeg),
                radio = true, locationRequest = LocationRequestInfo(until = 5), vcard = "V", ics = "I",
                sticker = StickerInfo(lottie = true), thread = "root", replyFallback = true, stickerPack = StickerPackShare(data = byteArrayOf(-65, -1)),
            ),
        )
        val cbor = Codec.cbor
        val classes = listOf(
            entry("sticker-pack-file", StickerPacks.encode(pack)),
            entry("sticker-pack-preview", StickerPacks.encode(preview)),
            entry("typing-recording", cbor.encodeToByteArray(TypingSignal.serializer(), TypingSignal(typing = true, recording = true))),
        )
        // Blöcke wie FileTransfers.prepareOutgoing: ChaCha20-Poly1305 mit Nonce aus dem Blockindex, AD = Datei-ID.
        val key = ramp(32, 13)
        val fileId = ramp(16, 17)
        val plain = ByteArray(1000) { (it * 31 + 7).toByte() }
        return buildJsonObject {
            put("comment", "Erzeugt von IosMediaVectorsTest.kt (app/src/test) aus den Quellen der App, siehe ios/README.md.")
            putJsonArray("payloads") { payloads.forEach { (name, p) -> add(entry(name, Codec.encodePayload(p))) } }
            putJsonArray("classes") { classes.forEach { add(it) } }
            putJsonArray("chunkSizes") {
                for (size in listOf(1L, 262_144L, 1L shl 30, (1L shl 30) + 1, 1_500_000_000L, 2L * 1024 * 1024 * 1024)) addJsonObject {
                    put("size", size)
                    put("chunkSize", FileTransfers.chunkSizeFor(size))
                }
            }
            putJsonArray("chunks") {
                for (index in listOf(0, 1, 0x01020304)) addJsonObject {
                    val enc = Crypto.aeadEncrypt(key, FileTransfers.nonce(index), fileId, plain)
                    put("key", key.toHex())
                    put("fileId", fileId.toHex())
                    put("index", index)
                    put("nonce", FileTransfers.nonce(index).toHex())
                    put("plain", plain.toHex())
                    put("enc", enc.toHex())
                    put("sha256", Crypto.sha256(enc).toHex())
                }
            }
            putJsonArray("names") {
                for (name in listOf("a/b\\c:d*e?f\"g<h>i|j.txt", "  ", "x".repeat(130), "Tab\tNeu\nZeile.pdf")) addJsonObject {
                    put("name", name)
                    put("clean", FileTransfers.sanitizeName(name))
                }
            }
        }
    }
}
