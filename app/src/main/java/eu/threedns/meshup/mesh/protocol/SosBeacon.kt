@file:Suppress("ArrayInDataClass")

package eu.threedns.meshup.mesh.protocol

import eu.threedns.meshup.crypto.XEdDSA
import eu.threedns.meshup.crypto.toHex
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.Serializable
import java.nio.ByteBuffer

/**
 * Notruf an alle Geräte in der Nähe (FrameType.SOS, nur über WLAN und Bluetooth): wird von Gerät zu
 * Gerät weitergereicht – auch von Fremden –, damit er möglichst viele Menschen in der Umgebung
 * erreicht. Nur mit ausdrücklicher Erlaubnis des Absenders (sonst geht ein Notruf nur Ende-zu-Ende
 * an die Notfallkontakte, siehe [Payload.Sos]).
 *
 * [id] macht jeden Notruf eindeutig, [seq] zählt seine Updates (neuer Standort, beendet). Alles außer
 * [hops] ist mit dem Identitätsschlüssel [key] signiert (XEdDSA, siehe [signedBytes]): Niemand kann
 * Standort oder Text unterwegs ändern, einen fremden Notruf beenden oder in fremdem Namen
 * aktualisieren. Weiterleitende erhöhen [hops], bis [maxHops] erreicht ist; Doppeltes verwerfen sie
 * (siehe sos.SosFlood).
 */
@Serializable
data class SosBeacon(
    /** 16 Byte, zufällig. */
    val id: ByteArray,
    /** Öffentlicher X25519-Identitätsschlüssel der Person in Not (32 Byte). */
    val key: ByteArray,
    /** Name laut Absender; Kontakte sehen stattdessen ihren eigenen Namen für ihn. */
    val name: String = "",
    /** Beginn des Notrufs (Uhr des Absenders). */
    val startedAt: Long,
    val seq: Int = 0,
    /** Zeitpunkt dieses Stands (Uhr des Absenders). */
    val sentAt: Long,
    val lat: Double? = null,
    val lon: Double? = null,
    /** Genauigkeit in Metern, 0 = unbekannt. */
    val accuracy: Float = 0f,
    /** Wann der Standort gemessen wurde (Uhr des Absenders), 0 = unbekannt. */
    val locatedAt: Long = 0,
    /** Was passiert ist (optional). */
    val text: String? = null,
    /** Der Absender hat den Notruf beendet. */
    val ended: Boolean = false,
    /** So oft darf der Notruf weitergereicht werden (signiert). */
    val maxHops: Int = DEFAULT_MAX_HOPS,
    /** So oft wurde er schon weitergereicht (nicht signiert, wie bei Umschlägen). */
    val hops: Int = 0,
    /**
     * XEdDSA-Signatur über [signedBytes], 64 Byte. Steht immer in den Bytes, auch leer: Seit Kotlin 2.5 gilt ein leeres Array
     * sonst als Vorgabewert und fiele weg (KT-75702) – das Format auf der Leitung soll nicht vom Compiler abhängen.
     */
    @EncodeDefault(EncodeDefault.Mode.ALWAYS) val sig: ByteArray = ByteArray(0),
) {
    val idHex: String get() = id.toHex()

    val hasLocation: Boolean get() = lat != null && lon != null

    /** Was signiert wird: feste Reihenfolge, unabhängig von der CBOR-Kodierung. */
    fun signedBytes(): ByteArray {
        val nameBytes = name.toByteArray(Charsets.UTF_8)
        val textBytes = text?.toByteArray(Charsets.UTF_8) ?: ByteArray(0)
        val flags = (if (hasLocation) 1 else 0) or (if (ended) 2 else 0) or (if (text != null) 4 else 0)
        return ByteBuffer.allocate(LABEL.size + id.size + key.size + 8 + 4 + 8 + 1 + 8 + 8 + 4 + 8 + 1 + 2 + nameBytes.size + 2 + textBytes.size)
            .put(LABEL)
            .put(id)
            .put(key)
            .putLong(startedAt)
            .putInt(seq)
            .putLong(sentAt)
            .put(flags.toByte())
            .putDouble(lat ?: 0.0)
            .putDouble(lon ?: 0.0)
            .putFloat(accuracy)
            .putLong(locatedAt)
            .put(maxHops.coerceIn(0, 255).toByte())
            .putShort(nameBytes.size.toShort())
            .put(nameBytes)
            .putShort(textBytes.size.toShort())
            .put(textBytes)
            .array()
    }

    /** Mit dem eigenen privaten Schlüssel signiert ([key] muss dazu passen). */
    fun signed(privateKey: ByteArray): SosBeacon = copy(sig = XEdDSA.sign(privateKey, signedBytes()))

    /** Aufbau plausibel (Größen, Grenzen, Koordinaten)? Prüft nicht die Signatur. */
    fun isWellFormed(): Boolean =
        id.size == ID_SIZE && key.size == 32 && sig.size == XEdDSA.SIGNATURE_SIZE &&
            name.length <= MAX_NAME && (text?.length ?: 0) <= MAX_TEXT &&
            seq >= 0 && maxHops in 1..MAX_HOPS && hops in 0..255 &&
            (lat == null) == (lon == null) &&
            (lat == null || (lat.isFinite() && lat in -90.0..90.0)) &&
            (lon == null || (lon.isFinite() && lon in -180.0..180.0)) &&
            accuracy.isFinite() && accuracy >= 0f

    /** Signatur des Absenders gültig? */
    fun verify(): Boolean = sig.size == XEdDSA.SIGNATURE_SIZE && XEdDSA.verify(key, signedBytes(), sig)

    fun encode(): ByteArray = Codec.cbor.encodeToByteArray(serializer(), this)

    companion object {
        const val ID_SIZE = 16

        /** Standard: sechsmal weiterreichen – im Mesh aus Handys sind das grob ein paar hundert Meter bis wenige Kilometer. */
        const val DEFAULT_MAX_HOPS = 6

        /** Mehr nimmt niemand an, egal was der Absender verlangt. */
        const val MAX_HOPS = 8
        const val MAX_NAME = 64
        const val MAX_TEXT = 280

        /** Obergrenze für einen kodierten Notruf (Name und Text sind begrenzt). */
        const val MAX_BYTES = 2048

        private val LABEL = "MeshUp-sos/1".toByteArray(Charsets.UTF_8)

        /** null bei kaputten oder zu großen Daten. */
        fun decode(bytes: ByteArray): SosBeacon? {
            if (bytes.isEmpty() || bytes.size > MAX_BYTES) return null
            return runCatching { Codec.cbor.decodeFromByteArray(serializer(), bytes) }.getOrNull()
        }
    }
}
