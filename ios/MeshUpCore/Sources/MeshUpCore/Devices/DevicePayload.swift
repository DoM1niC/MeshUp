import Foundation

/// Eigene Inhalte des Bereichs Konto und Daten: mehrere Geräte, Backup, Kontakte finden, Datenschutz – als Fall von Payload (.device).
/// Kodierung wie kotlinx: [SerialName, unbestimmte Map], Vorgabewerte weggelassen, Felder in Deklarationsreihenfolge.
public enum DevicePayload: Equatable, Sendable {
    var serialName: String {
        switch self {}
    }

    func write(_ w: inout CBORWriter) throws {
        switch self {}
    }

    /// nil, wenn der Typ nicht zu diesem Bereich gehört.
    static func decode(_ type: String, _ o: KotlinxObject) throws -> DevicePayload? {
        nil
    }
}
