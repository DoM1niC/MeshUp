import Foundation

/// Gemeinsamer Ort von App und Erweiterungen (Notification Service, Teilen): App Group für Datenbank und Medien, Zugriffsgruppe
/// im Schlüsselbund für die Identität. Ohne Berechtigung (Simulator ohne Team, mit fremder Apple-ID neu signiert) fällt alles
/// auf den Bereich der App zurück – die Erweiterungen können dann eben nichts lesen.
public enum AppGroup {
    public static let identifier = "group.eu.threedns.meshup.ios"
    /// Info.plist-Schlüssel mit „$(AppIdentifierPrefix)eu.threedns.meshup.ios.shared“.
    static let keychainGroupKey = "MeshUpKeychainGroup"

    /// Gemeinsamer Ordner der App Group – nil ohne Berechtigung.
    public static var container: URL? {
        FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: identifier)
    }

    /// Zugriffsgruppe im Schlüsselbund aus der Info.plist (mit Team-Präfix); nil, wenn der Build keines kennt.
    public static var keychainGroup: String? {
        guard let group = Bundle.main.object(forInfoDictionaryKey: keychainGroupKey) as? String,
              !group.isEmpty, !group.hasPrefix("."), !group.contains("$(") else { return nil }
        return group
    }

    /// Einstellungen, die App und Erweiterungen teilen (ohne App Group die der App).
    public static var defaults: UserDefaults { UserDefaults(suiteName: identifier) ?? .standard }

    /// Die App ist vorn und verbunden: Die Notification Service Extension meldet sich dann nicht selbst am Node an (der Node
    /// hält je Gerät nur eine Steuerverbindung und würde die der App ersetzen). Lebenszeichen mit Ablauf, damit ein Absturz
    /// die Erweiterung nicht dauerhaft stilllegt.
    public static func setAppActive(_ active: Bool, for seconds: TimeInterval = 45) {
        defaults.set(active ? Date().addingTimeInterval(seconds).timeIntervalSince1970 : 0, forKey: "appActiveUntil")
    }

    public static var appActive: Bool {
        defaults.double(forKey: "appActiveUntil") > Date().timeIntervalSince1970
    }

    public static func secretStore() -> KeychainSecretStore {
        KeychainSecretStore(accessGroup: keychainGroup)
    }

    /// Ordner „MeshUp“ für Datenbank und Medien: in der App Group, sonst unter Application Support. Liegt dort noch eine
    /// Datenbank aus einer Version ohne App Group, zieht sie einmal um.
    public static func dataDirectory() -> URL {
        let fm = FileManager.default
        let local = fm.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("MeshUp", isDirectory: true)
        guard let shared = container?.appendingPathComponent("MeshUp", isDirectory: true) else {
            try? fm.createDirectory(at: local, withIntermediateDirectories: true)
            return local
        }
        if !fm.fileExists(atPath: shared.path), fm.fileExists(atPath: local.path) {
            try? fm.createDirectory(at: shared.deletingLastPathComponent(), withIntermediateDirectories: true)
            try? fm.moveItem(at: local, to: shared)
        }
        try? fm.createDirectory(at: shared, withIntermediateDirectories: true)
        return shared
    }
}
