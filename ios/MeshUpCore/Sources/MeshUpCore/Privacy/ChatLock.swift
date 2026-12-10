import CommonCrypto
import Foundation

/// Geheimcode für ausgeblendete gesperrte Chats (lock/ChatLockCode.kt): Wer ihn in die Suche der Chatliste tippt, sieht
/// „Gesperrte Chats“. Gespeichert wird nur ein gesalzener PBKDF2-HMAC-SHA256-Hash, nie der Code – und nur auf diesem Gerät (nicht
/// im Backup). Verglichen wird ohne Groß-/Kleinschreibung und Leerraum außen, Unicode zusammengesetzt (NFC).
public enum ChatLockCode {
    public static let minLength = 4
    public static let maxLength = 32
    public static let iterations = 60_000
    public static let saltBytes = 16
    static let hashBytes = 32
    static let version = "v1"

    public struct Hashed: Equatable, Sendable {
        public var iterations: Int
        public var salt: Data
        public var hash: Data

        /// „v1:Runden:Salz:Hash“ (Hex) – dasselbe Format wie die App.
        public func encode() -> String { [ChatLockCode.version, String(iterations), salt.hex, hash.hex].joined(separator: ":") }
    }

    /// Wie die App: trim() von Java (Zeichen bis U+0020), NFC, Kleinbuchstaben.
    public static func normalize(_ code: String) -> String {
        let scalars = code.unicodeScalars
        guard let first = scalars.firstIndex(where: { $0.value > 0x20 }), let last = scalars.lastIndex(where: { $0.value > 0x20 }) else { return "" }
        return String(scalars[first...last]).precomposedStringWithCanonicalMapping.lowercased()
    }

    /// Lang genug und nicht zu lang (in Unicode-Codepunkten wie codePointCount der App)?
    public static func valid(_ code: String) -> Bool {
        (minLength...maxLength).contains(normalize(code).unicodeScalars.count)
    }

    public static func hash(_ code: String, salt: Data = Crypto.randomBytes(saltBytes), iterations: Int = iterations) -> Hashed {
        Hashed(iterations: iterations, salt: salt, hash: derive(normalize(code), salt: salt, iterations: iterations))
    }

    public static func matches(_ code: String, _ stored: Hashed) -> Bool {
        guard valid(code) else { return false }
        return Crypto.constantTimeEquals(derive(normalize(code), salt: stored.salt, iterations: stored.iterations), stored.hash)
    }

    public static func decode(_ text: String?) -> Hashed? {
        guard let parts = text?.split(separator: ":", omittingEmptySubsequences: false), parts.count == 4, parts[0] == version,
              let iterations = Int(parts[1]), (1...10_000_000).contains(iterations),
              let salt = Data(hex: String(parts[2])), !salt.isEmpty,
              let hash = Data(hex: String(parts[3])), hash.count == hashBytes else { return nil }
        return Hashed(iterations: iterations, salt: salt, hash: hash)
    }

    /// PBKDF2WithHmacSHA256 wie die App: das Passwort als UTF-8 (Java nimmt die Zeichen, PBKDF2 der JCA kodiert sie als UTF-8).
    static func derive(_ normalized: String, salt: Data, iterations: Int) -> Data {
        let password = Array(normalized.utf8)
        var out = [UInt8](repeating: 0, count: hashBytes)
        _ = password.withUnsafeBufferPointer { p in
            salt.withUnsafeBytes { s in
                CCKeyDerivationPBKDF(CCPBKDFAlgorithm(kCCPBKDF2), p.baseAddress.map { UnsafeRawPointer($0).assumingMemoryBound(to: CChar.self) },
                                     password.count, s.bindMemory(to: UInt8.self).baseAddress, salt.count,
                                     CCPseudoRandomAlgorithm(kCCPRFHmacAlgSHA256), UInt32(iterations), &out, hashBytes)
            }
        }
        return Data(out)
    }
}

/// Gesperrte Chats und ihre Einstellungen auf diesem Gerät.
public struct ChatLockState: Sendable, Equatable {
    /// „Gesperrte Chats“ nicht in der Chatliste – nur der Geheimcode in der Suche führt hin.
    public var hidden = false
    public var hasCode = false

    public init(hidden: Bool = false, hasCode: Bool = false) {
        self.hidden = hidden
        self.hasCode = hasCode
    }
}

extension Store {
    func lockedChats() -> Set<String> {
        Set(((try? db.query("SELECT chat FROM chat_locks")) ?? []).compactMap { $0.text("chat") })
    }

    func setChatLocked(_ chat: String, _ locked: Bool) {
        if locked {
            try? db.execute("INSERT OR IGNORE INTO chat_locks(chat, at) VALUES(?, ?)", [.text(chat), .int(Store.now())])
        } else {
            try? db.execute("DELETE FROM chat_locks WHERE chat = ?", [.text(chat)])
        }
    }
}

/// Chats sperren wie bei WhatsApp (data/ChatLocks.kt): Ein gesperrter Chat steht nicht in der Chatliste, sondern unter „Gesperrte
/// Chats“; Benachrichtigungen verraten weder Absender noch Inhalt. Entsperrt wird in der App (Face ID bzw. Gerätecode).
extension Messenger {
    public func lockedChats() -> Set<String> { store.lockedChats() }

    public func isChatLocked(_ chat: String) -> Bool { store.lockedChats().contains(chat) }

    public func setChatLocked(_ chat: String, _ locked: Bool) {
        store.setChatLocked(chat, locked)
        syncChatFlags(chat, locked: locked) // Abgleich eigener Geräte (Devices/Messenger+OwnSyncSend.swift)
        emit(.changed(chat: chat))
    }

    public var chatLockState: ChatLockState {
        let code = ChatLockCode.decode(store.setting(Messenger.chatLockCodeKey)) != nil
        return ChatLockState(hidden: code && store.setting(Messenger.chatLockHiddenKey) == "1", hasCode: code)
    }

    /// Neuer Geheimcode – blendet die gesperrten Chats aus. false = Code zu kurz bzw. zu lang.
    @discardableResult
    public func setChatLockCode(_ code: String) -> Bool {
        guard ChatLockCode.valid(code) else { return false }
        store.setSetting(Messenger.chatLockCodeKey, ChatLockCode.hash(code).encode())
        store.setSetting(Messenger.chatLockHiddenKey, "1")
        emit(.changed(chat: nil))
        return true
    }

    public func removeChatLockCode() {
        store.setSetting(Messenger.chatLockCodeKey, nil)
        store.setSetting(Messenger.chatLockHiddenKey, nil)
        emit(.changed(chat: nil))
    }

    /// Ausblenden an (nur mit Code) bzw. aus.
    public func setLockedChatsHidden(_ hidden: Bool) {
        store.setSetting(Messenger.chatLockHiddenKey, hidden && chatLockState.hasCode ? "1" : nil)
        emit(.changed(chat: nil))
    }

    /// Passt die Eingabe in der Suche zum Geheimcode?
    public func matchesChatLockCode(_ text: String) -> Bool {
        guard let stored = ChatLockCode.decode(store.setting(Messenger.chatLockCodeKey)) else { return false }
        return ChatLockCode.matches(text, stored)
    }

    /// Einstellungen, die nur zu diesem Gerät gehören – nie im Backup (ChatLockPrefs der App).
    static let chatLockCodeKey = "chatlock.code"
    static let chatLockHiddenKey = "chatlock.hidden"
    static let deviceOnlySettings: Set<String> = [chatLockCodeKey, chatLockHiddenKey]
}
