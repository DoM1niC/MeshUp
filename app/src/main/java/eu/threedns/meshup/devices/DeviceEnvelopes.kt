package eu.threedns.meshup.devices

import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.Hello
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.mesh.protocol.SignedDeviceList

/** Mehrgeräte-Hüllen: was beim Versiegeln an welches Gerät geht und wie der Empfänger es auspackt. */
object DeviceEnvelopes {
    /**
     * Absender ist ein Zweitgerät: Version seiner Liste ([version]) und – bis der Empfänger sie bestätigt hat – die
     * Liste selbst ([list]) samt Push-Adresse dieses Geräts ([push], nur mit der Liste).
     */
    class Sender(val version: Long, val list: SignedDeviceList?, val push: String? = null)

    /**
     * Inhalt [payload] (kodiert) für [targets]: ohne Mehrgeräte genau dieser Inhalt in einem Umschlag an das Konto –
     * dieselben Bytes wie vor den Mehrgeräten –, sonst für jedes Gerät die Hülle mit der Listenversion. Von einem
     * Zweitgerät ([sender]) geht immer die Absender-Hülle [Payload.FromDevice], auch an Konten mit nur einem Gerät:
     * Ältere Versionen verwerfen sie, statt den Geräteschlüssel für einen neuen Kontakt zu halten. Beide Hüllen nennen
     * die Fähigkeiten dieser Version ([Hello.FEATURES]).
     */
    fun plan(targets: DeliveryTargets, payload: ByteArray, sender: Sender? = null): List<Pair<String, ByteArray>> {
        if (sender != null) {
            val hull = Codec.encodePayload(
                Payload.FromDevice(
                    listVersion = if (targets.single) 0 else targets.listVersion,
                    inner = payload,
                    senderVersion = sender.version,
                    listBody = sender.list?.body,
                    listSig = sender.list?.sig,
                    push = sender.push.takeIf { sender.list != null },
                    features = Hello.FEATURES,
                ),
            )
            return targets.keys.map { it to hull }
        }
        if (targets.single) return listOf(targets.account to payload)
        val hull = Codec.encodePayload(Payload.MultiDevice(targets.listVersion, payload, Hello.FEATURES))
        return targets.keys.map { it to hull }
    }

    /**
     * Empfang: Hülle auspacken, sonst der Inhalt selbst. null = verwerfen – Inhalt der Hülle unlesbar (etwa ein
     * Typ einer späteren Version) oder wieder eine Hülle.
     */
    fun unwrap(decoded: Payload): Payload? {
        val inner = when (decoded) {
            is Payload.MultiDevice -> decoded.inner
            is Payload.FromDevice -> decoded.inner
            else -> return decoded
        }
        val content = runCatching { Codec.decodePayload(inner) }.getOrNull() ?: return null
        return content.takeIf { it !is Payload.MultiDevice && it !is Payload.FromDevice }
    }

    /**
     * Innerer Inhalt eines Abgleichs bzw. einer Brücke (Payload.Own, Payload.Bridged): null = verwerfen – unlesbar,
     * wieder eine Hülle oder selbst ein Abgleich (verschachtelt wird nie).
     */
    fun innerOf(bytes: ByteArray): Payload? {
        val content = runCatching { Codec.decodePayload(bytes) }.getOrNull() ?: return null
        return content.takeIf {
            it !is Payload.MultiDevice && it !is Payload.FromDevice && it !is Payload.Own && it !is Payload.Bridged
        }
    }

    /**
     * Wem gehört der Inhalt von [senderDevice]? Bei einer Absender-Hülle erst die mitgeschickte Liste übernehmen, dann
     * zuordnen; lässt sich das Gerät keinem Konto zuordnen, null (verwerfen) – nie den Geräteschlüssel als eigenes Konto
     * behandeln. Ohne Hülle wie bisher: bekannte Geräte gehören ihrem Konto, alles andere ist es selbst.
     */
    suspend fun senderOf(lists: DeviceLists, senderDevice: String, decoded: Payload): String? {
        if (decoded !is Payload.FromDevice) return lists.accountOf(senderDevice)
        decoded.senderList()?.let { lists.receive(senderDevice, it) }
        val account = lists.accountOf(senderDevice)
        return account.takeIf { it != senderDevice }
    }
}
