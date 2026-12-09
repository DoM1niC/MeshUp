import Foundation

extension Messenger {
    /// Eingang der Inhalte des Bereichs Medien (Dateiangebote, P2P-Übertragung, Sticker …). Wirft EnvelopeRefused, wenn der Umschlag nicht quittiert werden soll.
    func onMediaPayload(_ sender: String, _ payload: MediaPayload, arrival: EnvelopeArrival) async throws {
        switch payload {}
    }
}
