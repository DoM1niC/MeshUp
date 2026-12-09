import Foundation

extension Messenger {
    /// Eingang der Inhalte des Bereichs Gruppen (group, groupmod, Beitrittslinks …). Wirft EnvelopeRefused, wenn der Umschlag nicht quittiert werden soll.
    func onGroupPayload(_ sender: String, _ payload: GroupPayload, arrival: EnvelopeArrival) async throws {
        switch payload {}
    }
}
