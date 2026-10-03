@file:Suppress("ArrayInDataClass")

package eu.threedns.meshup.devices

import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.mesh.protocol.SignedDeviceList
import kotlinx.serialization.Serializable
import kotlinx.serialization.cbor.ByteString
import kotlinx.serialization.cbor.Cbor
import java.nio.ByteBuffer

/**
 * Kopplung eines neuen Geräts mit einem bestehenden Konto (Mehrgeräte Phase 2). Läuft über eine gewöhnliche
 * Mesh-Verbindung (Noise_XX mit den Geräteschlüsseln, über WLAN, Bluetooth oder den Mesh-Node) in zwei Frame-Typen:
 * FrameType.PAIR mit einer [PairMessage] (CBOR) und FrameType.PAIR_DATA mit einem Stück der Kopplungsdatei
 * (`u64 Offset | Bytes`). Ältere Versionen ignorieren beide.
 *
 * Ablauf (H = Hauptgerät, das den QR-Code [PairCode] gescannt hat; N = neues Gerät):
 * ```
 * H → N  HELLO   mac = HMAC(s, „MeshUp-pair/1“ ‖ A ‖ H ‖ N), Kontoname, aktuelle Geräteliste
 *        N prüft: Liste von A signiert, H ist ihr Hauptgerät, mac passt (nur wer den Code hat, kennt s)
 * N → H  INFO    Gerätename, Art, proof = XEdDSA(N privat, „MeshUp-device/1“ ‖ A)
 *        H prüft proof und ob das Gerät hinein darf (Obergrenze, nie widerrufen); fragt „Gerät … hinzufügen?“
 *        (mit App-Sperre erst Fingerabdruck/PIN) und baut die Kopplungsdatei (verschlüsselt an N, ohne Kontoschlüssel)
 * H → N  OFFER   Größe der Datei – N fragt „Mit Konto … verknüpfen?“
 * N → H  ACCEPT
 * H → N  PAIR_DATA …   N → H  ACK (empfangen bis; bei Lücke ab dort neu)
 * N → H  STAGED  Datei entschlüsselt und vorbereitet (noch nichts ersetzt)
 *        H signiert die neue Liste mit N und dessen proof (steht N schon darin: dieselbe Liste)
 * H → N  LIST    N prüft: von A signiert, nennt N; bereitet den Wechsel zum Zweitgerät vor
 * N → H  DONE    N startet neu und läuft ab jetzt mit seinem Geräteschlüssel als Zweitgerät von A
 * ```
 * CANCEL bricht in jedem Schritt ab, mit Grund ([Reason]). Die Liste ändert sich erst nach STAGED: Ein Abbruch
 * vorher verbraucht den Schlüssel nicht – der nächste Versuch geht mit demselben Code. Das Geheimnis wandert nie
 * selbst über die Leitung; der mac bindet es an beide Schlüssel der Verbindung, ein Dritter dazwischen könnte ihn nicht
 * weiterverwenden (er müsste sich gegenüber H als N ausweisen).
 */
object PairProtocol {
    private val MAC_LABEL = "MeshUp-pair/1".toByteArray(Charsets.UTF_8)

    /** Klartext je PAIR_DATA-Frame – passt in ein Noise-Stück der Verbindung. */
    const val DATA_CHUNK = 32 * 1024

    /** So viele Stücke dürfen unbestätigt unterwegs sein. */
    const val WINDOW = 16

    /** N bestätigt nach so vielen Stücken (und am Ende). */
    const val ACK_EVERY = 4

    /** Größte Kopplungsdatei, die N annimmt. */
    const val MAX_SIZE = 4L * 1024 * 1024 * 1024

    object Type {
        const val HELLO = 1
        const val INFO = 2
        const val OFFER = 3
        const val ACCEPT = 4
        const val ACK = 5
        const val STAGED = 6
        const val LIST = 7
        const val DONE = 8
        const val CANCEL = 9
    }

    /** Gründe für CANCEL – und für Fehler, die nur eine Seite bemerkt. */
    object Reason {
        /** Nutzer hat abgelehnt. */
        const val DECLINED = 1

        /** Das bestehende Gerät ist ein Zweitgerät – nur das Hauptgerät kann Geräte hinzufügen. */
        const val NOT_PRIMARY = 2

        /** Schon 4 Handys/Tablets (bzw. 2 Computer). */
        const val LIMIT = 3

        /** Dieser Geräteschlüssel wurde schon einmal entfernt – neu koppeln geht nur mit frischem Schlüssel. */
        const val REVOKED = 4

        /** Der Schlüssel gehört schon zu einem anderen Konto. */
        const val FOREIGN = 5

        /** Zustimmung (proof) des neuen Geräts fehlt oder passt nicht. */
        const val BAD_PROOF = 6
        const val FAILED = 7
        const val TIMEOUT = 8
        const val DISCONNECTED = 9

        /** Daten einer neueren App-Version – erst aktualisieren. */
        const val NEWER_VERSION = 10
        const val NO_SPACE = 11

        /** Die neue Liste nennt das Gerät nicht oder ist nicht vom Konto signiert. */
        const val BAD_LIST = 12

        /** Abgebrochen (Seite verlassen, Abbrechen gedrückt). */
        const val CANCELLED = 13

        /** ACK: Lücke im Datenstrom, bitte ab hier neu senden. */
        const val GAP = 100
    }

    val cbor = Cbor { ignoreUnknownKeys = true }

    /** Beweis, den Code gescannt zu haben: an Konto [account], Hauptgerät [primary] und neues Gerät [device] gebunden. */
    fun mac(secret: ByteArray, account: ByteArray, primary: ByteArray, device: ByteArray): ByteArray =
        Crypto.hmacSha256(secret, MAC_LABEL, account, primary, device)

    fun verifyMac(secret: ByteArray, account: ByteArray, primary: ByteArray, device: ByteArray, mac: ByteArray?): Boolean =
        mac != null && Crypto.constantTimeEquals(mac(secret, account, primary, device), mac)

    fun encode(message: PairMessage): ByteArray = cbor.encodeToByteArray(PairMessage.serializer(), message)

    fun decode(bytes: ByteArray): PairMessage? =
        if (bytes.isEmpty() || bytes.size > MAX_MESSAGE) null else runCatching { cbor.decodeFromByteArray(PairMessage.serializer(), bytes) }.getOrNull()

    /** PAIR_DATA: `u64 Offset | Bytes`. */
    fun dataFrame(offset: Long, bytes: ByteArray, length: Int): ByteArray =
        ByteBuffer.allocate(8 + length).putLong(offset).put(bytes, 0, length).array()

    fun parseData(body: ByteArray): Pair<Long, ByteArray>? {
        if (body.size < 8 || body.size > 8 + DATA_CHUNK) return null
        val offset = ByteBuffer.wrap(body, 0, 8).long
        return if (offset < 0) null else offset to body.copyOfRange(8, body.size)
    }

    private const val MAX_MESSAGE = 32 * 1024
}

/** Eine Steuernachricht der Kopplung; welche Felder gelten, hängt von [t] ab (siehe [PairProtocol]). */
@Serializable
data class PairMessage(
    /** [PairProtocol.Type]. */
    val t: Int,
    /** HELLO: Beweis des Geheimnisses. */
    @ByteString val mac: ByteArray? = null,
    /** HELLO: Name des Kontos (Profil). INFO: Name des neuen Geräts. */
    val name: String? = null,
    /** INFO: Art des neuen Geräts (mesh.protocol.DeviceKind). */
    val kind: Int = 0,
    /** INFO: Zustimmung des neuen Geräts, zum Konto zu gehören. */
    @ByteString val proof: ByteArray? = null,
    /** HELLO: aktuelle Geräteliste des Kontos. LIST: die neue mit dem Gerät. */
    @ByteString val listBody: ByteArray? = null,
    @ByteString val listSig: ByteArray? = null,
    /** OFFER: Größe der Datei. ACK: empfangen bis hierher. */
    val size: Long = 0,
    /** CANCEL: [PairProtocol.Reason]. ACK: [PairProtocol.Reason.GAP] bei einer Lücke. */
    val reason: Int = 0,
    /** HELLO/INFO: App-Version (nur zur Anzeige und Fehlersuche). */
    val app: String? = null,
) {
    /** Die mitgeschickte Geräteliste, falls vorhanden. */
    fun list(): SignedDeviceList? = if (listBody != null && listSig != null) SignedDeviceList(listBody, listSig) else null

    companion object {
        fun cancel(reason: Int) = PairMessage(PairProtocol.Type.CANCEL, reason = reason)
    }
}
