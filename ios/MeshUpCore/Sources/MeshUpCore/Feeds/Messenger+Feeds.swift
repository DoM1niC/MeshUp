import Foundation

extension Messenger {
    /// Eingang der Inhalte des Bereichs Feed (Beiträge an Follower). Wirft EnvelopeRefused, wenn der Umschlag nicht quittiert werden soll.
    func onFeedPayload(_ sender: String, _ payload: FeedPayload, arrival: EnvelopeArrival) async throws {
        _ = (sender, payload, arrival)
    }
}
