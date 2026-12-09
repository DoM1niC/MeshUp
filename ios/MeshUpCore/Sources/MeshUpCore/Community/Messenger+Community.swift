import Foundation

extension Messenger {
    /// Eingang der Inhalte des Bereichs Communitys, Broadcast-Listen und Netze. Wirft EnvelopeRefused, wenn der Umschlag nicht quittiert werden soll.
    func onCommunityPayload(_ sender: String, _ payload: CommunityPayload, arrival: EnvelopeArrival) async throws {
        _ = (sender, payload, arrival)
    }
}
