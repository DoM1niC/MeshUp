import Foundation

/// Eigene Inhalte des Bereichs Anrufe, Funkgerät und Notruf – als Fall von Payload (.call).
/// Kodierung wie kotlinx: [SerialName, unbestimmte Map], Vorgabewerte weggelassen, Felder in Deklarationsreihenfolge.
public enum CallPayload: Equatable, Sendable {
    var serialName: String {
        switch self {}
    }

    func write(_ w: inout CBORWriter) throws {
        switch self {}
    }

    /// nil, wenn der Typ nicht zu diesem Bereich gehört.
    static func decode(_ type: String, _ o: KotlinxObject) throws -> CallPayload? {
        nil
    }
}
