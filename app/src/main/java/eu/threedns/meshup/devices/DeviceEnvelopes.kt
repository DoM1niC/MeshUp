package eu.threedns.meshup.devices

import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.Payload

/** Mehrgeräte-Hülle: was beim Versiegeln an welches Gerät geht und wie der Empfänger es auspackt. */
object DeviceEnvelopes {
    /**
     * Inhalt [payload] (kodiert) für [targets]: ohne Mehrgeräte genau dieser Inhalt in einem Umschlag an das Konto –
     * dieselben Bytes wie vor den Mehrgeräten –, sonst für jedes Gerät die Hülle mit der Listenversion.
     */
    fun plan(targets: DeliveryTargets, payload: ByteArray): List<Pair<String, ByteArray>> {
        if (targets.single) return listOf(targets.account to payload)
        val hull = Codec.encodePayload(Payload.MultiDevice(targets.listVersion, payload))
        return targets.keys.map { it to hull }
    }

    /**
     * Empfang: Hülle auspacken, sonst der Inhalt selbst. null = verwerfen – Inhalt der Hülle unlesbar (etwa ein
     * Typ einer späteren Version) oder wieder eine Hülle.
     */
    fun unwrap(decoded: Payload): Payload? {
        if (decoded !is Payload.MultiDevice) return decoded
        val inner = runCatching { Codec.decodePayload(decoded.inner) }.getOrNull() ?: return null
        return inner.takeIf { it !is Payload.MultiDevice }
    }
}
