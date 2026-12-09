import Foundation
import MeshUpCore

/// Broadcast-Listen in der Oberfläche – dünne Hüllen um den Kern (Broadcast/Messenger+Broadcast.swift).
extension AppModel {
    /// Wen eine Liste aufnehmen kann: gespeicherte, nicht blockierte Kontakte, alphabetisch.
    func broadcastCandidates() async -> [Contact] {
        (await messenger?.broadcastCandidates() ?? []).sorted { $0.displayName.localizedCaseInsensitiveCompare($1.displayName) == .orderedAscending }
    }

    func createBroadcastList(name: String, recipients: [String]) async -> String? {
        guard let m = messenger else { return nil }
        let id = try? await m.createBroadcastList(name: name, recipients: recipients)
        await refresh()
        return id
    }

    func updateBroadcastList(_ id: String, name: String, recipients: [String]) async {
        try? await messenger?.updateBroadcastList(id, name: name, recipients: recipients)
        await refresh()
    }

    func deleteBroadcastList(_ id: String) async {
        await messenger?.deleteBroadcastList(id)
        await refresh()
    }

    func broadcastList(_ id: String) async -> BroadcastInfo? { await messenger?.broadcastList(id) }

    func broadcastDeliveries(_ masterId: String) async -> [BroadcastDelivery] { await messenger?.broadcastDeliveries(masterId) ?? [] }
}
