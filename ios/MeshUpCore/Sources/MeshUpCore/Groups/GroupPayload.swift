import Foundation

/// Eigene Inhalte des Bereichs Gruppen (group, groupmod, Beitrittslinks …) – als Fall von Payload (.group).
/// Kodierung wie kotlinx: [SerialName, unbestimmte Map], Vorgabewerte weggelassen, Felder in Deklarationsreihenfolge.
public enum GroupPayload: Equatable, Sendable {
    var serialName: String {
        switch self {}
    }

    func write(_ w: inout CBORWriter) throws {
        switch self {}
    }

    /// nil, wenn der Typ nicht zu diesem Bereich gehört.
    static func decode(_ type: String, _ o: KotlinxObject) throws -> GroupPayload? {
        nil
    }
}
