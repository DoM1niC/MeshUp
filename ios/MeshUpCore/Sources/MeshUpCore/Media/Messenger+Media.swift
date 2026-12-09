import Foundation

extension Messenger {
    /// Eingang der Inhalte des Bereichs Medien. Wirft EnvelopeRefused, wenn der Umschlag nicht quittiert werden soll.
    func onMediaPayload(_ sender: String, _ payload: MediaPayload, arrival: EnvelopeArrival) async throws {
        switch payload {
        case .opened, .locationUpdate, .locationAnswer:
            break
        }
    }
}
