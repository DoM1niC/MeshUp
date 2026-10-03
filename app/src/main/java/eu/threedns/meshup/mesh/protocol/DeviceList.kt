@file:Suppress("ArrayInDataClass")

package eu.threedns.meshup.mesh.protocol

import eu.threedns.meshup.crypto.XEdDSA
import kotlinx.serialization.Serializable
import kotlinx.serialization.cbor.ByteString
import kotlinx.serialization.cbor.Cbor

/**
 * Geräteliste eines Kontos, Format 1 (Mehrgeräte). Das Konto A beglaubigt damit, welche Geräteschlüssel
 * zu ihm gehören. Jeder Kontakt kennt A schon und prüft die Liste ohne weiteren Schlüssel:
 *
 *     body = {format: 1, account: A, version, issuedAt,
 *             devices: [{key, kind, flags, addedAt, proof}], revoked: [key …]}
 *     sig  = XEdDSA(A privat, "MeshUp-devices/1" ‖ body)
 *
 * Geprüft wird die Signatur über die Bytes des Bodys, genau wie sie unterwegs sind; dekodiert wird erst
 * danach, mit ignoreUnknownKeys – spätere Versionen dürfen Felder ergänzen, ohne das Format zu wechseln.
 * Erzeugt wird der Body kanonisch ([DeviceListCodec.encodeBody]): feste Feldreihenfolge, alle Felder,
 * Längen vorab, Schlüssel als CBOR-Byte-Strings, Geräte und Widerrufe nach Schlüssel sortiert.
 *
 * Bei einem Gerät steht nur D0 = A als Hauptgerät darin. Die Regeln (Version, Widerrufe, Obergrenzen, ein
 * Geräteschlüssel gehört höchstens zu einem Konto) prüft devices.DeviceListRules.
 */
@Serializable
data class DeviceListBody(
    val format: Int,
    /** Öffentlicher Kontoschlüssel A (32 Byte). */
    val account: ByteArray,
    /** Höher ersetzt niedriger; gleiche Version mit anderem Inhalt gilt nicht. */
    val version: Long,
    /** Ausgestellt (Uhr des Hauptgeräts) – nur zur Information. */
    val issuedAt: Long,
    val devices: List<DeviceEntry>,
    /** Die letzten höchstens 32 widerrufenen Geräteschlüssel. */
    val revoked: List<ByteArray> = emptyList(),
)

@Serializable
data class DeviceEntry(
    /** Öffentlicher Geräteschlüssel (32 Byte, X25519). */
    val key: ByteArray,
    /** [DeviceKind]. */
    val kind: Int,
    /** Bitfeld, siehe [PRIMARY]. */
    val flags: Int = 0,
    /** Hinzugefügt (Uhr des Hauptgeräts). */
    val addedAt: Long,
    /**
     * Zustimmung des Geräts selbst: XEdDSA(D privat, "MeshUp-device/1" ‖ A), siehe [DeviceListCodec.proof].
     * Pflicht für jedes Gerät außer A selbst – so kann kein Konto fremde Geräteschlüssel als seine
     * ausgeben und deren Nachrichten auf sich umleiten. Erzeugt beim Koppeln (Phase 2).
     */
    val proof: ByteArray? = null,
) {
    val primary: Boolean get() = flags and PRIMARY != 0

    companion object {
        /** Hauptgerät: hält den Kontoschlüssel und ändert die Liste. Genau eins je Liste. */
        const val PRIMARY = 1
    }
}

/** Art eines Geräts – für die Obergrenzen und die Anzeige „Geräte: 1 Handy“. Unbekannte zählen wie Handys. */
object DeviceKind {
    const val PHONE = 1
    const val TABLET = 2
    const val DESKTOP = 3
}

/** So wandert die Liste durchs Netz: der Body genau so, wie er signiert wurde, und die Signatur. */
@Serializable
data class SignedDeviceList(
    @ByteString val body: ByteArray,
    @ByteString val sig: ByteArray,
)

object DeviceListCodec {
    const val FORMAT = 1

    /** Mehr nimmt niemand an (6 Geräte und 32 Widerrufe brauchen keine 3 KB). */
    const val MAX_BODY_BYTES = 8 * 1024

    private val SIGNATURE_LABEL = "MeshUp-devices/1".toByteArray(Charsets.UTF_8)
    private val PROOF_LABEL = "MeshUp-device/1".toByteArray(Charsets.UTF_8)

    /** Kanonisch: alle Felder (auch Standardwerte), Längen vorab, jedes ByteArray als Byte-String. */
    val cbor = Cbor {
        encodeDefaults = true
        useDefiniteLengthEncoding = true
        alwaysUseByteString = true
        ignoreUnknownKeys = true
    }

    /** Kanonische Bytes: Geräte und Widerrufe nach Schlüssel sortiert, dann kodiert. */
    fun encodeBody(body: DeviceListBody): ByteArray =
        cbor.encodeToByteArray(DeviceListBody.serializer(), canonical(body))

    fun canonical(body: DeviceListBody): DeviceListBody = body.copy(
        devices = body.devices.sortedWith { a, b -> compareBytes(a.key, b.key) },
        revoked = body.revoked.sortedWith(::compareBytes),
    )

    /** null bei kaputten oder zu großen Daten. Erst nach [verifySignature] aufrufen. */
    fun decodeBody(bytes: ByteArray): DeviceListBody? {
        if (bytes.isEmpty() || bytes.size > MAX_BODY_BYTES) return null
        return runCatching { cbor.decodeFromByteArray(DeviceListBody.serializer(), bytes) }.getOrNull()
    }

    /** Signiert [body] mit dem privaten Kontoschlüssel (das Konto in [body] muss dazu passen). */
    fun sign(accountPrivateKey: ByteArray, body: DeviceListBody): SignedDeviceList {
        val bytes = encodeBody(body)
        return SignedDeviceList(bytes, XEdDSA.sign(accountPrivateKey, SIGNATURE_LABEL + bytes))
    }

    /** Signatur von Konto [account] über genau diese Body-Bytes? */
    fun verifySignature(account: ByteArray, signed: SignedDeviceList): Boolean =
        signed.body.size in 1..MAX_BODY_BYTES && signed.sig.size == XEdDSA.SIGNATURE_SIZE &&
            XEdDSA.verify(account, SIGNATURE_LABEL + signed.body, signed.sig)

    /** Zustimmung von Gerät [devicePrivateKey], zu Konto [account] zu gehören (siehe [DeviceEntry.proof]). */
    fun proof(devicePrivateKey: ByteArray, account: ByteArray): ByteArray =
        XEdDSA.sign(devicePrivateKey, PROOF_LABEL + account)

    fun verifyProof(device: ByteArray, account: ByteArray, proof: ByteArray?): Boolean =
        proof != null && proof.size == XEdDSA.SIGNATURE_SIZE && XEdDSA.verify(device, PROOF_LABEL + account, proof)

    /** Für die Verbindung (FrameType.DEVICES). */
    fun encode(signed: SignedDeviceList): ByteArray = cbor.encodeToByteArray(SignedDeviceList.serializer(), signed)

    fun decode(bytes: ByteArray): SignedDeviceList? {
        if (bytes.isEmpty() || bytes.size > MAX_BODY_BYTES + 256) return null
        return runCatching { cbor.decodeFromByteArray(SignedDeviceList.serializer(), bytes) }.getOrNull()
    }

    /** Vorzeichenlos, Byte für Byte – die Ordnung der Schlüssel im kanonischen Body. */
    fun compareBytes(a: ByteArray, b: ByteArray): Int {
        for (i in 0 until minOf(a.size, b.size)) {
            val d = (a[i].toInt() and 0xff) - (b[i].toInt() and 0xff)
            if (d != 0) return d
        }
        return a.size - b.size
    }
}
