import Foundation

extension Messenger {
    /// Eingang der Inhalte des Bereichs Konto und Daten: mehrere Geräte, Backup, Kontakte finden, Datenschutz. Wirft EnvelopeRefused, wenn der Umschlag nicht quittiert werden soll.
    func onDevicePayload(_ sender: String, _ payload: DevicePayload, arrival: EnvelopeArrival) async throws {
        switch payload {}
    }
}
