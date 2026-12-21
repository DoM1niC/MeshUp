import Foundation

/// „Automatisch sperren“ der App-Sperre (lock/AppLock der App): sofort beim Verlassen, nach 1 Minute oder nach 30 Minuten im
/// Hintergrund. „Sofort“ sperrt schon beim Verlassen, damit beim Zurückkehren nichts aufblitzt; sonst zählt beim Zurückkehren,
/// wie lange die App weg war. Die Zeit kommt von einer Uhr, die auch im Ruhezustand des Geräts weiterläuft (die App nimmt
/// ContinuousClock). Nicht thread-sicher.
public struct AppLockPolicy: Sendable {
    /// Sofort, nach einer Minute, nach einer halben Stunde – wie AFTER_OPTIONS der App.
    public static let options: [Int64] = [0, 60_000, 30 * 60_000]

    /// Unbekannte Werte gelten als „Sofort“ (die strengste Wahl).
    public static func clamp(_ ms: Int64) -> Int64 { options.contains(ms) ? ms : 0 }

    /// Seit wann die App im Hintergrund ist; nil = im Vordergrund.
    public private(set) var backgroundSince: Int64?

    public init() {}

    /// Die App ist nicht mehr zu sehen. true = jetzt sperren.
    public mutating func onBackground(now: Int64, enabled: Bool, afterMs: Int64) -> Bool {
        if backgroundSince == nil { backgroundSince = now }
        return enabled && Self.clamp(afterMs) == 0
    }

    /// Die App ist wieder zu sehen. true = jetzt sperren (lange genug weg).
    public mutating func onForeground(now: Int64, enabled: Bool, afterMs: Int64) -> Bool {
        guard let since = backgroundSince else { return false }
        backgroundSince = nil
        return enabled && now - since >= Self.clamp(afterMs)
    }
}
