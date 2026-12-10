package eu.threedns.meshup.ios

import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.ios.IosVectors.entry
import eu.threedns.meshup.ios.IosVectors.fill
import eu.threedns.meshup.mesh.protocol.CallSignal
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.GroupMember
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.mesh.protocol.PseudonymDevice
import eu.threedns.meshup.mesh.protocol.PseudonymItem
import eu.threedns.meshup.mesh.protocol.PseudonymTransfer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.putJsonArray
import org.junit.Test

/**
 * Vectors/kotlin-multidevice.json: Anrufe auf allen Geräten eines Kontos und Pseudonyme auf allen eigenen Geräten für den
 * iOS-Core (MultiDeviceVectorTests.swift) – die Anrufsignale DEVICE_STATE (frei, telefoniert, abgelehnt) und END (anderswo
 * angenommen bzw. abgelehnt, besetzt), auch mit Gruppe; der Pseudonym-Abgleich „pseudo“ (Einträge mit und ohne Absender, mit
 * Zustellschlüsseln, leer) und die Übergabe im Frame PSEUDONYM (OFFER samt Gruppenstand, ACCEPT). Benannte Argumente, damit
 * neue Felder mit Vorgabewert den Generator nicht brechen.
 */
class IosMultiDeviceVectorsTest {
    private val call = "3f2a9c1e-5b7d-4e21-9a0c-6d8e2f4b1a73"
    private val gid = "0b8a9c1e-1111-4222-8333-944445555666"
    private val pseudonym = KeyPair.fromPrivate(fill(32, 0x51))
    private val carl = KeyPair.fromPrivate(fill(32, 0x52))

    @Test
    fun multiDeviceVectorsMatchTheCommittedFile() = IosVectors.check("kotlin-multidevice.json", vectors())

    private fun signal(s: CallSignal) = Codec.cbor.encodeToByteArray(CallSignal.serializer(), s)

    private fun transfer(t: PseudonymTransfer) = Codec.cbor.encodeToByteArray(PseudonymTransfer.serializer(), t)

    private fun vectors(): JsonObject {
        val signals = listOf(
            "device-idle" to CallSignal(callId = call, type = CallSignal.DEVICE_STATE, reason = CallSignal.DEVICE_IDLE),
            "device-busy" to CallSignal(callId = call, type = CallSignal.DEVICE_STATE, reason = CallSignal.DEVICE_BUSY),
            "device-declined" to CallSignal(callId = call, type = CallSignal.DEVICE_STATE, reason = CallSignal.DEVICE_DECLINED),
            "device-busy-group" to CallSignal(callId = call, type = CallSignal.DEVICE_STATE, reason = CallSignal.DEVICE_BUSY, groupId = gid),
            "end-elsewhere" to CallSignal(callId = call, type = CallSignal.END, reason = CallSignal.REASON_ELSEWHERE),
            "end-declined-elsewhere" to CallSignal(callId = call, type = CallSignal.END, reason = CallSignal.REASON_DECLINED_ELSEWHERE),
            "end-busy" to CallSignal(callId = call, type = CallSignal.END, reason = CallSignal.REASON_BUSY),
            "end-elsewhere-group" to CallSignal(callId = call, type = CallSignal.END, reason = CallSignal.REASON_ELSEWHERE, groupId = gid),
        )

        val message = Codec.encodePayload(Payload.Message(id = "m1", sentAt = 1791727402000L, groupId = gid, text = "Hallo Wanderer"))
        val reaction = Codec.encodePayload(Payload.Reaction(messageId = "m1", emoji = "👍", groupId = gid, at = 1791727403000L))
        val devices = listOf(PseudonymDevice(fill(32, 0x61), fill(32, 0x71)), PseudonymDevice(fill(32, 0x62), fill(32, 0x72)))
        val syncs = listOf(
            "sync-items" to Payload.PseudonymSync(
                items = listOf(PseudonymItem(gid, message, from = carl.publicKey.toHex()), PseudonymItem(gid, reaction)),
                devices = devices,
            ),
            "sync-own" to Payload.PseudonymSync(items = listOf(PseudonymItem(gid, reaction))),
            "sync-devices" to Payload.PseudonymSync(devices = devices),
            "sync-empty" to Payload.PseudonymSync(),
        )

        val group = Codec.encodePayload(
            Payload.GroupUpdate(
                groupId = gid, name = "Wanderfreunde", members = listOf(GroupMember(carl.publicKey, "Carl"), GroupMember(pseudonym.publicKey, "Wanderer")),
                admins = listOf(carl.publicKey), version = 9, anonymous = listOf(pseudonym.publicKey),
            ),
        )
        val transfers = listOf(
            "offer" to PseudonymTransfer(
                kind = PseudonymTransfer.OFFER, pseudonym = pseudonym.publicKey, privateKey = pseudonym.privateKey, name = "Wanderer",
                groupId = gid, createdAt = 1791727400000L, group = group, disappearingMs = 86_400_000L, devices = devices.take(1),
            ),
            "offer-plain" to PseudonymTransfer(
                kind = PseudonymTransfer.OFFER, pseudonym = pseudonym.publicKey, privateKey = pseudonym.privateKey, groupId = gid, group = group,
            ),
            "accept" to PseudonymTransfer(kind = PseudonymTransfer.ACCEPT, pseudonym = pseudonym.publicKey, delivery = fill(32, 0x62)),
        )

        return buildJsonObject {
            putJsonArray("signals") { signals.forEach { (name, s) -> add(entry(name, signal(s))) } }
            putJsonArray("syncs") { syncs.forEach { (name, p) -> add(entry(name, Codec.encodePayload(p))) } }
            putJsonArray("transfers") {
                add(entry("group", group))
                transfers.forEach { (name, t) -> add(entry(name, transfer(t))) }
            }
        }
    }
}
