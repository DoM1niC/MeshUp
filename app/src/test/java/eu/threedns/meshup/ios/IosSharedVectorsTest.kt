package eu.threedns.meshup.ios

import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.ios.IosVectors.entry
import eu.threedns.meshup.ios.IosVectors.fill
import eu.threedns.meshup.mesh.MailboxKeys
import eu.threedns.meshup.mesh.SharedContent
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.MailboxHint
import eu.threedns.meshup.mesh.protocol.Payload
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.junit.Test

/**
 * Vectors/kotlin-shared.json: Sammel-Ablage (docs/plan-sender-keys.md Etappe 1) für den iOS-Core – die Kodierung von
 * Payload.Shared (mit und ohne ersetzten Umschlag), Postfach-Hinweise mit „shared“ in Profil und Node-Hinweis, ein Blob mit
 * festem Schlüssel (SharedContent.seal: Inhalt, Blob, Blob-ID samt Verweis darauf) und ein Hinweis aus MailboxKeys.hint.
 * Benannte Argumente, damit neue Felder mit Vorgabewert den Generator nicht brechen.
 */
class IosSharedVectorsTest {

    @Test
    fun sharedVectorsMatchTheCommittedFile() = IosVectors.check("kotlin-shared.json", vectors())

    private fun vectors(): JsonObject {
        val node = "mesh-node1.3xd.eu:47480"
        val hint = MailboxHint(node = node, id = fill(16, 1), label = fill(16, 2), token = fill(16, 3), shared = true)
        val old = MailboxHint(node = "b.example:47480", id = fill(16, 4), label = fill(16, 5), token = fill(16, 6))
        val inner = Codec.encodePayload(
            Payload.Message(id = "m-1", sentAt = 1791090200000L, groupId = "0f8e6c4a-1b2d-4e3f-9a5b-7c6d8e9f0a1b", text = "Ankündigung"),
        )
        val blob = SharedContent.seal(inner, fill(32, 5))
        val pointer = SharedContent.pointer(blob, fill(16, 7), fill(32, 9))
        val payloads = listOf(
            "shared-pointer" to pointer,
            "shared-plain" to Payload.Shared(blob = fill(16, 1), key = fill(32, 2), size = 300),
            "nodes-mailbox-shared" to Payload.Nodes(nodes = listOf(node), version = 1234, mailboxes = listOf(hint)),
            "profile-mailbox-shared" to Payload.Profile(name = "Anna", version = 5, nodes = listOf(node), mailboxes = listOf(hint, old)),
        )
        val keys = MailboxKeys.hint(fill(32, 1), node, fill(32, 2), fill(32, 3))
        return buildJsonObject {
            putJsonArray("payloads") { payloads.forEach { (name, p) -> add(entry(name, Codec.encodePayload(p))) } }
            putJsonObject("blob") {
                put("inner", inner.toHex())
                put("key", blob.key.toHex())
                put("data", blob.data.toHex())
                put("id", blob.id.toHex())
                put("pointer", Codec.encodePayload(pointer).toHex())
            }
            putJsonObject("hint") {
                put("node", keys.node)
                put("id", keys.id.toHex())
                put("label", keys.label.toHex())
                put("token", keys.token.toHex())
                put("shared", keys.shared)
            }
        }
    }
}
