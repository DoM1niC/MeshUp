package eu.threedns.meshup.ios

import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.devices.DeviceListRules
import eu.threedns.meshup.devices.Handover
import eu.threedns.meshup.devices.HandoverExtras
import eu.threedns.meshup.devices.OwnDeviceNote
import eu.threedns.meshup.devices.PairMessage
import eu.threedns.meshup.devices.PairProtocol
import eu.threedns.meshup.ios.IosVectors.entry
import eu.threedns.meshup.ios.IosVectors.fill
import eu.threedns.meshup.mesh.protocol.DeviceEntry
import eu.threedns.meshup.mesh.protocol.DeviceKind
import eu.threedns.meshup.mesh.protocol.DeviceListBody
import eu.threedns.meshup.mesh.protocol.DeviceListCodec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.junit.Test

/**
 * Vectors/kotlin-handover.json: Hauptgerät übertragen und übernehmen für den iOS-Core (HandoverVectorTests.swift) – die
 * Listen der Übertragung und der Übernahme als kanonischer Body (auch die Fälle, die nicht passen, und die Grenze der
 * Widerrufe), die Version einer Übernahme, die Nachrichten HANDOVER_* als CBOR, HandoverExtras als JSON (wie der
 * HandoverManager sie schreibt und liest), die Namen nach einer Übertragung und die Antworten beim Klären abgebrochener
 * Versuche. Signaturen kommen nicht vor – Listen signiert der iOS-Core wie in kotlin-devices.json.
 */
class IosHandoverVectorsTest {
    private val at = 1791727402000L
    private val account = KeyPair.fromPrivate(fill(32, 0x11)).publicKey
    private val tablet = KeyPair.fromPrivate(fill(32, 0x12)).publicKey
    private val laptop = KeyPair.fromPrivate(fill(32, 0x13)).publicKey
    private val fresh = KeyPair.fromPrivate(fill(32, 0x14)).publicKey
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun handoverVectorsMatchTheCommittedFile() = IosVectors.check("kotlin-handover.json", vectors())

    private fun current(revoked: List<ByteArray> = listOf(fill(32, 0x41))) = DeviceListBody(
        format = DeviceListCodec.FORMAT, account = account, version = 7, issuedAt = at - 60_000,
        devices = listOf(
            DeviceEntry(account, DeviceKind.PHONE, DeviceEntry.PRIMARY, at - 9000),
            DeviceEntry(tablet, DeviceKind.TABLET, 0, at - 5000, fill(64, 0x52)),
            DeviceEntry(laptop, DeviceKind.DESKTOP, 0, at - 3000, fill(64, 0x53)),
        ),
        revoked = revoked,
    )

    private fun vectors(): JsonObject = buildJsonObject {
        put("account", account.toHex())
        put("tablet", tablet.toHex())
        put("laptop", laptop.toHex())
        put("fresh", fresh.toHex())
        put("at", at)
        put("current", DeviceListCodec.encodeBody(current()).toHex())
        put("proof", fill(64, 0x66).toHex())
        putJsonArray("transfer") {
            val many = (0 until 40).map { fill(32, 0x80 + it) }
            val cases = listOf(
                Triple("transfer", current(), Pair(tablet, fresh)),
                Triple("known-revoked", current(), Pair(laptop, fresh)),
                Triple("revoked-capped", current(many), Pair(tablet, fresh)),
                Triple("target-is-account", current(), Pair(account, fresh)),
                Triple("target-unknown", current(), Pair(fill(32, 0x77), fresh)),
                Triple("new-key-listed", current(), Pair(tablet, laptop)),
                Triple("new-key-revoked", current(listOf(fresh)), Pair(tablet, fresh)),
                Triple("new-key-is-account", current(), Pair(tablet, account)),
            )
            for ((name, base, keys) in cases) {
                val knownRevoked = if (name == "known-revoked") listOf(fill(32, 0x42), fill(32, 0x41), tablet) else emptyList()
                val body = Handover.transferBody(base, keys.first, keys.second, fill(64, 0x66), at, knownRevoked)
                addJsonObject {
                    put("name", name)
                    put("base", DeviceListCodec.encodeBody(base).toHex())
                    put("target", keys.first.toHex())
                    put("newKey", keys.second.toHex())
                    putJsonArray("knownRevoked") { knownRevoked.forEach { add(kotlinx.serialization.json.JsonPrimitive(it.toHex())) } }
                    if (body != null) put("body", DeviceListCodec.encodeBody(body).toHex())
                }
            }
        }
        putJsonArray("becomePrimary") {
            // Übernahme mit einem frischen Schlüssel des bisherigen Hauptgeräts aus einer unbestätigten Übertragung in der Liste.
            val unconfirmed = Handover.transferBody(current(), laptop, fresh, fill(64, 0x66), at - 1000)!!
            val cases = listOf(
                Triple("secondary-takes-over", current(), tablet),
                Triple("after-unconfirmed-transfer", unconfirmed, tablet),
                Triple("restored-primary", current(), account),
                Triple("no-base", null, null),
            )
            for ((name, base, previous) in cases) {
                val version = DeviceListRules.takeoverVersion(base?.version ?: 0, at)
                val kind = if (previous == tablet) DeviceKind.TABLET else DeviceKind.PHONE
                val body = Handover.becomePrimaryBody(base, account, kind, at - 5000, previous, version, at)
                addJsonObject {
                    put("name", name)
                    if (base != null) put("base", DeviceListCodec.encodeBody(base).toHex())
                    if (previous != null) put("previous", previous.toHex())
                    put("kind", kind)
                    put("addedAt", at - 5000)
                    put("version", version)
                    put("body", DeviceListCodec.encodeBody(body).toHex())
                }
            }
        }
        putJsonArray("takeoverVersion") {
            for ((known, now) in listOf(0L to at, 7L to at, 1791727402L to at, 1791727401L to at, 1791727410L to at, 5L to 999L)) {
                addJsonObject {
                    put("known", known)
                    put("now", now)
                    put("version", DeviceListRules.takeoverVersion(known, now))
                }
            }
        }
        putJsonArray("messages") { messages().forEach { (name, m) -> add(entry(name, PairProtocol.encode(m))) } }
        putJsonArray("extras") {
            for ((name, extras) in extras()) {
                addJsonObject {
                    put("name", name)
                    put("json", json.encodeToString(HandoverExtras.serializer(), extras))
                }
            }
        }
        // Wie der HandoverManager Fremdes liest: unbekannte Felder egal, kaputt = null.
        putJsonArray("extrasParsed") {
            for (text in listOf("{}", "{\"discoverable\":false,\"future\":1}", "{\"names\":{\"ab\":\"Tablet\"},\"discoveryNodes\":[\"n1\"]}", "kaputt")) {
                addJsonObject {
                    put("json", text)
                    val e = runCatching { json.decodeFromString(HandoverExtras.serializer(), text) }.getOrNull()
                    put("valid", e != null)
                    if (e != null) put("again", json.encodeToString(HandoverExtras.serializer(), e))
                }
            }
        }
        putJsonObject("names") {
            val a = account.toHex()
            val t = tablet.toHex()
            val f = fresh.toHex()
            val l = laptop.toHex()
            val notes = mapOf(a to "Pixel 9", t to "Tablet", l to "Laptop")
            putJsonObject("before") { notes.forEach { (k, v) -> put(k, v) } }
            // Auf dem neuen Hauptgerät (danach A) und auf dem bisherigen (danach der frische Schlüssel, ohne eigenen Eintrag).
            putJsonObject("onTarget") { rename(notes, a, t, f, a, "Tablet neu").forEach { (k, v) -> put(k, v) } }
            putJsonObject("onOld") { rename(notes - a, a, t, f, f, "Pixel 9").forEach { (k, v) -> put(k, v) } }
        }
        putJsonArray("replies") {
            val types = listOf(
                PairProtocol.Type.HANDOVER_STAGED, PairProtocol.Type.HANDOVER_QUERY, PairProtocol.Type.HANDOVER_ABORT,
                PairProtocol.Type.HANDOVER_DONE, PairProtocol.Type.HANDOVER_OFFER,
            )
            for (type in types) {
                for (matches in listOf(true, false)) {
                    for (phase in listOf<Handover.OldPhase?>(null) + Handover.OldPhase.entries) {
                        addJsonObject {
                            put("side", "old")
                            put("type", type)
                            put("matches", matches)
                            put("phase", phase?.name ?: "")
                            put("reply", Handover.oldReply(phase, matches, type).name)
                        }
                    }
                    for (staged in listOf(true, false)) {
                        addJsonObject {
                            put("side", "new")
                            put("type", type)
                            put("matches", matches)
                            put("staged", staged)
                            put("reply", Handover.newReply(staged, matches, type).name)
                        }
                    }
                }
            }
        }
    }

    private fun rename(names: Map<String, String>, account: String, moved: String, newKey: String, self: String, selfName: String): Map<String, String> {
        val notes = names.mapValues { (k, v) -> OwnDeviceNote(k, name = v) }
        return Handover.renameNotes(notes, account, moved, newKey, self, selfName).mapValues { it.value.name }.toSortedMap()
    }

    private fun messages(): List<Pair<String, PairMessage>> {
        val sid = fill(16, 0x0d)
        val body = DeviceListCodec.encodeBody(current())
        val sig = fill(64, 0x5e)
        return listOf(
            "handover-offer" to PairMessage(PairProtocol.Type.HANDOVER_OFFER, sid = sid, listBody = body, listSig = sig),
            "handover-accept" to PairMessage(PairProtocol.Type.HANDOVER_ACCEPT, sid = sid),
            "handover-key" to PairMessage(
                PairProtocol.Type.HANDOVER_KEY, sid = sid, key = fill(32, 0x11), listBody = body, listSig = sig,
                push = "https://push.example/up/abc", extra = json.encodeToString(HandoverExtras.serializer(), extras()[1].second),
            ),
            "handover-key-minimal" to PairMessage(PairProtocol.Type.HANDOVER_KEY, sid = sid, key = fill(32, 0x11), listBody = body, listSig = sig),
            "handover-staged" to PairMessage(PairProtocol.Type.HANDOVER_STAGED, sid = sid, push = "https://push.example/up/def"),
            "handover-staged-minimal" to PairMessage(PairProtocol.Type.HANDOVER_STAGED, sid = sid),
            "handover-done" to PairMessage(PairProtocol.Type.HANDOVER_DONE, sid = sid),
            "handover-abort" to PairMessage(PairProtocol.Type.HANDOVER_ABORT, sid = sid),
            "handover-query" to PairMessage(PairProtocol.Type.HANDOVER_QUERY, sid = sid),
        )
    }

    private fun extras(): List<Pair<String, HandoverExtras>> = listOf(
        "default" to HandoverExtras(),
        "full" to HandoverExtras(
            discoverable = false, discoveryPhone = "+491701234567", discoveryEmail = "anna@example.org", discoveryPhoneId = "p-1",
            discoveryEmailId = "e-2", discoveryNodes = linkedSetOf("node-a", "node-b"),
            names = linkedMapOf(tablet.toHex() to "Tablet – ä", laptop.toHex() to "Laptop"),
        ),
        "names-only" to HandoverExtras(names = mapOf(tablet.toHex() to "iPad")),
        "phone-only" to HandoverExtras(discoveryPhone = "+4930123"),
    )
}
