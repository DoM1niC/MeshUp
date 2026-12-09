import Foundation

/// Eigene Inhalte des Bereichs Feed (Beiträge an Follower) – als Fall von Payload (.feed).
/// Kodierung wie kotlinx: [SerialName, unbestimmte Map], Vorgabewerte weggelassen, Felder in Deklarationsreihenfolge.
public enum FeedPayload: Equatable, Sendable {
    var serialName: String {
        switch self {}
    }

    func write(_ w: inout CBORWriter) throws {
        switch self {}
    }

    /// nil, wenn der Typ nicht zu diesem Bereich gehört.
    static func decode(_ type: String, _ o: KotlinxObject) throws -> FeedPayload? {
        nil
    }
}
