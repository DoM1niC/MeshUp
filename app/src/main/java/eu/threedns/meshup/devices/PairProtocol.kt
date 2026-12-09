@file:Suppress("ArrayInDataClass")

package eu.threedns.meshup.devices

import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.mesh.protocol.SignedDeviceList
import kotlinx.serialization.Serializable
import org.bouncycastle.crypto.digests.SHA256Digest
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
 * N → H  INFO    Gerätename, Art, proof = XEdDSA(N privat, „MeshUp-device/1“ ‖ A); dazu der Teilstand eines
 *                abgebrochenen Versuchs mit diesem Konto und Hauptgerät: Schnappschuss sid, size = schon da
 *        H prüft proof und ob das Gerät hinein darf (Obergrenze, nie widerrufen); fragt „Gerät … hinzufügen?“ samt
 *        Auswahl, was mitkommt (mit App-Sperre erst Fingerabdruck/PIN), und baut die Kopplungsdatei (verschlüsselt an N,
 *        ohne Kontoschlüssel) – oder nimmt die des abgebrochenen Versuchs, wenn N davon schon einen Teil hat
 * H → N  OFFER   Größe, Schnappschuss sid und Zeitpunkt at, SHA-256 je Block (hashes), Inhalt (media) –
 *                N fragt „Mit Konto … verknüpfen?“
 * N → H  ACCEPT  size = ab hier senden (0 oder das Ende der geprüften Blöcke eines Teilstands derselben sid)
 * H → N  PAIR_DATA …   N → H  ACK (empfangen bis; bei Lücke oder falschem Block ab dort neu)
 * N → H  STAGED  Datei entschlüsselt und vorbereitet (noch nichts ersetzt)
 *        H signiert die neue Liste mit N und dessen proof (steht N schon darin: dieselbe Liste)
 * H → N  LIST    N prüft: von A signiert, nennt N; bereitet den Wechsel zum Zweitgerät vor
 * N → H  DONE    N startet neu und läuft ab jetzt mit seinem Geräteschlüssel als Zweitgerät von A
 * ```
 * CANCEL bricht in jedem Schritt ab, mit Grund ([Reason]). Die Liste ändert sich erst nach STAGED: Ein Abbruch
 * vorher verbraucht den Schlüssel nicht – der nächste Versuch geht mit demselben Code. Das Geheimnis wandert nie
 * selbst über die Leitung; der mac bindet es an beide Schlüssel der Verbindung, ein Dritter dazwischen könnte ihn nicht
 * weiterverwenden (er müsste sich gegenüber H als N ausweisen).
 *
 * **Was mitkommt** (Phase 5a, Entscheidung 8): Texte und Vorschaubilder, auf Wunsch auch Fotos und Sprachnachrichten in
 * voller Größe – das nur über WLAN oder Bluetooth: Über einen Tunnel des Mesh-Nodes kommen nur Texte und Vorschauen,
 * und eine Datei mit Fotos geht dort nicht weiter ([Reason.RELAY_ONLY]). Videos und Dateien kommen nie mit; das neue
 * Gerät lädt sie wie jede P2P-Datei von einem direkt verbundenen Gerät, das sie hat (files.FileTransfers).
 *
 * **Fortsetzen nach Abbruch** (Phase 5a): Bricht die Übertragung ab (Verbindung weg, App beendet, nur noch Mesh-Node,
 * [Reason.resumable]), behält H die Datei und N den empfangenen Teil – nur vollständige Blöcke, deren SHA-256 zu OFFER
 * passt ([PairBlocks]). Der nächste Versuch nennt in INFO den Schnappschuss; hat H ihn noch, setzt ACCEPT hinter dem
 * letzten geprüften Block fort, mit demselben Schnappschuss. Was am Hauptgerät seit dem Schnappschuss dazukam, holt
 * später der Abgleich ab dem Zeitpunkt at (Phase 5b). Neu begonnen wird, wenn der Schnappschuss älter als
 * [RESUME_MAX_AGE_MS] ist, der Nutzer etwas anderes mitnehmen will oder eine Seite ihren Teil nicht mehr hat; ein
 * gewolltes Abbrechen ([Reason.CANCELLED]) löscht beide Seiten.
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

    /** Prüfsummen: Blöcke von mindestens 1 MiB, große Dateien größere – höchstens [MAX_BLOCKS] (OFFER bleibt klein). */
    const val MIN_BLOCK = 1024 * 1024
    const val MAX_BLOCKS = 512

    /** Kennung eines Schnappschusses (OFFER.sid). */
    const val SNAPSHOT_SIZE = 16

    /** Nachladen: höchstens so viele Nachrichten je FETCH (eine Runde; die Nachricht bleibt klein). */
    const val FETCH_MAX = 100

    /**
     * So lange setzt ein neuer Versuch einen abgebrochenen fort; danach beginnt er mit frischem Schnappschuss (sonst
     * fehlte auf dem neuen Gerät zu lange, was seither am Hauptgerät geschah, und die Datei belegte Platz).
     */
    const val RESUME_MAX_AGE_MS = 48L * 60 * 60 * 1000

    /** Blockgröße für eine Datei von [size] Byte: ein Vielfaches von [DATA_CHUNK], mindestens [MIN_BLOCK]. */
    fun blockSize(size: Long): Int {
        val perBlock = (size + MAX_BLOCKS - 1) / MAX_BLOCKS
        val rounded = (perBlock + DATA_CHUNK - 1) / DATA_CHUNK * DATA_CHUNK
        return maxOf(MIN_BLOCK.toLong(), rounded).toInt()
    }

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

        /**
         * Nachladen (Phase 5a): Ein eigenes Gerät bittet um Fotos und Sprachnachrichten in voller Größe zu den Nachrichten
         * [PairMessage.ids]. Antwort OFFER (dann wie beim Koppeln: ACCEPT, Daten, am Ende DONE vom Anfragenden) oder
         * gleich DONE, wenn nichts davon da ist.
         */
        const val FETCH = 10

        /**
         * Hauptgerät übertragen (Phase 8, Ablauf in [HandoverPrimary]): H = bisheriges Hauptgerät, N = Zweitgerät, das
         * Hauptgerät wird. Nur über WLAN oder Bluetooth, alle Nachrichten mit der Kennung des Versuchs ([PairMessage.sid]).
         * ```
         * H → N  HANDOVER_OFFER   aktuelle Liste (N prüft: von A signiert, H ist ihr Hauptgerät, N steht darin)
         * N → H  HANDOVER_ACCEPT  nach Rückfrage auf N
         *        H erzeugt einen frischen Geräteschlüssel D′, signiert die neue Liste (A = Hauptgerät auf N, D′ Zweitgerät,
         *        N's bisheriger Schlüssel widerrufen) und hält fest: PENDING
         * H → N  HANDOVER_KEY     key = privater Kontoschlüssel, neue Liste, extra (Verzeichnis, Namen, Push von H)
         * N → H  HANDOVER_STAGED  N hat A und die Liste sicher abgelegt (push = Push-Adresse von N)
         *        H hält fest: COMMITTED – ab hier ist N Hauptgerät; H startet als Zweitgerät mit D′ neu
         * H → N  HANDOVER_DONE    N startet mit A neu
         * ```
         * Reißt die Verbindung nach KEY ab, klärt das nächste Verbinden den Stand: HANDOVER_QUERY (von H: „hast du die
         * Kopie?“, von N: „ich habe sie“), Antwort STAGED, DONE oder HANDOVER_ABORT (verwerfen bzw. „nichts hier“). Siehe
         * [Handover.oldReply] und [Handover.newReply].
         */
        const val HANDOVER_OFFER = 20
        const val HANDOVER_ACCEPT = 21
        const val HANDOVER_KEY = 22
        const val HANDOVER_STAGED = 23
        const val HANDOVER_DONE = 24
        const val HANDOVER_ABORT = 25
        const val HANDOVER_QUERY = 26

        /** Gehört zur Übertragung des Hauptgeräts. */
        fun isHandover(t: Int): Boolean = t in HANDOVER_OFFER..HANDOVER_QUERY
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

        /** Abgebrochen (Abbrechen gedrückt): Beide Seiten löschen ihren Teil, ein neuer Versuch beginnt von vorn. */
        const val CANCELLED = 13

        /** Nur noch über den Mesh-Node verbunden: Fotos in voller Größe gehen nur über WLAN oder Bluetooth. */
        const val RELAY_ONLY = 14

        /** Unterbrochen (Seite verlassen): Beide Seiten behalten ihren Teil für einen neuen Versuch. */
        const val PAUSED = 15

        /** ACK: Lücke im Datenstrom oder falscher Block, bitte ab hier neu senden. */
        const val GAP = 100

        /** Nach diesen Gründen setzt ein neuer Versuch fort, statt neu zu beginnen (beide Seiten behalten ihren Teil). */
        fun resumable(reason: Int): Boolean = reason == DISCONNECTED || reason == TIMEOUT || reason == RELAY_ONLY || reason == PAUSED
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
    /**
     * OFFER: Größe der Datei. ACK: empfangen bis hierher. INFO: so viel hat das neue Gerät von Schnappschuss [sid] schon
     * (ungefähr, zur Anzeige). ACCEPT: ab hier senden (Ende der geprüften Blöcke).
     */
    val size: Long = 0,
    /** CANCEL: [PairProtocol.Reason]. ACK: [PairProtocol.Reason.GAP] bei einer Lücke. */
    val reason: Int = 0,
    /** HELLO/INFO: App-Version (nur zur Anzeige und Fehlersuche). */
    val app: String? = null,
    /** OFFER: Kennung des Schnappschusses ([PairProtocol.SNAPSHOT_SIZE] Byte). INFO: die des Teilstands. */
    @ByteString val sid: ByteArray? = null,
    /** OFFER: Zeitpunkt des Schnappschusses (ms) – was danach kam, holt der Abgleich (Phase 5b). */
    val at: Long = 0,
    /** OFFER: Blockgröße der Prüfsummen. */
    val block: Int = 0,
    /** OFFER: SHA-256 je Block, aneinandergehängt ([PairBlocks]). */
    @ByteString val hashes: ByteArray? = null,
    /** OFFER: was mitkommt ([PairContent.wire]). */
    val media: Int = 0,
    /** FETCH: Nachrichten, deren Fotos bzw. Sprachnachrichten in voller Größe fehlen (höchstens [PairProtocol.FETCH_MAX]). */
    val ids: List<String>? = null,
    /** HANDOVER_KEY: privater Kontoschlüssel A (32 Byte) – nur über die verschlüsselte, direkte Verbindung. */
    @ByteString val key: ByteArray? = null,
    /** HANDOVER_KEY: Push-Adresse des bisherigen Hauptgeräts. HANDOVER_STAGED: die des neuen. */
    val push: String? = null,
    /** HANDOVER_KEY: was mit dem Hauptgerät wechselt ([HandoverExtras] als JSON). */
    val extra: String? = null,
    /** Konto umziehen ([MoveProtocol]): NONCE bzw. REVEAL – Zufallszahl der Seite. */
    @ByteString val nonce: ByteArray? = null,
    /** Konto umziehen, HELLO auf dem Weg per Zahl: Festlegung von A auf seine Zufallszahl. */
    @ByteString val commit: ByteArray? = null,
) {
    /** Die mitgeschickte Geräteliste, falls vorhanden. */
    fun list(): SignedDeviceList? = if (listBody != null && listSig != null) SignedDeviceList(listBody, listSig) else null

    companion object {
        fun cancel(reason: Int) = PairMessage(PairProtocol.Type.CANCEL, reason = reason)
    }
}

/**
 * Prüfsummen einer Kopplungsdatei je Block (Phase 5a): SHA-256 über jeden Block von [blockSize] Byte, der letzte kürzer.
 * Das neue Gerät prüft jeden Block, sobald er vollständig ist, und zählt nur geprüfte: So übersteht der Teilstand
 * Abbrüche und Neustarts, und ein falscher Block wird ab seinem Anfang neu geholt.
 */
class PairBlocks private constructor(val size: Long, val blockSize: Int, val hashes: ByteArray) {
    val count: Int = blockCount(size, blockSize)

    fun start(index: Int): Long = index.toLong() * blockSize

    fun end(index: Int): Long = minOf(size, start(index) + blockSize)

    fun indexOf(offset: Long): Int = (offset / blockSize).toInt()

    fun matches(index: Int, digest: ByteArray): Boolean =
        index in 0 until count && Crypto.constantTimeEquals(hashes.copyOfRange(index * HASH, index * HASH + HASH), digest)

    /** Kennzeichen genau dieser Datei – ein Teilstand gehört nur zu derselben. */
    fun fingerprint(): ByteArray = Crypto.sha256(hashes)

    /**
     * Wie viel von einem Teilstand ([length] Byte, gelesen über [read]) taugt: die Blöcke von vorn bis vor den ersten
     * unvollständigen oder falschen.
     */
    fun verifiedPrefix(length: Long, read: (offset: Long, buffer: ByteArray, count: Int) -> Int): Long {
        val buffer = ByteArray(BUFFER)
        val digest = SHA256Digest()
        val out = ByteArray(HASH)
        var index = 0
        while (index < count && end(index) <= length) {
            var pos = start(index)
            while (pos < end(index)) {
                val n = read(pos, buffer, minOf(buffer.size.toLong(), end(index) - pos).toInt())
                if (n <= 0) return start(index)
                digest.update(buffer, 0, n)
                pos += n
            }
            digest.doFinal(out, 0)
            if (!matches(index, out)) return start(index)
            index++
        }
        return if (index == count) size else start(index)
    }

    companion object {
        const val HASH = 32
        private const val BUFFER = 64 * 1024
        private const val MAX_BLOCK = 64 * 1024 * 1024

        fun blockCount(size: Long, blockSize: Int): Int = ((size + blockSize - 1) / blockSize).toInt()

        /** Prüfsummen einer Datei von [size] Byte, gelesen über [read]. */
        fun of(size: Long, blockSize: Int = PairProtocol.blockSize(size), read: (offset: Long, buffer: ByteArray, count: Int) -> Int): PairBlocks {
            require(size > 0 && blockSize > 0)
            val count = blockCount(size, blockSize)
            val hashes = ByteArray(count * HASH)
            val buffer = ByteArray(BUFFER)
            val digest = SHA256Digest()
            for (index in 0 until count) {
                var pos = index.toLong() * blockSize
                val end = minOf(size, pos + blockSize)
                while (pos < end) {
                    val n = read(pos, buffer, minOf(buffer.size.toLong(), end - pos).toInt())
                    check(n > 0) { "Datei kürzer als $size Byte" }
                    digest.update(buffer, 0, n)
                    pos += n
                }
                digest.doFinal(hashes, index * HASH)
            }
            return PairBlocks(size, blockSize, hashes)
        }

        /** Aus OFFER – null, wenn die Angaben nicht zusammenpassen. */
        fun parse(size: Long, blockSize: Int, hashes: ByteArray?): PairBlocks? {
            if (hashes == null || size <= 0 || blockSize < PairProtocol.DATA_CHUNK || blockSize > MAX_BLOCK) return null
            val count = blockCount(size, blockSize)
            if (count > PairProtocol.MAX_BLOCKS || hashes.size != count * HASH) return null
            return PairBlocks(size, blockSize, hashes.copyOf())
        }
    }
}
