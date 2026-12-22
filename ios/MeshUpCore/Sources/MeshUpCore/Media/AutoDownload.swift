import Foundation

/// Automatisches Laden großer Dateien je Netz (files/AutoDownload.kt der App): Im WLAN lädt MeshUp alles bis zur Größengrenze
/// (Chats 50 MB, Status und Feed 30 MB), über Mobilfunk (getaktetes Netz, [NetworkCost]) nur die Arten aus der Einstellung –
/// Standard: Fotos sowie Sprach- und Videonachrichten. Der Rest wartet auf einen Tipp. Kleine Fotos und Sprachnachrichten kommen
/// ohnehin im Umschlag mit und sind davon nicht betroffen.
public enum AutoDownload {
    /// Die Namen stehen so auch in den Einstellungen der App.
    public enum Kind: String, CaseIterable, Sendable {
        case photo, audio, video, document
    }

    /// Standard über Mobilfunk.
    public static let mobileDefault: Set<Kind> = [.photo, .audio]

    /// Art eines Angebots: GIFs und Lottie-Sticker zählen als Foto, Videonotizen als Sprach- bzw. Videonachricht (kurz und persönlich).
    public static func kind(mime: String, videoNote: Bool = false, gif: Bool = false) -> Kind {
        if gif || mime == "image/gif" || mime == Messenger.lottieMime { return .photo }
        if videoNote { return .audio }
        if mime.hasPrefix("image/") { return .photo }
        if mime.hasPrefix("audio/") { return .audio }
        if mime.hasPrefix("video/") { return .video }
        return .document
    }

    static func kind(of offer: FileOffer) -> Kind { kind(mime: offer.mime, videoNote: offer.videoNote, gif: offer.gif) }

    /// Darf [kind] jetzt automatisch laden? [mobile] = erlaubte Arten über Mobilfunk.
    public static func allowed(_ kind: Kind, metered: Bool, mobile: Set<Kind>) -> Bool { !metered || mobile.contains(kind) }
}

extension Store {
    static let mobileAutoKey = "files.mobileAuto"

    /// Über Mobilfunk automatisch laden (mobileAutoDownload der App); fehlt der Eintrag, gilt der Standard, leer = nichts. Steht in der
    /// Datenbank, weil auch die Notification Service Extension Angebote übernimmt.
    var mobileAutoDownload: Set<AutoDownload.Kind> {
        guard let raw = setting(Store.mobileAutoKey) else { return AutoDownload.mobileDefault }
        return Set(raw.split(separator: ",").compactMap { AutoDownload.Kind(rawValue: String($0)) })
    }
}

extension Messenger {
    /// Über Mobilfunk automatisch laden: die erlaubten Arten. Gilt nur auf diesem Gerät (die App gleicht es nicht ab) und für neu
    /// ankommende Angebote; was schon lädt, lädt weiter.
    public var mobileAutoDownload: Set<AutoDownload.Kind> { store.mobileAutoDownload }

    public func setMobileAutoDownload(_ kinds: Set<AutoDownload.Kind>) {
        store.setSetting(Store.mobileAutoKey, AutoDownload.Kind.allCases.filter(kinds.contains).map(\.rawValue).joined(separator: ","))
    }
}
