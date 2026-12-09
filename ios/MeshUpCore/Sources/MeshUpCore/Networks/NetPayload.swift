import Foundation

/// Eigene Inhalte des Bereichs verbundene Netze (net-*, über eine eigene Bridge) – als Fall von Payload (.net).
/// Kodierung wie kotlinx: [SerialName, unbestimmte Map], Vorgabewerte weggelassen, Felder in Deklarationsreihenfolge.
public enum NetPayload: Equatable, Sendable {
    var serialName: String {
        switch self {}
    }

    func write(_ w: inout CBORWriter) throws {
        switch self {}
    }

    /// nil, wenn der Typ nicht zu diesem Bereich gehört.
    static func decode(_ type: String, _ o: KotlinxObject) throws -> NetPayload? {
        nil
    }
}
