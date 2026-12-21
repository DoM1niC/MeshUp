import Foundation

/// „Groß anzeigen“ im Gruppen-Videoanruf (Spotlight der App, GroupCallScreen): ein Tipp auf eine Kachel mit Bild holt diese
/// Person bzw. ihren geteilten Bildschirm groß nach vorn, die anderen stehen klein daneben. Nur in der eigenen Ansicht. Zurück
/// ins Raster: Tipp aufs große Bild, oder von selbst, wenn sie geht, ihre Kamera ausschaltet bzw. ihr Teilen endet.
public struct CallSpotlight: Equatable, Sendable {
    /// Wer groß gezeigt wird; nil = Raster.
    public private(set) var key: String?
    /// Groß gezeigt wurde ein geteilter Bildschirm – endet das Teilen, geht es zurück ins Raster.
    private var shared = false

    public init() {}

    /// Zu zweit (ich und eine Person) zeigt das Raster ohnehin beide groß – erst ab drei Kacheln.
    public static func available(inCall: Int) -> Bool { inCall >= 2 }

    /// Kachel von [key] angetippt: groß bzw. wieder ins Raster. Nur mit Bild ([camera]) und genug Kacheln.
    public mutating func toggle(_ key: String, camera: Bool, inCall: Int) {
        if self.key == key {
            self.key = nil
            shared = false
        } else if camera && Self.available(inCall: inCall) {
            self.key = key
            shared = false
        }
    }

    /// Nach jeder Änderung des Anrufs: [cameras] = wer im Anruf ist und ob sein Bild läuft, [sharing] = wer gerade den
    /// Bildschirm teilt.
    public mutating func update(cameras: [String: Bool], sharing: Set<String>) {
        guard let key else {
            shared = false
            return
        }
        let shares = sharing.contains(key)
        if !Self.available(inCall: cameras.count) || cameras[key] != true || (shared && !shares) {
            self.key = nil
            shared = false
        } else if shares {
            shared = true
        }
    }
}
