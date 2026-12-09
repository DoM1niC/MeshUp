import Foundation

extension Messenger {
    /// Eingang der Inhalte des Bereichs Anrufe, Funkgerät und Notruf. Wirft EnvelopeRefused, wenn der Umschlag nicht quittiert werden soll.
    func onCallPayload(_ sender: String, _ payload: CallPayload, arrival: EnvelopeArrival) async throws {
        switch payload {
        case .sos, .sosReply:
            break
        }
    }
}
