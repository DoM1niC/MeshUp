import Foundation

extension Messenger {
    /// Eingang der Inhalte des Bereichs verbundene Netze (net-*, über eine eigene Bridge). Wirft EnvelopeRefused, wenn der Umschlag nicht quittiert werden soll.
    func onNetPayload(_ sender: String, _ payload: NetPayload, arrival: EnvelopeArrival) async throws {
        switch payload {}
    }
}
