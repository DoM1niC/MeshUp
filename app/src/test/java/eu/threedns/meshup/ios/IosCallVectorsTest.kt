package eu.threedns.meshup.ios

import eu.threedns.meshup.call.Adpcm
import eu.threedns.meshup.call.VideoFrame
import eu.threedns.meshup.call.VideoPackets
import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.XEdDSA
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.ios.IosVectors.entry
import eu.threedns.meshup.ios.IosVectors.fill
import eu.threedns.meshup.mesh.protocol.CallSignal
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.NetCallRef
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.mesh.protocol.RadioSignal
import eu.threedns.meshup.mesh.protocol.SosBeacon
import eu.threedns.meshup.radio.RadioPackets
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonArray
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.junit.Test

/**
 * Vectors/kotlin-calls.json: Anrufe, Funkgerät und Notruf für den iOS-Core – Anrufsignale (Frame 0x40, auch mit Gruppe und
 * Netz-Bezug), IMA-ADPCM über feste Abtastwerte samt Tonpaket, Videopakete (Kopf, Fragmente, SPS/PPS), Funksignale und
 * Funk-Tonpakete, Notruf und Antwort im Umschlag sowie der signierte Notruf in der Nähe (SosBeacon, Frame 0x60) mit fester
 * Zufallszahl, damit auch die Signatur vergleichbar ist. Benannte Argumente, damit neue Felder mit Vorgabewert den Generator
 * nicht brechen.
 */
class IosCallVectorsTest {

    @Test
    fun callVectorsMatchTheCommittedFile() = IosVectors.check("kotlin-calls.json", vectors())

    private fun signal(bytes: CallSignal) = Codec.cbor.encodeToByteArray(CallSignal.serializer(), bytes)

    private fun radio(bytes: RadioSignal) = Codec.cbor.encodeToByteArray(RadioSignal.serializer(), bytes)

    /** Feste Abtastwerte: Rampe, Sprünge, Grenzwerte und ein Stück Stille – ohne Gleitkomma, damit sie überall gleich sind. */
    private fun pcm(n: Int): ShortArray = ShortArray(n) { i ->
        when {
            i < 40 -> (i * 800 - 16000).toShort()
            i < 60 -> if (i % 2 == 0) Short.MAX_VALUE else Short.MIN_VALUE
            i < 120 -> 0
            i < 400 -> (((i * 7919) % 6000) - 3000).toShort()
            else -> ((i % 50) * 600 - 15000).toShort()
        }
    }

    private fun vectors(): JsonObject {
        val call = "3f2a9c1e-5b7d-4e21-9a0c-6d8e2f4b1a73"
        val signals = listOf(
            "offer-voice" to CallSignal(callId = call, type = CallSignal.OFFER, upgrade = true),
            "offer-video" to CallSignal(callId = call, type = CallSignal.OFFER, video = true, upgrade = true),
            "offer-old" to CallSignal(callId = call, type = CallSignal.OFFER),
            "ringing" to CallSignal(callId = call, type = CallSignal.RINGING),
            "accept-video" to CallSignal(callId = call, type = CallSignal.ACCEPT, video = true, upgrade = true),
            "reject-declined" to CallSignal(callId = call, type = CallSignal.REJECT, reason = CallSignal.REASON_DECLINED),
            "reject-busy" to CallSignal(callId = call, type = CallSignal.REJECT, reason = CallSignal.REASON_BUSY),
            "end" to CallSignal(callId = call, type = CallSignal.END),
            "video-on" to CallSignal(callId = call, type = CallSignal.VIDEO_ON),
            "video-off-paused" to CallSignal(callId = call, type = CallSignal.VIDEO_OFF, reason = CallSignal.REASON_PAUSED),
            "keyframe" to CallSignal(callId = call, type = CallSignal.KEYFRAME),
            "video-slow" to CallSignal(callId = call, type = CallSignal.VIDEO_SLOW),
            "resume-connected" to CallSignal(
                callId = call, type = CallSignal.RESUME, reason = CallSignal.STATE_CONNECTED, video = true, upgrade = true,
            ),
            "video-request" to CallSignal(callId = call, type = CallSignal.VIDEO_REQUEST),
            "video-accept" to CallSignal(callId = call, type = CallSignal.VIDEO_ACCEPT, video = true),
            "video-decline-expired" to CallSignal(callId = call, type = CallSignal.VIDEO_DECLINE, reason = CallSignal.UPGRADE_EXPIRED),
            "hold" to CallSignal(callId = call, type = CallSignal.HOLD),
            "unhold" to CallSignal(callId = call, type = CallSignal.UNHOLD),
            "invite-group" to CallSignal(
                callId = call, type = CallSignal.INVITE, video = true, groupId = "g-1", members = listOf("aa".repeat(32)),
                invited = listOf("bb".repeat(32), "cc".repeat(32)), again = true, upgrade = true,
            ),
            "join-camera" to CallSignal(callId = call, type = CallSignal.JOIN, groupId = "g-1", camera = true, upgrade = true),
            "present-empty" to CallSignal(callId = call, type = CallSignal.PRESENT, groupId = "g-1", members = listOf(), invited = listOf()),
            "net-full" to CallSignal(
                callId = call, type = CallSignal.END, reason = CallSignal.REASON_ELSEWHERE,
                net = NetCallRef(
                    chatId = "!abc:bridge.meshup.invalid", callId = "n-1", login = "me", sender = "ghost", name = "Erika",
                    network = "whatsapp", error = NetCallRef.ERROR_PRIVACY, where = NetCallRef.WHERE_PHONE, group = true,
                ),
                upgrade = true,
            ),
            "net-empty" to CallSignal(callId = call, type = CallSignal.OFFER, net = NetCallRef()),
        )

        // ADPCM: drei aufeinanderfolgende Blöcke mit durchgehendem Zustand, dazu was der Dekoder daraus macht.
        val samples = pcm(3 * 320)
        val state = Adpcm.EncoderState()
        val blocks = (0 until 3).map { b -> Adpcm.encode(samples.copyOfRange(b * 320, b * 320 + 320), 320, state) }
        val odd = Adpcm.encode(samples.copyOfRange(0, 7), 7, Adpcm.EncoderState())

        val config = byteArrayOf(0, 0, 0, 1, 0x67, 0x42, -64, 0x1e, -38, 2, -128, -10, 0, 0, 0, 1, 0x68, -50, 0x3c, -128)
        val frames = listOf(
            Triple(
                "key-config",
                VideoFrame(
                    seq = 7, timestampMs = 123_456, keyframe = true, rotation = 90, width = 640, height = 480, config = config,
                    data = byteArrayOf(0, 0, 0, 1, 0x65) + ByteArray(300) { (it * 13).toByte() },
                ),
                VideoPackets.MAX_PACKET,
            ),
            Triple(
                "delta-split",
                VideoFrame(
                    seq = 0xffff_fffeL, timestampMs = 0xffff_ff00L, keyframe = false, rotation = 270, width = 960, height = 720,
                    config = null, data = byteArrayOf(0, 0, 0, 1, 0x41) + ByteArray(20_000) { (it * 7 + 3).toByte() },
                ),
                16 * 1024,
            ),
            Triple(
                "screen-key-split",
                VideoFrame(
                    seq = 0, timestampMs = 5, keyframe = true, rotation = -90, width = 720, height = 720, config = config,
                    data = byteArrayOf(0, 0, 0, 1, 0x65) + ByteArray(10_000) { (it * 31).toByte() }, screen = true,
                ),
                4 * 1024,
            ),
        )

        val radioCall = byteArrayOf(0x12, 0x34) + blocks[0]
        val txId = "0123456789abcdef"

        val t0 = 1791090200000L
        val sosId = "0f1e2d3c4b5a69788796a5b4c3d2e1f0"
        val payloads = listOf(
            "sos-start" to Payload.Sos(id = sosId, startedAt = t0, at = t0),
            "sos-full" to Payload.Sos(
                id = sosId, startedAt = t0, seq = 3, at = t0 + 30_000, lat = 52.520008, lon = 13.404954, accuracy = 12.5f,
                locatedAt = t0 + 29_000, text = "Bin gestürzt", nearby = true,
            ),
            "sos-ended" to Payload.Sos(id = sosId, startedAt = t0, seq = 4, at = t0 + 60_000, ended = true),
            "sos-reply-seen" to Payload.SosReply(id = sosId, kind = Payload.SosReply.SEEN, at = t0 + 1000),
            "sos-reply-coming" to Payload.SosReply(id = sosId, kind = Payload.SosReply.COMING, at = t0 + 2000, name = "Bea"),
        )

        val keys = KeyPair.fromPrivate(fill(32, 0x41))
        val beacons = listOf(
            "beacon-minimal" to SosBeacon(id = fill(16, 0x10), key = keys.publicKey, startedAt = t0, sentAt = t0),
            "beacon-full" to SosBeacon(
                id = ByteArray(16) { (it * 17).toByte() }, key = keys.publicKey, name = "Anna", startedAt = t0, seq = 2,
                sentAt = t0 + 10_000, lat = -33.8688, lon = 151.2093, accuracy = 8.25f, locatedAt = t0 + 9_000,
                text = "Hilfe – Unfall", maxHops = 4, hops = 3,
            ),
            "beacon-ended" to SosBeacon(
                id = fill(16, 0x10), key = keys.publicKey, startedAt = t0, seq = 5, sentAt = t0 + 50_000, ended = true, maxHops = 300,
            ),
        )

        return buildJsonObject {
            putJsonArray("signals") { signals.forEach { (name, s) -> add(entry(name, signal(s))) } }
            putJsonObject("adpcm") {
                putJsonArray("pcm") { samples.forEach { add(it.toInt()) } }
                putJsonArray("blocks") { blocks.forEach { add(it.toHex()) } }
                putJsonArray("decoded") {
                    blocks.forEach { block ->
                        val out = ShortArray(320)
                        Adpcm.decode(block, 0, block.size, out)
                        addJsonArray { out.forEach { add(it.toInt()) } }
                    }
                }
                put("odd", odd.toHex())
                put("state", "${state.predictor} ${state.index}")
                // Paket wie im Anruf: seq (u16 BE) | Block.
                put("packet", (byteArrayOf(0xff.toByte(), 0xfe.toByte()) + blocks[1]).toHex())
            }
            putJsonArray("video") {
                frames.forEach { (name, frame, maxPacket) ->
                    addJsonObject {
                        put("name", name)
                        put("seq", frame.seq)
                        put("timestampMs", frame.timestampMs)
                        put("keyframe", frame.keyframe)
                        put("rotation", frame.rotation)
                        put("width", frame.width)
                        put("height", frame.height)
                        frame.config?.let { put("config", it.toHex()) }
                        put("data", frame.data.toHex())
                        put("screen", frame.screen)
                        put("maxPacket", maxPacket)
                        putJsonArray("packets") { VideoPackets.split(frame, maxPacket).forEach { add(it.toHex()) } }
                    }
                }
            }
            putJsonArray("radioSignals") {
                add(entry("talk", radio(RadioSignal(txId = txId, type = RadioSignal.TALK, startedAt = t0, messageId = "m-1"))))
                add(entry("talk-group", radio(RadioSignal(txId = txId, type = RadioSignal.TALK, groupId = "g-1", startedAt = t0, messageId = "m-2"))))
                add(entry("end", radio(RadioSignal(txId = txId, type = RadioSignal.END, durationMs = 4321))))
                add(entry("end-discarded", radio(RadioSignal(txId = txId, type = RadioSignal.END))))
            }
            putJsonObject("radioPacket") {
                put("txId", txId)
                put("call", radioCall.toHex())
                put("hex", RadioPackets.pack(txId, radioCall).toHex())
            }
            putJsonArray("payloads") { payloads.forEach { (name, p) -> add(entry(name, Codec.encodePayload(p))) } }
            putJsonObject("sos") {
                put("privateKey", keys.privateKey.toHex())
                put("publicKey", keys.publicKey.toHex())
                put("random", fill(64, 9).toHex())
                putJsonArray("beacons") {
                    beacons.forEach { (name, b) ->
                        val sig = XEdDSA.sign(keys.privateKey, b.signedBytes(), fill(64, 9))
                        addJsonObject {
                            put("name", name)
                            put("signed", b.signedBytes().toHex())
                            put("sig", sig.toHex())
                            put("hex", b.copy(sig = sig).encode().toHex())
                            put("unsigned", b.encode().toHex())
                        }
                    }
                }
            }
        }
    }
}
