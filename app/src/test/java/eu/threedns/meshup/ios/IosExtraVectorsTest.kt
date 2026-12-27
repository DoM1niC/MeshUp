package eu.threedns.meshup.ios

import eu.threedns.meshup.contact.ContactCard
import eu.threedns.meshup.crypto.SafetyNumber
import eu.threedns.meshup.ios.IosVectors.entry
import eu.threedns.meshup.ios.IosVectors.fill
import eu.threedns.meshup.mesh.protocol.AboutSignal
import eu.threedns.meshup.mesh.protocol.AwayInfo
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.Hello
import eu.threedns.meshup.mesh.protocol.LinkPreviewInfo
import eu.threedns.meshup.mesh.protocol.MailboxHint
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.mesh.protocol.PollInfo
import eu.threedns.meshup.mesh.protocol.PollVoteInfo
import eu.threedns.meshup.mesh.protocol.PresenceSignal
import eu.threedns.meshup.mesh.protocol.RouteInfo
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.junit.Test

/**
 * Vectors/kotlin-extra.json: Inhalte, die vectors/kotlin.json nicht enthält (Profil mit Nodes und Postfach,
 * Node-Hinweis, Zustellweg, „zuletzt online“, Info, Hello des iOS-Clients, Nachrichten der Phase 1/2), dazu
 * Sicherheitsnummern und Kontaktkarten. Benannte Argumente, damit neue Felder mit Vorgabewert den Generator nicht brechen.
 */
class IosExtraVectorsTest {

    @Test
    fun extraVectorsMatchTheCommittedFile() = IosVectors.check("kotlin-extra.json", vectors())

    private fun msg(
        id: String,
        sentAt: Long,
        text: String,
        replyTo: String? = null,
        forwarded: Boolean = false,
        link: LinkPreviewInfo? = null,
        expiresInMs: Long = 0,
        poll: PollInfo? = null,
        thread: String? = null,
        replyFallback: Boolean = false,
    ) = Payload.Message(
        id = id, sentAt = sentAt, text = text, replyTo = replyTo, forwarded = forwarded, link = link,
        expiresInMs = expiresInMs, poll = poll, thread = thread, replyFallback = replyFallback,
    )

    private fun vectors(): JsonObject {
        val t0 = 1791090200000L
        val node = "mesh-node1.3xd.eu:47480"
        val hint = MailboxHint(node = node, id = fill(16, 1), label = fill(16, 2), token = fill(16, 3))
        val payloads = listOf(
            "profile-nodes-mailbox" to Payload.Profile(name = "Anna", version = 5, intro = true, nodes = listOf(node), mailboxes = listOf(hint)),
            "profile-empty-lists" to Payload.Profile(name = "Bea", about = "Info", version = 1, nodes = listOf(), mailboxes = listOf()),
            "nodes-mailbox" to Payload.Nodes(nodes = listOf(node), version = 1234, mailboxes = listOf(hint)),
            "nodes-plain" to Payload.Nodes(nodes = listOf("a.example:47480"), version = 99),
            "route-mailbox" to Payload.Route(listOf(RouteInfo(envelope = fill(16, 7), via = 5, hops = 2, ack = fill(32, 9)))),
            "route-plain" to Payload.Route(listOf(RouteInfo(envelope = fill(16, 7), via = 3, hops = 4))),
            "seen" to Payload.LastSeen(at = t0),
            "away" to Payload.Away(AwayInfo(from = t0, until = t0 + 86_400_000, text = "Im Urlaub 🏖", version = t0 + 1)),
            "away-ended" to Payload.Away(AwayInfo(version = t0 + 2)),
            "profile-away" to Payload.Profile(name = "Anna", version = 6, away = AwayInfo(from = t0, until = t0 + 86_400_000, text = "Im Urlaub 🏖", version = t0 + 1)),
            "msg-reply" to msg("0d6c1b2a-7f5e-4c3b-9a81-2f4e6d8c0b1a", t0, "Antwort", replyTo = "m-1"),
            "msg-expiring" to msg("a1", t0 + 1, "Weg in einem Tag", expiresInMs = 86_400_000),
            "delete" to Payload.Delete(ids = listOf("m-1", "m-2")),
            // Phase 1: Nachrichten
            "msg-poll" to msg("p1", t0 + 2, "Pizza oder Pasta?", poll = PollInfo(options = listOf("Pizza", "Pasta"), multiple = false, endsAt = t0 + 86_400_000)),
            "msg-poll-multi" to msg("p2", t0 + 3, "Wann?", poll = PollInfo(options = listOf("Mo", "Di", "Mi"), multiple = true)),
            "msg-forwarded" to msg("f1", t0 + 4, "Weitergeleitet", forwarded = true),
            "msg-link-noimage" to msg("l1", t0 + 5, "Siehe https://3dns.eu", link = LinkPreviewInfo(url = "https://3dns.eu", title = "3DNS")),
            "msg-thread-ios" to msg("t9", t0 + 6, "Im Thread", replyTo = "root-1", thread = "root-1", replyFallback = true),
            "poll-close" to Payload.PollClose(pollId = "p1", closedAt = t0 + 7, votes = listOf(PollVoteInfo(voter = fill(32, 5), choices = listOf(1), at = t0 + 6))),
            "vote-retract" to Payload.Vote(pollId = "p1", choices = listOf(), at = t0 + 8),
            "pin" to Payload.Pin(messageId = "m-1", durationMs = 86_400_000, at = t0 + 9),
            "unpin" to Payload.Pin(messageId = "m-1", durationMs = 0, at = t0 + 10),
            "link" to Payload.AddLinkPreview(id = "m-1", link = LinkPreviewInfo(url = "https://3dns.eu", title = "3DNS", description = "Dienste", image = byteArrayOf(1, -2, 3))),
            // Phase 2: Foto im Umschlag (Medienfeld als Zahlenliste) mit Maßen und Bildunterschrift.
            "msg-image" to Payload.Message(
                id = "img1", sentAt = t0 + 12, text = "Bildunterschrift",
                image = byteArrayOf(-1, -40, -1, -32, 0, 16, 74, 70, 73, 70), imageWidth = 640, imageHeight = 480,
            ),
            "timer-off" to Payload.ChatTimer(disappearingMs = 0, at = t0 + 11),
        )
        val cbor = Codec.cbor
        val classes = listOf(
            entry("about", cbor.encodeToByteArray(AboutSignal.serializer(), AboutSignal(about = "Hier"))),
            entry("about-hidden", cbor.encodeToByteArray(AboutSignal.serializer(), AboutSignal(about = "", hidden = true))),
            entry("hello-ios", cbor.encodeToByteArray(Hello.serializer(), Hello(name = "Dominic", relay = false, protocol = 1, aboutHidden = true))),
            entry("presence-hidden", cbor.encodeToByteArray(PresenceSignal.serializer(), PresenceSignal(active = false))),
        )
        val ka = "15323ce2f357d0e8de6876c218f39f0a661935fb3b04bcd72d27064087552c0f"
        val kb = "7a02f5a5e5b8c2d6d0d1d6f0bd0b8f6a76da52a4e0f8a41d4c6c50ae5dfcf20b"
        val cards = listOf(
            ContactCard(key = ka, name = "Jürgen Müller & Co", nodes = listOf(node)),
            ContactCard(key = kb, name = "Anna"),
            ContactCard(key = kb, name = "Zoë ☀ 1+1=2?", nodes = listOf("node.example:47480", "[2001:db8::1]:47480")),
            ContactCard(key = kb, name = "Folgen", follow = true),
        )
        return buildJsonObject {
            put("comment", "Erzeugt von IosExtraVectorsTest.kt (app/src/test) aus den Quellen der App, siehe meshup_ios.")
            putJsonArray("payloads") { payloads.forEach { (name, p) -> add(entry(name, Codec.encodePayload(p))) } }
            putJsonArray("classes") { classes.forEach { add(it) } }
            putJsonArray("safetyNumbers") {
                for ((a, b) in listOf(ka to kb, kb to ka)) addJsonObject {
                    put("a", a)
                    put("b", b)
                    putJsonArray("groups") { SafetyNumber.of(a, b).forEach { add(it) } }
                }
            }
            putJsonArray("contactCards") {
                for (card in cards) addJsonObject {
                    put("key", card.key)
                    put("name", card.name)
                    putJsonArray("nodes") { card.nodes.forEach { add(it) } }
                    if (card.follow) put("follow", true)
                    put("uri", card.toUri())
                }
            }
        }
    }
}
