import Foundation

/// Konto umziehen (devices/MoveProtocol.kt der App): das ganze Konto vom alten Handy (A, Hauptgerät) direkt auf ein neues (N,
/// frisch installiert) – über WLAN oder Bluetooth (die App auch über einen Hotspot des neuen Handys). Danach läuft das Konto auf
/// N, und A löscht seine Kontodaten wie bei einer Neuinstallation. Inhalt ist ein gewöhnliches Backup ([AccountBackup], mit
/// Kontoschlüssel), verschlüsselt an den Geräteschlüssel von N; N stellt es wie ein Backup wieder her.
///
/// Läuft wie die Kopplung ([PairProtocol]) über eine gewöhnliche Mesh-Verbindung in PAIR und PAIR_DATA; OFFER, ACCEPT, ACK,
/// CANCEL, Datenstücke und Prüfsummen je Block sind dieselben.
///
/// **Ausweisen** – N zeigt beides:
/// - QR-Code ([MoveCode]) mit Schlüssel von N und Geheimnis s: A beweist mit `mac = HMAC(s, „MeshUp-move/1“ ‖ A ‖ N)`, den Code
///   gesehen zu haben (Noise prüft den Schlüssel von N).
/// - Zahl (ohne Kamera): A fragt die Geräte in der Nähe (PROBE), wartende neue Handys melden sich (HERE). Beide würfeln je eine
///   Zufallszahl, A legt sich vorher fest (commit); daraus entsteht auf beiden Seiten dieselbe sechsstellige Zahl ([number]).
///
/// Ablauf (A = altes Handy, N = neues):
/// ```
/// A → *  PROBE                 (nur Weg per Zahl) – N → A  HERE: Gerätename, Art
/// A → N  HELLO   QR: mac · Zahl: commit = H(„MeshUp-move-commit/1“ ‖ A ‖ N ‖ nA) · erneut verbunden: nichts davon; Kontoname
/// N → A  NONCE   nN                         (Zahl)
/// A → N  REVEAL  nA – N prüft commit, beide zeigen bzw. erwarten die Zahl
/// A → N  VERIFIED   die eingetippte Zahl passt (Zahl)
/// N → A  INFO    Gerätename, Art, Teilstand eines unterbrochenen Versuchs (sid, size)
///        A fragt „Konto auf … umziehen?“; ab jetzt nimmt A keine Nachrichten mehr an und baut die Datei
/// A → N  OFFER   Größe, Schnappschuss, Prüfsummen je Block, Auswahl (media: [media], [videos])
/// N → A  ACCEPT  nach Rückfrage „Konto … übernehmen?“ – ab hier senden
/// A → N  PAIR_DATA …   N → A  ACK
/// N → A  STAGED  entschlüsselt und vorbereitet (noch nichts ersetzt; Konto passt zu A)
///        A hält fest: Umzug geschehen – die Kontodaten hier werden gelöscht
/// A → N  DONE    N startet neu und läuft mit dem Konto
/// ```
/// **Festhalten:** A legt sich erst mit STAGED fest, N startet nach STAGED auf jeden Fall mit dem Konto (DONE, Funkstille oder
/// Verbindung weg – nur nicht nach CANCEL).
public enum MoveProtocol {
    private static let macLabel = Data("MeshUp-move/1".utf8)
    private static let commitLabel = Data("MeshUp-move-commit/1".utf8)
    private static let numberLabel = Data("MeshUp-move-number/1".utf8)

    /// Nachrichtentypen des Umzugs (OFFER, ACCEPT, ACK und CANCEL teilt er mit der Kopplung).
    public enum Kind {
        public static let probe = 40
        public static let here = 41
        public static let hello = 42
        public static let nonce = 43
        public static let reveal = 44
        public static let verified = 45
        public static let info = 46
        public static let staged = 47
        public static let done = 48

        public static func isMove(_ t: Int) -> Bool { (probe...done).contains(t) }
    }

    /// Eingetippte Zahl passt nicht (auch nach Wiederholen).
    public static let wrongNumber = 30
    /// Das neue Handy spricht schon mit einem anderen Gerät.
    public static let busy = 31
    /// Die Datei gehört nicht zum Konto, mit dem verbunden wurde.
    public static let otherAccount = 32

    /// Eigene Gründe ab hier zeigt nur dieses Gerät (MoveManager.UNREACHABLE u. a. der App) – hinüber geht FAILED.
    public static let localReasons = 50
    /// Das neue Handy war über keinen Weg erreichbar.
    public static let unreachable = 50
    /// Hier läuft schon ein Umzug.
    public static let busyHere = 51
    /// Hier läuft gerade ein Backup.
    public static let backupRunning = 52
    /// Frühere Versionen: Das neue Handy ist ein Android-Handy und kann ein iPhone-Konto nicht übernehmen. Seit es die Umzugsdatei
    /// der App bekommt ([RoomArchive.writeMove]), lehnt das iPhone deswegen nicht mehr ab; der Wert bleibt reserviert.
    public static let androidTarget = 53

    static func wireReason(_ reason: Int) -> Int { reason >= localReasons ? PairProtocol.Reason.failed : reason }

    /// OFFER.media: Fotos, Sprachnachrichten und Dateien bzw. Videos dabei.
    public static let media = 1
    public static let videos = 2

    /// Größte Datei, die N annimmt – so viel passt in die Prüfsummen (höchstens 512 Blöcke à 64 MiB).
    public static let maxSize: Int64 = 32 * 1024 * 1024 * 1024
    public static let nonceSize = 32
    public static let digits = 6
    /// So oft darf man die Zahl am alten Handy neu eintippen, dann beginnt es von vorn.
    public static let numberTries = 3

    public static func mac(secret: Data, account: Data, device: Data) -> Data {
        Crypto.hmacSha256(key: secret, macLabel, account, device)
    }

    public static func verifyMac(secret: Data, account: Data, device: Data, mac: Data?) -> Bool {
        guard let mac else { return false }
        return Crypto.constantTimeEquals(self.mac(secret: secret, account: account, device: device), mac)
    }

    /// Festlegung von A auf seine Zufallszahl [nonce], bevor es die von N kennt.
    public static func commit(account: Data, device: Data, nonce: Data) -> Data {
        Crypto.sha256(commitLabel, account, device, nonce)
    }

    public static func verifyCommit(account: Data, device: Data, nonce: Data?, commit: Data?) -> Bool {
        guard let nonce, let commit, nonce.count == nonceSize else { return false }
        return Crypto.constantTimeEquals(self.commit(account: account, device: device, nonce: nonce), commit)
    }

    /// Die sechsstellige Zahl, die N zeigt und A erwartet – gebunden an beide Schlüssel und beide Zufallszahlen.
    public static func number(account: Data, device: Data, accountNonce: Data, deviceNonce: Data) -> String {
        let digest = Crypto.hmacSha256(key: numberLabel, account, device, accountNonce, deviceNonce)
        // 40 Bit gleichmäßig genug für 10⁶ (Abweichung < 10⁻⁶).
        let value = digest.prefix(5).reduce(UInt64(0)) { $0 << 8 | UInt64($1) } % 1_000_000
        let text = String(value)
        return String(repeating: "0", count: max(0, digits - text.count)) + text
    }

    /// Eingetippt (Leerzeichen und Striche erlaubt) gleich [expected]?
    public static func matches(_ typed: String, _ expected: String) -> Bool {
        // Wie Char.isDigit (Unicode Nd): eine fremde Ziffer zählt mit und passt dann nicht.
        let filtered = typed.filter { $0.unicodeScalars.count == 1 && $0.unicodeScalars.first?.properties.numericType == .decimal }
        return filtered.count == digits && Crypto.constantTimeEquals(Data(filtered.utf8), Data(expected.utf8))
    }

    /// OFFER.media aus der Auswahl.
    public static func wire(media: Bool, videos: Bool) -> Int {
        (media ? self.media : 0) | (media && videos ? self.videos : 0)
    }
}

/// Was beim Umzug mitkommt: Fotos, Sprachnachrichten und Dateien ([media]), dazu Videos ([videos], nur mit [media]).
public struct MoveOptions: Sendable, Equatable {
    public var media: Bool
    public var videos: Bool

    public init(media: Bool = true, videos: Bool = true) {
        self.media = media
        self.videos = videos
    }

    public var wire: Int { MoveProtocol.wire(media: media, videos: videos) }

    public static func of(_ wire: Int) -> MoveOptions {
        MoveOptions(media: wire & MoveProtocol.media != 0, videos: wire & MoveProtocol.videos != 0)
    }
}

/// Ungefähre Größe der Umzugsdatei: alles ([full]), davon Videos ([videos]), nur Texte und Profilbilder ([bare]).
public struct MoveSizes: Sendable, Equatable {
    public var full: Int64
    public var videos: Int64
    public var bare: Int64

    public init(full: Int64, videos: Int64, bare: Int64) {
        self.full = full
        self.videos = videos
        self.bare = bare
    }

    public func of(_ options: MoveOptions) -> Int64 {
        if !options.media { return bare }
        return options.videos ? full : full - videos
    }
}
