package eu.threedns.meshup.ios

import eu.threedns.meshup.ios.IosVectors.entry
import eu.threedns.meshup.ios.IosVectors.fill
import eu.threedns.meshup.mesh.protocol.AboutSignal
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.FileOffer
import eu.threedns.meshup.mesh.protocol.Hello
import eu.threedns.meshup.mesh.protocol.LinkPreviewInfo
import eu.threedns.meshup.mesh.protocol.LinkProfile
import eu.threedns.meshup.mesh.protocol.Mention
import eu.threedns.meshup.mesh.protocol.Payload
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.junit.Test

/**
 * Vectors/kotlin-status.json: Status (story, story-view, story-delete), Antworten auf einen Status und geteilte Status
 * (Payload.Message.storyId bzw. sharedStory), Profil mit Bild, Banner und Info, Hello mit Prüfsummen der Bilder bzw.
 * verborgener Info, LinkProfile mit Bildern und AboutSignal. Benannte Argumente, damit neue Felder mit Vorgabewert den
 * Generator nicht brechen.
 */
class IosStatusVectorsTest {

    @Test
    fun statusVectorsMatchTheCommittedFile() = IosVectors.check("kotlin-status.json", vectors())

    private fun vectors(): JsonObject {
        val t0 = 1791090200000L
        val jpeg = byteArrayOf(-1, -40, -1, -32, 0, 16, 74, 70, 73, 70, 0, 1, -1, -39)
        val anna = "ab".repeat(32)
        val offer = FileOffer(
            fileId = ByteArray(16) { (it * 7 - 60).toByte() },
            name = "Status_5f0c2a9e-7d4b-41e3-a8c6-b0d2e9f17a35.mp4",
            mime = "video/mp4",
            size = 4_718_592,
            chunkSize = 262_144,
            key = ByteArray(32) { (it * 13 - 100).toByte() },
            hashes = ByteArray(64) { (it * 3).toByte() },
            thumbnail = jpeg,
            width = 720,
            height = 1280,
            durationMs = 61_500,
        )
        val payloads = listOf(
            // Textstatus: Hintergrund als ARGB mit Vorzeichen (negativ in CBOR), Schrift, Größe (Float), Link, Erwähnung, noSave.
            "story-text" to Payload.Story(
                id = "5f0c2a9e-7d4b-41e3-a8c6-b0d2e9f17a35", sentAt = t0, kind = 2, text = "Schönes Wochenende @Anna https://3dns.eu",
                background = 0xFF7B47B8.toInt(), font = 2, expiresInMs = 86_400_000, textScale = 1.5f,
                link = LinkPreviewInfo(url = "https://3dns.eu", title = "3DNS", image = byteArrayOf(1, -2, 3)), noSave = true,
                mentions = listOf(Mention(id = anna, start = 19, length = 5)),
            ),
            // Textstatus mit Vorgabewerten (Hintergrund 0, Schrift 0, Größe 1 fehlen).
            "story-text-plain" to Payload.Story(id = "s-plain", sentAt = t0 + 1, kind = 2, text = "Hallo", expiresInMs = 86_400_000),
            // Nachgelieferter Fotostatus mit Restlaufzeit und Bildunterschrift.
            "story-photo" to Payload.Story(
                id = "s-photo", sentAt = t0 + 2, kind = 0, text = "Am See", image = jpeg, width = 1600, height = 1200, expiresInMs = 3_600_000,
            ),
            // Videostatus: nur das Manifest (FileOffer) samt Vorschaubild, die Blöcke kämen P2P.
            "story-video" to Payload.Story(
                id = "s-video", sentAt = t0 + 3, kind = 1, file = offer, width = 720, height = 1280, durationMs = 61_500, expiresInMs = 86_400_000,
            ),
            "story-view" to Payload.StoryView(storyId = "s-photo", at = t0 + 10),
            "story-view-liked" to Payload.StoryView(storyId = "s-photo", at = t0 + 11, liked = true),
            "story-view-unliked" to Payload.StoryView(storyId = "s-photo", at = t0 + 12, liked = false),
            "story-delete" to Payload.StoryDelete(ids = listOf("s-photo", "s-video")),
            // Antwort auf einen Status: gewöhnliche Nachricht mit storyId.
            "msg-story-reply" to Payload.Message(id = "r1", sentAt = t0 + 20, text = "😍", storyId = "s-photo"),
            // Status in einen Chat geteilt: nur die ID, der Text ist der Hinweis für ältere Versionen.
            "msg-shared-story" to Payload.Message(id = "sh1", sentAt = t0 + 21, text = "Hat einen Status geteilt", sharedStory = "s-photo"),
            // Profil mit Bild, Banner, Info und Push-Adresse.
            "profile-avatar" to Payload.Profile(
                name = "Anna", about = "Bin unterwegs", avatar = jpeg, banner = byteArrayOf(-1, -40, 7, -1, -39), version = t0 + 30,
                pushEndpoint = "https://mesh-node1.3xd.eu/apns/00ff", nodes = listOf("mesh-node1.3xd.eu:47480"),
            ),
        )
        val cbor = Codec.cbor
        val classes = listOf(
            // So schickt der iOS-Client sein Hello: Info verborgen bzw. öffentlich, mit den Prüfsummen von Bild und Banner.
            entry("hello-avatar-hidden-about", cbor.encodeToByteArray(Hello.serializer(), Hello(name = "Dominic", avatarHash = fill(16, 0xa5), bannerHash = fill(16, 0x5a), relay = false, aboutHidden = true))),
            entry("hello-about-avatar", cbor.encodeToByteArray(Hello.serializer(), Hello(name = "Dominic", about = "Hallo 👋", avatarHash = fill(16, 0x81), relay = false))),
            entry("link-profile-avatar", cbor.encodeToByteArray(LinkProfile.serializer(), LinkProfile(name = "Anna", about = "Bin unterwegs", avatar = jpeg, banner = byteArrayOf(-1, -40, 7, -1, -39), pushEndpoint = "https://mesh-node1.3xd.eu/apns/00ff"))),
            entry("link-profile-hidden", cbor.encodeToByteArray(LinkProfile.serializer(), LinkProfile(name = "Anna"))),
            entry("about-unicode", cbor.encodeToByteArray(AboutSignal.serializer(), AboutSignal(about = "Grüße aus Pirna ☀"))),
        )
        return buildJsonObject {
            put("comment", "Erzeugt von IosStatusVectorsTest.kt (app/src/test) aus den Quellen der App, siehe ios/README.md.")
            putJsonArray("payloads") { payloads.forEach { (name, p) -> add(entry(name, Codec.encodePayload(p))) } }
            putJsonArray("classes") { classes.forEach { add(it) } }
        }
    }
}
