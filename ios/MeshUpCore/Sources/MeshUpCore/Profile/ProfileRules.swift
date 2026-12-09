import Foundation

/// Wer etwas vom eigenen Profil sieht (Visibility in SettingsRepository.kt) – für Profilbild (samt Banner) und Info getrennt.
public enum ProfileVisibility: Int, Sendable, CaseIterable {
    case everyone = 0
    /// Nur gespeicherte Kontakte.
    case contacts = 1
    case nobody = 2
}

/// Bild im Profil ändern (ImageEdit in der App): lassen, entfernen oder ein neues (schon kodiertes) JPEG.
public enum ProfileImageChange: Sendable, Equatable {
    case keep
    case remove
    case set(Data)
}

/// Regeln für Profilbild, Banner und Info – wie IncomingHandler, MediaFiles und Outbox der App.
public enum ProfileRules {
    /// Info („About“) höchstens so lang (ChatRepository.MAX_ABOUT, UTF-16-Einheiten wie Kotlins take).
    public static let maxAbout = 140
    /// Eigenes Profilbild: quadratisch 384 px, JPEG ab Qualität 88 in Schritten von 8 bis höchstens 56 KiB (MediaFiles.encodeAvatar).
    public static let avatarSize = 384
    public static let maxAvatarBytes = 56 * 1024
    /// Banner im Verhältnis 3:1, 1200 × 400 px, höchstens 120 KiB (MediaFiles.encodeBanner).
    public static let bannerWidth = 1200
    public static let bannerHeight = 400
    public static let maxBannerBytes = 120 * 1024
    /// Empfangen wird mit doppeltem Spielraum (IncomingHandler.applyProfile).
    static let maxReceivedAvatar = 2 * maxAvatarBytes
    static let maxReceivedBanner = 2 * maxBannerBytes

    /// Prüfsumme eines Bilds im Hello: die ersten 16 Byte von SHA-256 des JPEG (MediaFiles.saveAvatar).
    public static func hash(_ jpeg: Data) -> Data { Data(Crypto.sha256(jpeg).prefix(16)) }

    /// Darf [contact] (nil = kein Kontakt) sehen, was mit [visibility] geteilt wird? Blockierte nie (Outbox.visibleTo).
    static func visible(to contact: Contact?, _ visibility: ProfileVisibility) -> Bool {
        if contact?.blocked == true { return false }
        switch visibility {
        case .everyone: return true
        case .contacts: return contact?.saved == true
        case .nobody: return false
        }
    }

    /// Push-Adresse eines Kontakts, wie die App sie annimmt (PushManager.validEndpoint): https, ein richtiger Hostname, kein
    /// lokaler; sonst nil.
    static func validPushEndpoint(_ url: String?) -> String? {
        guard let url, url.utf16.count <= 512, let c = URLComponents(string: url), c.scheme == "https", c.user == nil, c.password == nil,
              let host = c.host?.lowercased() else { return nil }
        if !host.contains(".") || host == "localhost" || host.hasSuffix(".local") { return nil }
        if host.allSatisfy({ $0.isNumber || $0 == "." }) || host.contains(":") { return nil }
        return url
    }

    /// Info auf [maxAbout] UTF-16-Einheiten gekürzt (wie take in der App), ohne ein Zeichen zu zerteilen.
    public static func about(_ text: String) -> String { prefixUTF16(text, maxAbout) }

    /// Höchstens [max] UTF-16-Einheiten, an einer Zeichengrenze geschnitten.
    static func prefixUTF16(_ text: String, _ max: Int) -> String {
        guard text.utf16.count > max else { return text }
        var out = ""
        var units = 0
        for ch in text {
            let n = ch.utf16.count
            if units + n > max { break }
            out.append(ch)
            units += n
        }
        return out
    }
}
