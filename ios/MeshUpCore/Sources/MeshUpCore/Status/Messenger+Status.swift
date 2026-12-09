import Foundation

extension Messenger {
    /// Eingang der Inhalte des Bereichs Status (story, story-view, story-delete …). Wirft EnvelopeRefused, wenn der Umschlag nicht quittiert werden soll.
    func onStatusPayload(_ sender: String, _ payload: StatusPayload, arrival: EnvelopeArrival) async throws {
        switch payload {}
    }
}
