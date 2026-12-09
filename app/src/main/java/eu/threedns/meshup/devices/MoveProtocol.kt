package eu.threedns.meshup.devices

import eu.threedns.meshup.crypto.Crypto
import java.nio.ByteBuffer

/**
 * Konto umziehen: das ganze Konto vom alten Handy (A, Hauptgerät) direkt auf ein neues (N, frisch installiert) – über WLAN,
 * einen Hotspot des neuen Handys oder Bluetooth. Danach läuft das Konto auf N, und A löscht seine Kontodaten wie bei einer
 * Neuinstallation. Inhalt ist ein gewöhnliches Backup (backup.AccountBackup, mit Kontoschlüssel), verschlüsselt an den
 * Geräteschlüssel von N; N stellt es wie ein Backup wieder her (Neustart, backup.AccountBackup.applyPending) und signiert
 * als neues Hauptgerät eine neue Geräteliste.
 *
 * Läuft wie die Kopplung ([PairProtocol]) über eine gewöhnliche Mesh-Verbindung (Noise_XX mit den Geräteschlüsseln) in
 * FrameType.PAIR und PAIR_DATA; die Übertragung (OFFER, ACCEPT, ACK, CANCEL, Datenstücke, Prüfsummen je Block) ist dieselbe.
 * Ältere Versionen ignorieren die eigenen Typen.
 *
 * **Ausweisen** – N zeigt beides:
 * - QR-Code ([MoveCode]) mit Schlüssel von N und Geheimnis s: A kennt N damit sicher (Noise prüft den Schlüssel), und A
 *   beweist mit `mac = HMAC(s, „MeshUp-move/1“ ‖ A ‖ N)`, den Code gesehen zu haben.
 * - Zahl (ohne Kamera): A fragt die Geräte in der Nähe (PROBE), wartende neue Handys melden sich (HERE). Nach der Wahl würfeln
 *   beide je eine Zufallszahl, A legt sich vorher fest (commit): Daraus entsteht auf beiden Seiten dieselbe sechsstellige Zahl
 *   ([number]); N zeigt sie, man tippt sie an A ein. Ein Gerät dazwischen hätte auf beiden Strecken verschiedene Zahlen und
 *   könnte die eigene nicht passend wählen (Festlegung vor dem Zufall der Gegenseite) – Trefferchance 1 : 1 000 000 je Versuch.
 *
 * Ablauf (A = altes Handy, N = neues):
 * ```
 * A → *  PROBE                 (nur Weg per Zahl) – N → A  HERE: Gerätename, Art
 * A → N  HELLO   QR: mac · Zahl: commit = H(„MeshUp-move-commit/1“ ‖ A ‖ N ‖ nA) · erneut verbunden: nichts davon;
 *                dazu Kontoname
 * N → A  NONCE   nN                         (Zahl)
 * A → N  REVEAL  nA – N prüft commit, beide zeigen bzw. erwarten die Zahl
 * A → N  VERIFIED   die eingetippte Zahl passt (Zahl)
 * N → A  INFO    Gerätename, Art, Teilstand eines unterbrochenen Versuchs (sid, size)
 *        A fragt „Konto auf … umziehen?“ samt Auswahl (Medien, Videos), mit Bildschirmsperre; ab jetzt nimmt A keine
 *        Nachrichten mehr an (sie bleiben beim Mesh-Node und den Absendern und gehen später an N) und baut die Datei
 * A → N  OFFER   Größe, Schnappschuss, Prüfsummen je Block, Auswahl (media: [MEDIA], [VIDEOS])
 * N → A  ACCEPT  nach Rückfrage „Konto … übernehmen?“ – ab hier senden
 * A → N  PAIR_DATA …   N → A  ACK
 * N → A  STAGED  entschlüsselt und vorbereitet (noch nichts ersetzt; Konto passt zu A)
 *        A hält fest: Umzug geschehen – beim nächsten Start werden die Kontodaten gelöscht (devices.AccountReset)
 * A → N  DONE    N startet neu und läuft mit dem Konto
 * ```
 * CANCEL bricht in jedem Schritt ab ([PairProtocol.Reason], dazu [WRONG_NUMBER], [BUSY], [OTHER_ACCOUNT]).
 *
 * **Festhalten:** A legt sich erst mit STAGED fest, N startet nach STAGED auf jeden Fall neu (DONE, Funkstille oder
 * Verbindung weg – nur nicht nach CANCEL): Hat A sich festgelegt, darf das Konto auf N nicht fehlen. Kommt STAGED bei A nie an,
 * fragt A nach, ob das Konto auf N läuft; liefen doch beide weiter, erkennt A an der neuen Liste von N, dass es ersetzt ist
 * (Mehrgeräte Phase 8, Risiko R8).
 *
 * **Unterbrechen:** Reißt die Verbindung beim Übertragen ab, verbindet A von selbst neu (HELLO ohne Beweis – N kennt A schon am
 * Schlüssel) und setzt hinter dem letzten geprüften Block fort; A nimmt so lange weiter keine Nachrichten an. Abbrechen
 * löscht beide Seiten; A arbeitet dann normal weiter und holt, was inzwischen liegen blieb.
 */
object MoveProtocol {
    private val MAC_LABEL = "MeshUp-move/1".toByteArray(Charsets.UTF_8)
    private val COMMIT_LABEL = "MeshUp-move-commit/1".toByteArray(Charsets.UTF_8)
    private val NUMBER_LABEL = "MeshUp-move-number/1".toByteArray(Charsets.UTF_8)

    object Type {
        const val PROBE = 40
        const val HERE = 41
        const val HELLO = 42
        const val NONCE = 43
        const val REVEAL = 44
        const val VERIFIED = 45
        const val INFO = 46
        const val STAGED = 47
        const val DONE = 48

        /** Gehört zum Umzug (eigene Typen; OFFER, ACCEPT, ACK und CANCEL teilt er mit der Kopplung). */
        fun isMove(t: Int): Boolean = t in PROBE..DONE
    }

    /** Eingetippte Zahl passt nicht (auch nach Wiederholen). */
    const val WRONG_NUMBER = 30

    /** Das neue Handy spricht schon mit einem anderen Gerät. */
    const val BUSY = 31

    /** Die Datei gehört nicht zum Konto, mit dem verbunden wurde. */
    const val OTHER_ACCOUNT = 32

    /** OFFER.media: Fotos, Sprachnachrichten und Dateien bzw. Videos dabei. */
    const val MEDIA = 1
    const val VIDEOS = 2

    /** Größte Datei, die N annimmt – so viel passt in die Prüfsummen ([PairBlocks], höchstens 512 Blöcke à 64 MiB). */
    const val MAX_SIZE = 32L * 1024 * 1024 * 1024

    const val NONCE_SIZE = 32
    const val DIGITS = 6

    /** So oft darf man die Zahl am alten Handy neu eintippen, dann beginnt es von vorn. */
    const val NUMBER_TRIES = 3

    fun mac(secret: ByteArray, account: ByteArray, device: ByteArray): ByteArray = Crypto.hmacSha256(secret, MAC_LABEL, account, device)

    fun verifyMac(secret: ByteArray, account: ByteArray, device: ByteArray, mac: ByteArray?): Boolean =
        mac != null && Crypto.constantTimeEquals(mac(secret, account, device), mac)

    /** Festlegung von A auf seine Zufallszahl [nonce], bevor es die von N kennt. */
    fun commit(account: ByteArray, device: ByteArray, nonce: ByteArray): ByteArray = Crypto.sha256(COMMIT_LABEL, account, device, nonce)

    fun verifyCommit(account: ByteArray, device: ByteArray, nonce: ByteArray?, commit: ByteArray?): Boolean =
        nonce != null && commit != null && nonce.size == NONCE_SIZE && Crypto.constantTimeEquals(commit(account, device, nonce), commit)

    /** Die sechsstellige Zahl, die N zeigt und A erwartet – gebunden an beide Schlüssel und beide Zufallszahlen. */
    fun number(account: ByteArray, device: ByteArray, accountNonce: ByteArray, deviceNonce: ByteArray): String {
        val digest = Crypto.hmacSha256(NUMBER_LABEL, account, device, accountNonce, deviceNonce)
        // 40 Bit gleichmäßig genug für 10⁶ (Abweichung < 10⁻⁶).
        val value = ByteBuffer.wrap(ByteArray(3) + digest.copyOfRange(0, 5)).long % 1_000_000
        return value.toString().padStart(DIGITS, '0')
    }

    /** Eingetippt (Leerzeichen und Striche erlaubt) gleich [expected]? */
    fun matches(typed: String, expected: String): Boolean {
        val digits = typed.filter { it.isDigit() }
        return digits.length == DIGITS && Crypto.constantTimeEquals(digits.toByteArray(), expected.toByteArray())
    }

    /** OFFER.media aus der Auswahl. */
    fun wire(media: Boolean, videos: Boolean): Int = (if (media) MEDIA else 0) or (if (media && videos) VIDEOS else 0)
}
