import Foundation

/// Eigene Inhalte des Bereichs Medien (Dateiangebote, P2P-Übertragung, Sticker …) – als Fall von Payload (.media).
/// Kodierung wie kotlinx: [SerialName, unbestimmte Map], Vorgabewerte weggelassen, Felder in Deklarationsreihenfolge.
public enum MediaPayload: Equatable, Sendable {
    var serialName: String {
        switch self {}
    }

    func write(_ w: inout CBORWriter) throws {
        switch self {}
    }

    /// nil, wenn der Typ nicht zu diesem Bereich gehört.
    static func decode(_ type: String, _ o: KotlinxObject) throws -> MediaPayload? {
        nil
    }
}
